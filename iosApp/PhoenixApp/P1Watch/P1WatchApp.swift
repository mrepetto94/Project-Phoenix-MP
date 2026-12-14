import SwiftUI
import WatchKit
import AppIntents

@main
struct P1WatchApp: App {
    var body: some Scene {
        WindowGroup { P1Wrist() }
    }
}

// Exactly one radio owner. WatchConnectivity can supply a day's plan, but
// neither connection nor any command waits for a phone to be reachable.
@MainActor
private final class Session: ObservableObject {
    // An App Shortcut can run without a window. Never create a radio, wake a
    // previous workout or queue a load on behalf of that cold invocation.
    static weak var onWrist: Session?
    @Published var options = false {
        didSet { if options != oldValue { invalidateAction() } }
    }
    @Published private(set) var actionReadyUntil: Date?
    private var actionChanged = Date()
    private var lastPress: Date?
    private var readyClock: ContinuousClock.Instant?
    private func invalidateAction() {
        actionChanged = Date()
        readyClock = nil
        if actionReadyUntil != nil { actionReadyUntil = nil }
    }

    private var actionAvailable: Bool {
        Self.onWrist === self && !options && !pressing && !editingMode && validPage(epoch) &&
        radio.connected && radio.idle && radio.canStart &&
        selectedMode == radio.mode && selectedKG == radio.kg
    }

    // A Shortcut run by another surface may lack a hardware timestamp.
    // For that path a tap on the confirmed kg enables exactly one local
    // invocation, never a durable, global toggle.
    func prepareAction(version: Int) {
        guard version == epoch, actionAvailable else { return }
        if actionReadyUntil != nil { invalidateAction(); return }
        readyClock = .now
        actionReadyUntil = Date().addingTimeInterval(15)
        WKInterfaceDevice.current().play(.click)
    }
    func expireAction(_ deadline: Date) {
        if actionReadyUntil == deadline { invalidateAction() }
    }

    enum ActionOutcome { case requested, stopped, needsTap, unavailable }
    func performAction(pressedAt: Date?, now: Date = Date()) -> ActionOutcome {
        // Stop wins even while a Start is pending, while inactive, or
        // while a previous Stop is still awaiting the device response.
        if radio.canStop {
            invalidateAction()
            radio.stop()
            return .stopped
        }
        guard actionAvailable, let kg = radio.kg, let mode = radio.mode else { return .unavailable }
        if let stamp = pressedAt {
            guard stamp >= actionChanged, stamp > (lastPress ?? .distantPast),
                  (0...2.5).contains(now.timeIntervalSince(stamp)) else { return .unavailable }
            lastPress = stamp
        } else {
            guard let until = actionReadyUntil, let readyClock, now < until,
                  now >= until.addingTimeInterval(-15), readyClock.duration(to: .now) < .seconds(15)
            else { return .needsTap }
        }
        // Consume before the transport callback. A second invocation can
        // cancel this one but cannot be replayed after the next release.
        return start(kg, mode: mode, version: epoch) ? .requested : .unavailable
    }

    let radio = P1DirectRadio()
    let diary: P1WatchDiary
    let coach: P1SoloCoach
    @Published var manual: Date?
    @Published var saveFailed = false
    @Published var choice: Double?
    @Published var pressing = false
    @Published var active = false
    private(set) var epoch = 0
    private var lastRefresh = Date.distantPast
    private var previousKG: Int?
    private var wasRunning = false

    // Connecting and turning the Crown only stage a proposal. Applying it
    // and starting a set require separate gestures and fresh readings.
    @Published private(set) var editingMode = false
    @Published private(set) var modeSelection: Double?
    private var previousMode: String?
    private struct Proposal {
        let mode: String
        let kg: Int
    }
    private var connectingDraft: Proposal?
    private var applied: Proposal?
    private var configuring: Proposal?
    var selectedMode: String? {
        if let index = modeSelection.map({ Int($0.rounded()) }), P1Wire.modes.indices.contains(index) {
            return P1Wire.modes[index]
        }
        return radio.mode ?? (radio.connected ? nil : "Standard")
    }
    var selectedKG: Int? {
        guard let mode = selectedMode, P1Wire.range(forMode: mode) != nil else { return nil }
        if let choice { return Int(choice.rounded()) }
        if let applied, applied.mode == mode, applied.kg == radio.kg { return applied.kg }
        if let kg = diary.next?.kg { return kg }
        if mode == radio.mode, let kg = radio.kg { return kg }
        return P1Wire.presetKG(forMode: mode)
    }
    var displayedReps: Int? {
        if radio.settling { return radio.provisionalReps ? nil : radio.reps }
        if radio.running && !radio.provisionalReps { return radio.reps ?? 0 }
        return radio.reps
    }
    static func reviewStep(_ sample: P1RadioSet?) -> Int {
        guard let sample, sample.kg != nil else { return 0 }
        return sample.provisionalReps || sample.reps == nil ? 1 : 2
    }
    private func cancelEdit() {
        choice = nil
        editingMode = false
        modeSelection = nil
        pressing = false
    }
    private func clearProposals() {
        connectingDraft = nil
        applied = nil
        configuring = nil
        cancelEdit()
    }
    private func validPage(_ stamp: Int) -> Bool {
        stamp == epoch && active && !radio.running && !radio.canStop && !radio.settling &&
            !radio.busy && !radio.connecting && !saveFailed && !diary.storageUnavailable &&
            (diary.restEnd.map { $0 <= Date() } ?? true) && radio.completed == nil &&
            !radio.uncertain && diary.next?.bodyweight != true && !diary.finished && manual == nil
    }
    var canEdit: Bool {
        validPage(epoch) && (!radio.connected || (radio.idle && radio.canConfigure))
    }
    func toggleMode() {
        guard canEdit, !pressing else { return }
        invalidateAction()
        epoch &+= 1
        editingMode.toggle()
    }
    func rotate(_ newValue: Double, modeField: Bool, version: Int) {
        guard version == epoch, canEdit, !pressing, editingMode == modeField,
              newValue.isFinite else { return }
        invalidateAction()
        if modeField {
            guard (0...Double(P1Wire.modes.count - 1)).contains(newValue) else { return }
            let name = P1Wire.modes[Int(newValue.rounded())]
            guard name != selectedMode else { return }
            // Never silently transfer a high load to a different mode.
            modeSelection = newValue.rounded()
            choice = nil
        } else {
            guard let mode = selectedMode, let range = P1Wire.range(forMode: mode),
                  Double(range.lowerBound) <= newValue, newValue <= Double(range.upperBound) else { return }
            choice = newValue.rounded()
        }
    }
    func connect(version: Int) {
        guard version == epoch, canEdit, !radio.connected, !pressing, !editingMode else { return }
        if (choice != nil || modeSelection != nil), let mode = selectedMode, let kg = selectedKG {
            connectingDraft = Proposal(mode: mode, kg: kg)
        }
        epoch &+= 1
        cancelEdit()
        radio.connect()
    }

    init() {
        let book = P1WatchDiary()
        diary = book
        coach = P1SoloCoach(book)
        radio.onChange = { [weak self] in self?.radioChanged() }
        coach.onChange = { [weak self] in self?.objectWillChange.send() }
        coach.mayReplacePlan = { [weak self] in self?.betweenWorkouts == true }
    }

    private var betweenWorkouts: Bool {
        !radio.connected && !radio.connecting && !radio.uncertain && !radio.busy &&
        !radio.canStop && radio.completed == nil && manual == nil && (diary.index == 0 || diary.finished)
    }

    func phase(_ phase: ScenePhase) {
        invalidateAction()
        epoch &+= 1
        active = phase == .active
        guard active else {
            if phase == .background {
                clearProposals()
                radio.disconnect()
            } else {
                suspendEditing()
            }
            return
        }
        Self.onWrist = self
        let before = diary.plan?.date
        if manual == nil && !radio.connected && !radio.connecting &&
            !radio.uncertain && !radio.busy && radio.completed == nil && !radio.canStop {
            if !diary.refreshDay() { saveFailed = true }
        }
        if before != diary.plan?.date { clearProposals() }
        if before != diary.plan?.date || Date().timeIntervalSince(lastRefresh) > 60 {
            lastRefresh = Date()
            coach.refresh()
        }
    }

    private func radioChanged() {
        invalidateAction()
        epoch &+= 1
        let changed = previousKG != radio.kg || previousMode != radio.mode
        // A new dial version invalidates the old hold even if the Crown
        // value can stay intact.
        if pressing { pressing = false }
        if changed || !radio.canConfigure { cancelEdit() }
        if (!radio.connected && !radio.connecting) || radio.uncertain || radio.completed != nil {
            clearProposals()
        } else if radio.canConfigure {
            if let draft = connectingDraft {
                connectingDraft = nil
                modeSelection = P1Wire.modes.firstIndex(of: draft.mode).map(Double.init)
                choice = Double(draft.kg)
            }
            if let expected = configuring {
                configuring = nil
                applied = expected.mode == radio.mode && expected.kg == radio.kg ? expected : nil
            } else if applied?.mode != radio.mode || applied?.kg != radio.kg {
                applied = nil
            }
        }
        previousMode = radio.mode
        previousKG = radio.kg
        if active && !wasRunning && radio.running && radio.canStop {
            WKInterfaceDevice.current().play(.click)
        }
        wasRunning = radio.running
        objectWillChange.send()
    }

    func configure(_ kg: Int, mode: String = "Standard", version: Int) {
        guard validPage(version), radio.connected, radio.idle, !editingMode, !pressing,
              selectedMode == mode, selectedKG == kg, mode != radio.mode || kg != radio.kg,
              P1Wire.range(forMode: mode)?.contains(kg) == true,
              radio.canConfigure(kg: kg, mode: mode) else { return }
        epoch &+= 1
        cancelEdit()
        configuring = Proposal(mode: mode, kg: kg)
        if !radio.configure(kg: kg, mode: mode) { clearProposals() }
    }

    @discardableResult
    func start(_ kg: Int, mode: String = "Standard", version: Int) -> Bool {
        guard validPage(version), !options, radio.connected, radio.idle, !editingMode, radio.canStart,
              radio.mode == mode, radio.kg == kg, selectedMode == mode, selectedKG == kg,
              P1Wire.range(forMode: mode)?.contains(kg) == true else { return false }
        invalidateAction()
        epoch &+= 1
        cancelEdit()
        return radio.start(kg: kg, mode: mode)
    }

    func record(id: UUID?, at end: Date, reps: Int, kg: Int?, rir: String?, mode: String) {
        guard active, !radio.canStop, !radio.running, !radio.busy,
              id == radio.completed?.id, id != nil || manual == end else { return }
        guard diary.save(reps: reps, kg: kg, rir: rir, mode: mode, endedAt: end) else {
            saveFailed = true
            return
        }
        if let id { radio.consume(id: id) }
        manual = nil
        clearProposals()
        saveFailed = false
        if diary.finished || diary.next?.bodyweight == true { radio.disconnect() }
        WKInterfaceDevice.current().play(.success)
        coach.refresh()
    }

    // A wrist dip or menu cancels a gesture, never replays it, and leaves
    // the local working load intact on the same connection.
    private func suspendEditing() {
        pressing = false
        if editingMode { cancelEdit() }
        radio.suspendIntents()
    }

    func abandonEdits() {
        invalidateAction()
        epoch &+= 1
        suspendEditing()
    }

    func update(_ success: Bool, upload: Bool = false) {
        saveFailed = !success
        if success && upload { coach.refresh() }
    }
}

struct P1SetIntent: AppIntent {
    static let title: LocalizedStringResource = "Serie P1 Max"
    static let description = IntentDescription("Avvia la serie pronta sul Watch oppure interrompi quella in corso.")
    static var authenticationPolicy: IntentAuthenticationPolicy { .requiresLocalDeviceAuthentication }
    static var openAppWhenRun: Bool { false }

    @MainActor
    func perform() async throws -> some IntentResult {
        let press = systemContext.preciseTimestamp
        guard let session = Session.onWrist else { throw P1ActionError.open }
        switch session.performAction(pressedAt: press) {
        case .stopped, .requested: return .result()
        case .unavailable: throw P1ActionError.open
        case .needsTap: throw P1ActionError.tapWeight
        }
    }
}

private enum P1ActionError: LocalizedError {
    case open, tapWeight
    var errorDescription: String? {
        switch self {
        case .open: return "Apri P1 Max sul Watch e controlla il peso."
        case .tapWeight: return "Tocca i kg sul Watch, poi premi il tasto Azione."
        }
    }
}

struct P1Shortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: P1SetIntent(), phrases: ["Gestisci la serie con \(.applicationName)"],
                    shortTitle: "Serie P1 Max", systemImageName: "dumbbell.fill")
    }
}

@MainActor
private struct P1Wrist: View {
    @StateObject private var session = Session()
    @Environment(\.scenePhase) private var phase
    private var radio: P1DirectRadio { session.radio }
    private var book: P1WatchDiary { session.diary }
    private var coach: P1SoloCoach { session.coach }
    @State private var finish = false
    @State private var free = false
    @State private var showButtonHelp = false

    private var options: Bool {
        get { session.options }
        nonmutating set { session.options = newValue }
    }

    private var series: String {
        if book.count > 0 { return "Serie \(min(book.index + 1, book.count))/\(book.count)" }
        return "Serie \(book.index + 1)"
    }
    private var exercise: String { book.next?.exercise ?? "Serie libera" }
    private var menuAvailable: Bool {
        !radio.busy && !radio.running && !radio.canStop && !radio.uncertain && !radio.settling &&
            radio.completed == nil && session.manual == nil && !radio.connecting
    }

    var body: some View {
        Group {
            if radio.canStop || radio.running {
                effort
            } else if radio.uncertain {
                VStack {
                    Text("Verifica lo Stop sulla P1 Max").bold()
                    Button("È ferma") { radio.clearUncertainty() }
                }
            } else if radio.settling {
                P1Dial(series: series, title: "Fine serie", value: session.displayedReps.map(String.init) ?? "–",
                       detail: "Ripetizioni", action: .hint("Conteggio finale"), perform: {})
            } else if radio.busy {
                Waiting("Conferma P1 Max")
            } else if let set = radio.completed {
                Review(session: session, sample: set, end: set.endedAt).id(set.id)
            } else if let end = session.manual {
                Review(session: session, sample: nil, end: end).id(end)
            } else if book.storageUnavailable {
                Text("Diario non disponibile. Riapri P1 Max.")
            } else if radio.connecting {
                VStack {
                    Waiting("Cerco P1 Max")
                    Button("Annulla") { radio.disconnect() }
                }
            } else if session.saveFailed {
                Button("Riprova salvataggio") { session.update(book.refreshDay()) }
            } else if book.finished {
                P1Dial(series: "Fine", title: "Completato", value: String(book.index),
                       detail: "Serie salvate", action: .button("Opzioni", "ellipsis"), perform: openOptions)
            } else if let end = book.restEnd, end > Date() {
                rest(end)
            } else if book.next?.bodyweight == true {
                entry
            } else if !radio.connected || radio.idle {
                setup
            } else {
                VStack {
                    Waiting("Lettura P1 Max")
                    Button("Disconnetti") { radio.disconnect() }
                }
            }
        }
        .privacySensitive()
        .font(.callout)
        .multilineTextAlignment(.center)
        .minimumScaleFactor(0.78)
        .onChange(of: phase, initial: true) { _, current in session.phase(current) }
        .onChange(of: menuAvailable) { _, allowed in if !allowed { options = false } }
        .task(id: session.actionReadyUntil) {
            guard let deadline = session.actionReadyUntil else { return }
            do { try await Task.sleep(for: .seconds(max(0, deadline.timeIntervalSinceNow))) }
            catch { return }
            session.expireAction(deadline)
        }
        .sheet(isPresented: $session.options) {
            ScrollView { controls }
                .privacySensitive()
        }
    }

    private var entry: some View {
        P1Dial(series: series, title: exercise, value: book.next?.reps.map(String.init) ?? "–",
               detail: "Corpo libero", action: .button("Segna serie", "checkmark"),
               menu: openOptions) {
            guard session.active, menuAvailable, !options, book.next?.bodyweight == true else { return }
            session.manual = Date()
        }
    }

    private var effort: some View {
        let count = session.displayedReps
        let target = book.next?.reps
        let title = radio.running ? exercise : "Attendo conferma"
        let kg = radio.kg.map { "\($0) kg/cavo" } ?? "Attendo la P1 Max"
        let estimated = radio.provisionalReps && count != nil
        let fraction = target.flatMap { goal in count.map { Double($0) / Double(goal) } }
        return P1Dial(series: series, title: title, value: count.map(String.init) ?? "–",
                      suffix: target.map { "/\($0)" } ?? "rip.",
                      detail: estimated ? "Stima · " + kg : kg, fraction: fraction,
                      action: radio.canStop ? .stop : .hint("Stop sulla P1 Max")) {
            if radio.canStop { radio.stop() }
        }
    }

    private func rest(_ end: Date) -> some View {
        let total = max(1, end.timeIntervalSince1970 - Double(book.last?.endedAtMs ?? 0) / 1000)
        let subtitle = "Poi " + exercise + (book.next?.reps.map { " × \($0)" } ?? "")
        return TimelineView(.periodic(from: .now, by: 1)) { context in
            let remaining = max(0, Int(ceil(end.timeIntervalSince(context.date))))
            P1Dial(series: "Serie \(book.index)", title: "Recupero",
                   value: String(format: "%d:%02d", remaining / 60, remaining % 60),
                   detail: subtitle, fraction: Double(remaining) / total,
                   action: .skip, menu: openOptions) {
                if book.restEnd == end { session.update(book.skipRest()) }
            }
        }.task(id: end) {
            do { try await Task.sleep(for: .seconds(max(0, end.timeIntervalSinceNow))) }
            catch { return }
            if !Task.isCancelled && book.restEnd == end { session.update(book.skipRest()) }
        }
    }

    private func crownInput(_ stamp: Int) -> P1Dial.Crown? {
        guard session.canEdit, menuAvailable, !options, let mode = session.selectedMode else { return nil }
        if session.editingMode {
            let index = P1Wire.modes.firstIndex(of: mode) ?? 0
            return .init(value: Double(index), range: 0...(P1Wire.modes.count - 1),
                         forMode: true) { session.rotate($0, modeField: true, version: stamp) }
        }
        guard let kg = session.selectedKG, let range = P1Wire.range(forMode: mode) else { return nil }
        return .init(value: Double(kg), range: range, forMode: false) {
            session.rotate($0, modeField: false, version: stamp)
        }
    }

    private var setup: some View {
        let stamp = session.epoch
        let mode = session.selectedMode ?? ""
        let selected = session.selectedKG
        let range = P1Wire.range(forMode: mode)
        let confirmed = radio.connected && selected == radio.kg && mode == radio.mode
        let unit = mode == "Speed" || mode == "Chain" ? "kg max/cavo" :
            (mode == "Eccentric" ? "kg in discesa/cavo" : "kg/cavo")
        var detail = unit + (book.next.map { " · " + $0.exercise } ?? "")
        var action: P1Dial.Action = .hint("Controlla la P1 Max")
        var send: () -> Void = {}
        if session.editingMode {
            detail = range.map { "\($0.lowerBound)–\($0.upperBound) kg/cavo" } ?? "Ruota la Crown"
            action = .button("Fine", "checkmark")
            send = session.toggleMode
        } else if !radio.connected {
            if radio.failed { detail = "P1 Max non trovata" }
            action = .button(radio.failed ? "Riprova" : "Connetti P1 Max", "antenna.radiowaves.left.and.right")
            send = { session.connect(version: stamp) }
        } else if let kg = selected, let range, session.canEdit {
            if !range.contains(kg) {
                detail = "Minimo \(range.lowerBound) kg/cavo"
                action = .hint("Regola con la Crown")
            } else if !confirmed {
                detail = unit + " · proposta"
                if radio.canConfigure(kg: kg, mode: mode) {
                    action = .button("Imposta \(kg) kg", "checkmark")
                    send = { session.configure(kg, mode: mode, version: stamp) }
                }
            } else if radio.canStart {
                if session.actionReadyUntil != nil { detail = unit + " · Tasto pronto" }
                action = .hold(kg)
                send = { session.start(kg, mode: mode, version: stamp) }
            } else {
                action = .hint("Ferma i cavi")
            }
        }
        var dial = P1Dial(series: series, title: modeTitle(mode), value: selected.map(String.init) ?? "–",
                          detail: detail,
                          action: action, perform: send)
        dial.version = stamp
        dial.menu = openOptions
        if let input = crownInput(stamp) {
            dial.mode = session.toggleMode
            dial.crown = input
            if session.editingMode { dial.weight = session.toggleMode }
            else if confirmed && radio.canStart {
                dial.weight = { session.prepareAction(version: stamp) }
            }
        }
        dial.pressing = $session.pressing
        return dial
    }

    private func openOptions() {
        guard session.active, menuAvailable, !session.pressing else { return }
        session.abandonEdits()
        options = true
    }

    @ViewBuilder private var controls: some View {
        VStack(spacing: 6) {
            Text(verbatim: exercise).font(.headline)
            if let target = book.next {
                let items = [target.kg.map { "\($0) kg/cavo" }, target.reps.map { "\($0) rip." },
                             target.rir.map { "RIR " + $0 }].compactMap { $0 }
                if !items.isEmpty { Text(verbatim: items.joined(separator: " · ")).font(.footnote) }
                if !target.setup.isEmpty { Text(verbatim: target.setup).font(.caption2) }
            }
            if radio.connected {
                Button("Disconnetti") { options = false; radio.disconnect() }
            } else {
                if !book.finished {
                    Button("Segna serie") { options = false; session.manual = Date() }
                }
                if book.finished || (book.plan != nil && book.index == 0) {
                    Button("Serie libera") { free = true }
                        .confirmationDialog("Passa alla serie libera?", isPresented: $free) {
                            Button("Serie libera") { options = false; session.update(book.startFree()) }
                        }
                }
                if book.index > 0 && !book.finished {
                    Button("Termina") { finish = true }
                        .confirmationDialog("Chiudi l’allenamento?", isPresented: $finish) {
                            Button("Termina e salva") { options = false; session.update(book.finish(), upload: true) }
                        }
                }
            }
            Button {
                showButtonHelp.toggle()
            } label: {
                Label("Tasto Azione", systemImage: "bolt.fill")
                    .font(.footnote)
            }
            if showButtonHelp {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Impostazioni → Tasto Azione → Comando rapido → Serie P1 Max")
                    Text("A peso confermato, premi per avviare. Premi di nuovo per fermare.")
                    Text("Se richiesto, tocca i kg e premi il tasto entro 15 secondi.")
                }
                .font(.caption2)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
            }
            coachControls
        }
    }

    private var coachTitle: String {
        switch coach.state {
        case .local, .unpaired: return "Collega Daily Coach"
        case .pending: return "Verifica collegamento"
        case .offline, .failed: return "Riprova Daily Coach"
        case .linked: return "Sincronizza"
        }
    }

    @ViewBuilder private var coachControls: some View {
        if book.hasPending { Text("Salvato sul Watch").font(.caption2).foregroundStyle(.secondary) }
        if case .pending(let code) = coach.state {
            Text(verbatim: code).font(.title3.monospaced())
        }
        if coach.syncing { Waiting("Daily Coach") }
        else {
            Button(coachTitle) { coach.refresh(pair: coach.needsPairing) }
                .font(.footnote)
        }
    }
}

private func modeTitle(_ key: String) -> String {
    switch key {
    case "Standard": return "Standard"
    case "Eccentric": return "Eccentrica"
    case "Chain": return "Catena"
    case "Speed": return "Velocità"
    default: return "P1 Max"
    }
}

@MainActor private struct Review: View {
    @ObservedObject var session: Session
    let sample: P1RadioSet?
    let end: Date
    @State private var weight: Double?
    @State private var reps: Double?
    @State private var mode = "Standard"
    @State private var chooseMode = false
    @State private var step: Int
    @State private var discard = false

    init(session: Session, sample: P1RadioSet?, end: Date) {
        self.session = session
        self.sample = sample
        self.end = end
        _step = State(initialValue: Session.reviewStep(sample))
    }
    private var bodyweight: Bool { session.diary.next?.bodyweight == true }
    private var kg: Int? { bodyweight ? nil : weight.map { Int($0.rounded()) } ?? sample?.kg }
    private var count: Int { reps.map { Int($0.rounded()) } ?? sample?.reps ?? 0 }

    var body: some View {
        VStack(spacing: 3) {
            if session.saveFailed { Text("Salvataggio fallito").font(.footnote).foregroundStyle(.orange) }
            if step == 0 && !bodyweight {
                Text("Peso usato").font(.headline)
                CrownReading(choice: $weight, measured: sample?.kg, bounds: 1...75,
                             unit: "kg/cavo", label: "Peso per cavo", editable: true)
                if sample?.mode == nil {
                    Button(modeTitle(mode)) { chooseMode = true }
                    .font(.caption2).buttonStyle(.plain).foregroundStyle(.orange)
                    .confirmationDialog("Modalità", isPresented: $chooseMode) {
                        ForEach(P1Wire.modes, id: \.self) { value in
                            Button(modeTitle(value)) { mode = value }
                        }
                    }
                }
                Button("Avanti") { step = 1 }.disabled(kg == nil)
            } else if step < 2 {
                let heading = sample?.provisionalReps == true ? "Conferma ripetizioni" : "Ripetizioni fatte"
                Text(verbatim: heading).font(.headline)
                CrownReading(choice: $reps, measured: sample?.reps, bounds: 1...999, unit: "rip.",
                             label: heading, editable: true)
                Button(sample?.provisionalReps == true ? "Conferma" : "Avanti") { step = 2 }
                    .disabled(!(1...999).contains(count))
            } else {
                Text("\(count) rip." + (kg.map { " · \($0) kg/cavo" } ?? "")).font(.caption2)
                Text("Salva con RIR").bold()
                ForEach([["0","1","2"],["3","4+","–"]], id: \.self) { row in
                    HStack(spacing: 4) {
                        ForEach(row, id: \.self) { level in
                            Button(level) {
                                session.record(id: sample?.id, at: end, reps: count, kg: kg,
                                               rir: level == "–" ? nil : level, mode: sample?.mode ?? mode)
                            }.accessibilityLabel(level == "–" ? "Salva senza RIR" : "Salva con RIR " + level)
                        }
                    }
                }
            }
            Button(step == 0 || (bodyweight && step == 1) ? "Annulla" : (step == 2 ? "Correggi" : "Indietro")) {
                if step > 0 && !(bodyweight && step == 1) { step -= 1 }
                else if sample != nil { discard = true }
                else { session.manual = nil; session.saveFailed = false }
            }.buttonStyle(.plain).font(.caption).foregroundStyle(.secondary)
        }
        .confirmationDialog("Scartare la serie?", isPresented: $discard) {
            Button("Scarta", role: .destructive) {
                if let id = sample?.id { session.radio.consume(id: id) }
                session.saveFailed = false
            }
        }
    }
}

private struct Waiting: View {
    let title: String
    init(_ title: String) { self.title = title }

    var body: some View {
        HStack(spacing: 6) {
            ProgressView().controlSize(.small)
            Text(verbatim: title).font(.footnote).lineLimit(2)
        }
    }
}

private struct Reading: View {
    let value: Int?
    let unit: String
    var edited = false

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 5) {
            Text(verbatim: value.map { String($0) } ?? "–")
                .font(.largeTitle.bold()).monospacedDigit()
                .foregroundStyle(edited ? Color.orange : Color.primary)
            Text(verbatim: unit).font(.footnote).foregroundStyle(.secondary)
        }
        .lineLimit(1)
    }
}

// One focus target per screen. Keep fractional turns until the number is
// displayed or submitted, and never transmit from the Crown binding itself.
private struct CrownReading: View {
    @Binding var choice: Double?
    let measured: Int?
    let bounds: ClosedRange<Int>
    let unit: String
    let label: String
    let editable: Bool
    var frozen = false

    private var raw: Double {
        choice ?? Double(min(bounds.upperBound, max(bounds.lowerBound, measured ?? bounds.lowerBound)))
    }
    private var value: Int? { choice.map { Int($0.rounded()) } ?? measured }
    private var canEdit: Bool { editable && !frozen }

    var body: some View {
        HStack(spacing: 6) {
            Reading(value: value, unit: unit, edited: value != measured)
            if editable {
                Image(systemName: "digitalcrown.horizontal.arrow.clockwise")
                    .font(.footnote).foregroundStyle(.orange)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .p1Crown(.init(value: raw, range: bounds, forMode: false) { choice = $0 }, frozen: !canEdit)
        .accessibilityLabel(Text(verbatim: label))
        .accessibilityValue(Text(verbatim: value.map { String($0) } ?? "Non disponibile"))
    }
}
