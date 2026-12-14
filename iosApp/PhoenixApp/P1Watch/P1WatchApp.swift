import SwiftUI
import WatchKit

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
    private var previousTrial = false

    // Crown edits are proposals. The snapshot and the chosen pair must
    // still match at the explicit tap, including equal-load mode changes.
    @Published private(set) var editingMode = false
    @Published private(set) var modeSelection: Double?
    private var previousMode: String?
    var selectedMode: String? {
        guard let index = modeSelection.map({ Int($0.rounded()) }),
              P1Wire.modes.indices.contains(index) else { return radio.mode }
        return P1Wire.modes[index]
    }
    var changedMode: Bool { selectedMode != radio.mode }
    var selectedKG: Int? {
        if changedMode { return selectedMode.flatMap { P1Wire.presetKG(forMode: $0) } }
        return choice.map { Int($0.rounded()) } ?? radio.kg
    }
    private func cancelEdit() {
        choice = nil
        editingMode = false
        modeSelection = nil
        pressing = false
    }
    var standardTarget: Bool {
        diary.next?.kg.map { (2...10).contains($0) } ?? true
    }
    // A matching preset is an idle edit only. It never makes a high-load
    // prescription eligible for Standard configuration or remote activation.
    var modeTarget: Bool {
        guard let kg = diary.next?.kg, !standardTarget else { return true }
        return P1Wire.modes.contains { $0 != "Standard" && P1Wire.presetKG(forMode: $0) == kg }
    }
    func toggleMode() {
        guard validContext(epoch), modeTarget, !pressing, radio.canConfigure,
              let current = radio.mode, P1Wire.modes.contains(current) else { return }
        epoch &+= 1
        if editingMode {
            cancelEdit()
        } else {
            choice = nil
            editingMode = true
        }
    }
    func rotate(_ newValue: Double, modeField: Bool, version: Int) {
        guard validContext(version), !pressing, radio.canConfigure,
              modeTarget, editingMode == modeField, newValue.isFinite else { return }
        if modeField {
            guard (0...Double(P1Wire.modes.count - 1)).contains(newValue) else { return }
            modeSelection = newValue
        } else {
            guard radio.trialVerified, radio.mode == "Standard", diary.next?.kg == nil,
                  (2...75).contains(newValue) else { return }
            choice = newValue
        }
    }
    func mayChangeMode(_ key: String, kg: Int, version: Int) -> Bool {
        guard validContext(version), editingMode, changedMode, !pressing,
              selectedMode == key, P1Wire.presetKG(forMode: key) == kg,
              radio.canConfigure(kg: kg, mode: key) else { return false }
        // Changing back to Standard prepares the low-load Stop check.
        return key == "Standard" ? standardTarget : (diary.next?.kg == nil || diary.next?.kg == kg)
    }
    func changeMode(_ key: String, kg: Int, version: Int) {
        guard mayChangeMode(key, kg: kg, version: version) else { return }
        epoch &+= 1
        cancelEdit()
        _ = radio.configure(kg: kg, mode: key)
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
        epoch &+= 1
        active = phase == .active
        cancelEdit()
        guard active else {
            if phase == .background { radio.disconnect() } else { radio.suspendIntents() }
            return
        }
        let before = diary.plan?.date
        if manual == nil && !radio.connected && !radio.connecting &&
            !radio.uncertain && !radio.busy && radio.completed == nil && !radio.canStop {
            if !diary.refreshDay() { saveFailed = true }
        }
        if before != diary.plan?.date || Date().timeIntervalSince(lastRefresh) > 60 {
            lastRefresh = Date()
            coach.refresh()
        }
    }

    private func radioChanged() {
        epoch &+= 1
        if previousKG != radio.kg || previousMode != radio.mode || !radio.canConfigure {
            cancelEdit()
        }
        previousMode = radio.mode
        previousKG = radio.kg
        if active && !previousTrial && radio.trialRunning { WKInterfaceDevice.current().play(.click) }
        previousTrial = radio.trialRunning
        objectWillChange.send()
    }

    private func validContext(_ version: Int) -> Bool {
        version == epoch && active && radio.idle && !radio.running && !radio.canStop && !radio.settling && !saveFailed && !diary.storageUnavailable &&
            (diary.restEnd.map { $0 <= Date() } ?? true) && radio.completed == nil &&
            !radio.uncertain && diary.next?.bodyweight != true && !diary.finished && manual == nil
    }

    func configure(_ kg: Int, version: Int) {
        guard validContext(version), standardTarget, !editingMode, !pressing, radio.mode == "Standard",
              radio.canConfigure(kg: kg, mode: "Standard"), (2...10).contains(kg) else { return }
        if radio.trialVerified {
            let selected = diary.next?.kg ?? choice.map { Int($0.rounded()) }
            guard selected == kg else { return }
        } else if kg != 2 { return }
        _ = radio.configure(kg: kg)
    }

    func start(_ kg: Int, trial: Bool, version: Int) {
        guard validContext(version), standardTarget, !editingMode, radio.mode == "Standard",
              (2...10).contains(kg), radio.kg == kg, trial ? radio.canTrial : radio.canStart,
              choice.map({ Int($0.rounded()) == kg }) ?? true,
              trial ? kg == 2 : (diary.next?.kg ?? kg) == kg else { return }
        _ = radio.start(kg: kg, trial: trial)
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
        cancelEdit()
        saveFailed = false
        if diary.finished || diary.next?.bodyweight == true { radio.disconnect() }
        WKInterfaceDevice.current().play(.success)
        coach.refresh()
    }

    func abandonEdits() {
        epoch &+= 1
        cancelEdit()
        radio.suspendIntents()
    }

    func update(_ success: Bool, upload: Bool = false) {
        saveFailed = !success
        if success && upload { coach.refresh() }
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

    @State private var options = false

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
            } else if radio.settling || radio.busy {
                Waiting(radio.settling ? "Conteggio finale" : "Conferma P1 Max")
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
            } else if !radio.connected {
                entry
            } else if radio.idle {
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
        .sheet(isPresented: $options) {
            ScrollView { controls }
                .privacySensitive()
        }
    }

    private var entry: some View {
        let manual = book.next?.bodyweight == true
        let target = book.next?.kg
        let reps = book.next?.reps
        let big = manual ? reps.map(String.init) : target.map(String.init)
        let note = manual ? "Corpo libero" : target == nil ? "Standard" : "kg/cavo previsti"
        return P1Dial(series: series, title: exercise, value: big ?? "P1",
                      detail: radio.failed ? "P1 Max non trovata" : note,
                      action: manual ? .button("Segna serie", "checkmark") :
                        .button(radio.failed ? "Riprova" : "Connetti P1 Max", "antenna.radiowaves.left.and.right"),
                      menu: openOptions) {
            guard session.active, menuAvailable, !options else { return }
            if manual { session.manual = Date() } else { radio.connect() }
        }
    }

    private var effort: some View {
        let count = radio.reps
        let target = book.next?.reps
        let trial = radio.trialRunning
        let title = trial ? "Premi Stop ora" : (radio.running ? exercise : "Conferma P1 Max")
        let kg = radio.kg.map { "\($0) kg/cavo" } ?? "Attendo la P1 Max"
        let fraction = target.flatMap { goal in count.map { Double($0) / Double(goal) } }
        return P1Dial(series: series, title: title, value: trial ? "2" : count.map(String.init) ?? "–",
                      suffix: trial ? "" : target.map { "/\($0)" } ?? "",
                      detail: trial ? "kg/cavo" : kg, fraction: trial ? nil : fraction,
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
        guard session.active, radio.canConfigure, menuAvailable, !options else { return nil }
        if session.editingMode {
            let index = P1Wire.modes.firstIndex(of: radio.mode ?? "") ?? 0
            return .init(value: session.modeSelection ?? Double(index), range: 0...(P1Wire.modes.count - 1),
                         forMode: true) { session.rotate($0, modeField: true, version: stamp) }
        }
        guard radio.trialVerified, radio.mode == "Standard", book.next?.kg == nil, let kg = radio.kg else {
            return nil
        }
        return .init(value: session.choice ?? Double(kg), range: 2...75, forMode: false) {
            session.rotate($0, modeField: false, version: stamp)
        }
    }

    private var setup: some View {
        let stamp = session.epoch
        let mode = session.selectedMode ?? ""
        let measured = radio.kg
        let target = book.next?.kg
        let selected = session.selectedKG
        let changing = session.changedMode
        let trial = mode == "Standard" && !radio.trialVerified
        let adjustable = radio.canConfigure && session.modeTarget && session.active
        let shown = selected.map(String.init) ?? "–"
        let manual = P1Dial.Action.hint("Avvia sulla P1 Max")
        let confirm = P1Dial.Action.button("Imposta", "checkmark")
        let unit = mode == "Speed" || mode == "Chain" ? "kg max/cavo" : "kg/cavo"
        var detail = unit + (book.next.map { " · " + $0.exercise } ?? "")
        var action: P1Dial.Action = manual
        var send: () -> Void = {}
        if changing, let kg = selected {
            detail = unit + " proposti"
            if session.mayChangeMode(mode, kg: kg, version: stamp) {
                action = confirm
                send = { session.changeMode(mode, kg: kg, version: stamp) }
            } else {
                detail = "Obiettivo \(target.map(String.init) ?? "–") kg/cavo"
                action = .button("Annulla", "xmark")
                send = session.toggleMode
            }
        } else if session.editingMode {
            detail = "Ruota la Crown"
            action = .button("Fine", "checkmark")
            send = session.toggleMode
        } else if !session.standardTarget, let target {
            if measured != target { action = .hint("Imposta \(target) kg sulla P1") }
        } else if !radio.canConfigure {
            if measured == nil { action = .hint("Verifica sulla P1") }
            else if measured != target && target != nil { action = .hint("Regola sulla P1 Max") }
        } else if mode != "Standard" {
            if let target, target != measured { action = .hint("Regola sulla P1 Max") }
        } else if trial {
            if radio.canTrial {
                detail = "2 kg/cavo · Prova Stop"
                action = .hold(2)
                send = { session.start(2, trial: true, version: stamp) }
            } else if radio.canConfigure(kg: 2, mode: mode) {
                detail = "kg/cavo · Prova Stop"
                action = .button("Imposta 2 kg", "checkmark")
                send = { session.configure(2, version: stamp) }
            }
        } else if let kg = target ?? selected, kg != measured {
            if target == nil { detail = "kg/cavo proposti" }
            if radio.canConfigure(kg: kg, mode: mode) {
                action = .button(target == nil ? "Imposta" : "Imposta \(kg) kg", "checkmark")
                send = { session.configure(kg, version: stamp) }
            } else {
                action = .hint("Imposta sulla P1 Max")
            }
        } else if let kg = measured, radio.canStart {
            action = .hold(kg)
            send = { session.start(kg, trial: false, version: stamp) }
        }
        let progress = selected.map { Double($0) / 75.0 }
        var dial = P1Dial(series: series, title: modeTitle(mode), value: shown,
                          detail: detail, fraction: progress, action: action, perform: send)
        dial.version = stamp
        dial.menu = openOptions
        if adjustable {
            dial.mode = { session.toggleMode() }
            dial.crown = crownInput(stamp)
        }
        if session.editingMode { dial.weight = { session.toggleMode() } }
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
    @State private var step = 0
    @State private var discard = false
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
                Text("Ripetizioni fatte").font(.headline)
                CrownReading(choice: $reps, measured: sample?.reps, bounds: 1...999, unit: "rip.",
                             label: "Ripetizioni fatte", editable: true)
                Button("Avanti") { step = 2 }.disabled(!(1...999).contains(count))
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
        .onAppear {
            if sample?.kg != nil { step = sample?.reps == nil ? 1 : 2 }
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
    @FocusState private var focused: Bool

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
        .focusable(editable)
        .focused($focused)
        .digitalCrownRotation(
            Binding(get: { raw }, set: { if canEdit { choice = $0 } }),
            from: Double(bounds.lowerBound), through: Double(bounds.upperBound), by: 1,
            sensitivity: .medium, isContinuous: false, isHapticFeedbackEnabled: true
        )
        .onTapGesture { if canEdit { focused = true } }
        .task(id: canEdit) {
            guard canEdit else { return }
            // Wait for the focusable node to mount, including after a confirmed change.
            await Task.yield()
            if !Task.isCancelled { focused = true }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: label))
        .accessibilityValue(Text(verbatim: value.map { String($0) } ?? "Non disponibile"))
        .accessibilityAdjustableAction { direction in
            guard canEdit else { return }
            let proposed = Int(raw.rounded()) + (direction == .increment ? 1 : -1)
            if bounds.contains(proposed) { choice = Double(proposed) }
        }
    }
}
