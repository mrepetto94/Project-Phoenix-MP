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
        choice = nil
        pressing = false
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
        if previousKG != radio.kg || !radio.canStart {
            choice = nil
            pressing = false
        }
        previousKG = radio.kg
        if active && !previousTrial && radio.trialRunning { WKInterfaceDevice.current().play(.click) }
        previousTrial = radio.trialRunning
        objectWillChange.send()
    }

    private func validContext(_ version: Int) -> Bool {
        version == epoch && active && !saveFailed && !diary.storageUnavailable &&
            (diary.restEnd.map { $0 <= Date() } ?? true) && radio.completed == nil &&
            !radio.uncertain && diary.next?.bodyweight != true && !diary.finished && manual == nil &&
            (diary.next?.kg.map { (2...10).contains($0) } ?? true)
    }

    func configure(_ kg: Int, version: Int) {
        guard validContext(version), radio.canConfigure else { return }
        if radio.trialVerified {
            let selected = diary.next?.kg ?? choice.map { Int($0.rounded()) }
            guard selected == kg else { return }
        } else if kg != 2 { return }
        _ = radio.configure(kg: kg)
    }

    func start(_ kg: Int, trial: Bool, version: Int) {
        guard validContext(version), radio.kg == kg,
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
        choice = nil
        saveFailed = false
        if diary.finished || diary.next?.bodyweight == true { radio.disconnect() }
        WKInterfaceDevice.current().play(.success)
        coach.refresh()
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

    var body: some View {
        Group {
            if radio.canStop {
                VStack(spacing: 4) {
                    Button("Stop", role: .destructive) { radio.stop() }
                        .buttonStyle(.borderedProminent).tint(.red).font(.title2.bold())
                    if radio.trialRunning { Text("Premi Stop ora").bold() }
                    else if radio.running { Reading(value: radio.reps, unit: "rip.") }
                    else { Waiting("Conferma P1 Max") }
                    if let kg = radio.kg { Text("\(kg) kg/cavo").font(.footnote) }
                }
            } else if radio.uncertain {
                VStack {
                    Text("Verifica lo Stop sulla P1 Max").bold()
                    Button("È ferma") { radio.clearUncertainty() }
                }
            } else if radio.running {
                VStack {
                    Text("Stop sulla P1 Max").bold().foregroundStyle(.orange)
                    Reading(value: radio.reps, unit: "rip.")
                    if let kg = radio.kg { Text("\(kg) kg/cavo").font(.footnote) }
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
            } else {
                ScrollView {
                    VStack(spacing: 6) {
                        if session.saveFailed { Text("Salvataggio fallito").foregroundStyle(.orange) }
                        if book.finished {
                            Image(systemName: "checkmark.circle.fill").font(.largeTitle).foregroundStyle(.mint)
                            Text("Completato").font(.headline)
                            Text("\(book.index) serie salvate").font(.footnote)
                        } else if let end = book.restEnd, end > Date() {
                            Rest(end: end) { session.update(book.skipRest()) }
                            heading
                        } else {
                            heading
                            training
                        }
                        if radio.connected {
                            Button("Disconnetti") { radio.disconnect() }
                        }
                        if !radio.connected {
                            if book.finished || (book.plan != nil && book.index == 0) {
                                Button("Serie libera") { free = true }
                                    .confirmationDialog("Passa alla serie libera?", isPresented: $free) {
                                        Button("Serie libera") { session.update(book.startFree()) }
                                    }
                            }
                            if book.index > 0 && !book.finished {
                                Button("Termina") { finish = true }
                                    .confirmationDialog("Chiudi l’allenamento?", isPresented: $finish) {
                                        Button("Termina e salva") { session.update(book.finish(), upload: true) }
                                    }
                            }
                        }
                        coachControls
                    }
                }
            }
        }
        .privacySensitive()
        .font(.callout)
        .multilineTextAlignment(.center)
        .minimumScaleFactor(0.78)
        .onChange(of: phase, initial: true) { _, current in session.phase(current) }
    }

    @ViewBuilder private var heading: some View {
        if let target = book.next {
            Text("\(target.warmup ? "Riscaldamento" : "Serie") \(book.index + 1)/\(book.count)")
                .font(.caption2).foregroundStyle(.mint)
            Text(verbatim: target.exercise).font(.headline).lineLimit(2)
            let goals = [target.bodyweight ? "Corpo libero" : target.kg.map { "\($0) kg/cavo" },
                         target.reps.map { "\($0) rip." }, target.rir.map { "RIR " + $0 }].compactMap { $0 }
            if !goals.isEmpty {
                Text(verbatim: goals.joined(separator: " · ")).font(.caption2).foregroundStyle(.secondary)
            }
            if !target.setup.isEmpty { Text(verbatim: target.setup).font(.caption2) }
        } else {
            Text("Serie libera · \(book.index + 1)").font(.headline)
        }
    }

    @ViewBuilder private var training: some View {
        let stamp = session.epoch
        if !radio.connected {
            if book.next?.bodyweight != true {
                if radio.failed { Text("P1 Max non disponibile. Scollega le altre app.").font(.footnote) }
                Button("Connetti P1 Max") { radio.connect() }
                    .buttonStyle(.borderedProminent).tint(.blue)
            }
            Button("Segna serie") { session.manual = Date() }
        } else if !radio.idle {
            Waiting("Lettura P1 Max")
        } else if book.next?.kg.map({ !(2...10).contains($0) }) == true ||
                    radio.mode != "Standard" || !(2...10).contains(radio.kg ?? 0) {
            Reading(value: radio.kg, unit: "kg/cavo")
            Text("Regola e avvia sulla P1 Max").font(.footnote).foregroundStyle(.mint)
        } else if !radio.trialVerified {
            Text("Verifica Stop · 2 kg/cavo").bold()
            if radio.canTrial {
                Text("Stop fisico a portata di mano").font(.caption2)
                hold(2, trial: true)
            } else if radio.canConfigure {
                Button("Imposta 2 kg/cavo") { session.configure(2, version: stamp) }
            }
        } else if let kg = radio.kg {
            if book.next?.kg != nil {
                Reading(value: kg, unit: "kg/cavo")
            } else {
                CrownReading(choice: $session.choice, measured: kg, bounds: 2...10, unit: "kg/cavo",
                             label: "Chilogrammi per cavo", editable: radio.canConfigure && session.active,
                             frozen: session.pressing)
            }
            let chosen = book.next?.kg ?? session.choice.map { Int($0.rounded()) } ?? kg
            if chosen != kg {
                Button("Imposta \(chosen) kg/cavo") { session.configure(chosen, version: stamp) }
                    .disabled(!radio.canConfigure)
            } else if radio.canStart {
                hold(kg, trial: false)
            }
        }
    }

    private func hold(_ kg: Int, trial: Bool) -> some View {
        let stamp = session.epoch
        return HoldToStart(kg: kg, pressing: $session.pressing) {
            session.start(kg, trial: trial, version: stamp)
        }.id(stamp).disabled(!session.active || session.saveFailed)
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

private struct Rest: View {
    let end: Date
    let done: () -> Void
    var body: some View {
        VStack(spacing: 2) {
            Text("Recupero").foregroundStyle(.mint)
            Text(end, style: .timer).font(.largeTitle.bold()).monospacedDigit()
            Button("Salta", action: done)
        }
        .task(id: end) {
            do { try await Task.sleep(for: .seconds(max(0, end.timeIntervalSinceNow))) }
            catch { return }
            if !Task.isCancelled { done() }
        }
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
                    Button(mode) { chooseMode = true }
                    .font(.caption2).buttonStyle(.plain).foregroundStyle(.mint)
                    .confirmationDialog("Modalità", isPresented: $chooseMode) {
                        ForEach(["Standard", "Eccentric", "Chain", "Speed"], id: \.self) { value in
                            Button(value) { mode = value }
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

// Same deliberate confirmation for a check and for a working set. The
// enclosing view is keyed by the live authorization token. A changed reading
// drops an in-flight gesture, and the link rechecks permission on completion.
private struct HoldToStart: View {
    let kg: Int
    @Binding var pressing: Bool
    let action: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let duration = 1.2

    var body: some View {
        Text("Tieni per avviare · \(kg) kg/cavo")
            .font(.callout.bold()).lineLimit(2)
            .frame(maxWidth: .infinity, minHeight: 46)
            .background {
                Capsule().fill(.mint.opacity(0.20))
                Capsule().fill(.mint.opacity(0.40))
                    .scaleEffect(x: pressing ? 1 : 0, anchor: .leading)
                    .animation(pressing && !reduceMotion ? .linear(duration: duration) : nil, value: pressing)
            }
            .clipShape(Capsule())
            .contentShape(Capsule())
            .accessibilityAddTraits(.isButton)
            .accessibilityHint("Tieni premuto per confermare il peso e avviare.")
            .onLongPressGesture(minimumDuration: duration, maximumDistance: 16) {
                action()
            } onPressingChanged: { pressing = $0 }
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
                .foregroundStyle(edited ? Color.mint : Color.primary)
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
                    .font(.footnote).foregroundStyle(.mint)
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
