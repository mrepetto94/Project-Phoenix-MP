#!/usr/bin/env bash
# Exercise the production Watch session with a temporary journal, no iPhone,
# no WatchConnectivity, no Bluetooth and no network or HealthKit access.
set -euo pipefail
src="$(cd "$(dirname "$0")/../iosApp/PhoenixApp/P1Watch" && pwd)"
generate() {
    cat "$src/P1WatchDiary.swift"
    cat "$src/P1RadioCodec.swift"
    cat <<'SWIFT'

// No UI or haptics are delivered during this test.
enum ScenePhase { case active, inactive, background }
struct WKInterfaceDevice {
    enum Feedback { case click, success }
    static func current() -> Self { Self() }
    func play(_ haptic: Feedback) {}
}
protocol ObservableObject: AnyObject {}
struct Change { func send() {} }
extension ObservableObject { var objectWillChange: Change { Change() } }
@propertyWrapper struct Published<Value> { var wrappedValue: Value }

@MainActor
final class P1SoloCoach {
    var onChange: (() -> Void)?
    var mayReplacePlan: (() -> Bool)?
    private(set) var refreshes = 0
    init(_ book: P1WatchDiary) {}
    func refresh() { refreshes += 1 } // The phone and coach are permanently offline.
}

@MainActor
final class P1DirectRadio {
    var onChange: (() -> Void)?
    var connected = false, connecting = false, uncertain = false, busy = false
    var settling = false
    var reps: Int?
    var provisionalReps = false
    var canStop = false, running = false, trialRunning = false
    var canStart = false, trialVerified = false, canConfigure = false
    var canTrial: Bool {
        guard idle, canConfigure, !trialVerified, let mode, let kg else { return false }
        return P1Wire.range(forMode: mode)?.lowerBound == kg
    }
    var idle: Bool { connected && !busy && !running && !canStop }
    var mode: String?
    var kg: Int?
    var completed: P1RadioSet?
    private(set) var starts: [(kg: Int, mode: String, trial: Bool)] = []
    private(set) var loads: [Int] = []
    private(set) var suspensions = 0, disconnects = 0, consumed = 0
    private(set) var queued = false

    private(set) var connects = 0
    func connect() {
        connects += 1
        connecting = true
        onChange?()
    }
    func reading(_ kg: Int, armed: Bool = true) {
        if mode == nil { mode = "Standard" }
        self.kg = kg
        busy = false
        connected = true
        connecting = false
        trialVerified = armed
        canConfigure = true
        canStart = armed
        onChange?()
    }
    // Count every call, even one that the real BLE engine would reject.
    func start(kg: Int, mode: String, trial: Bool) -> Bool {
        starts.append((kg, mode, trial))
        canConfigure = false
        queued = true
        busy = true
        canStop = true
        canStart = false
        onChange?()
        return true
    }
    private(set) var settings: [String] = []
    func canConfigure(kg: Int, mode: String) -> Bool {
        canConfigure && idle && !uncertain && !settling && completed == nil &&
            (mode != self.mode || kg != self.kg) && P1Wire.range(forMode: mode)?.contains(kg) == true
    }
    func configure(kg: Int, mode: String = "Standard") -> Bool {
        loads.append(kg)
        settings.append(mode)
        busy = true
        canStart = false
        canConfigure = false
        onChange?()
        return true
    }
    func moving(trial: Bool = false) {
        queued = false
        running = true
        trialRunning = trial
        busy = false
        onChange?()
    }
    func release(_ result: P1RadioSet? = nil) {
        queued = false
        busy = false
        running = false
        trialRunning = false
        canStop = false
        completed = result
        canConfigure = connected && result == nil
        canStart = canConfigure && trialVerified
        onChange?()
    }
    func consume(id: UUID) {
        precondition(completed?.id == id)
        consumed += 1
        completed = nil
        onChange?()
    }
    func suspendIntents() {
        suspensions += 1
        if queued { release() }
    }
    func disconnect() {
        disconnects += 1
        connected = false
        connecting = false
        mode = nil
        canConfigure = false
        trialVerified = false
        kg = nil
        release(completed)
    }
}

@MainActor
private enum SoloFixture {
    static let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    static let day = Date()
    static var file = root.appendingPathComponent("watch.json")
    static func book() -> P1WatchDiary { P1WatchDiary(fileURL: file, now: { day }) }
}
SWIFT

    # Keep the actual session implementation. Inject only the diary location.
    # Fail before emitting the runner if the production initializer changes.
    awk '
        /^private final class Session: ObservableObject/ {copy=1; print "@MainActor"}
        copy {
            injected += sub(/let book = P1WatchDiary\(\)/, "let book = SoloFixture.book()")
            print
            if (/^}/) {done=1; exit}
        }
        END {if (!done || injected != 1) exit 1}
    ' "$src/P1WatchApp.swift"

    cat <<'SWIFT'

@MainActor
private func exerciseSolo() throws {
    let fm = FileManager.default
    try fm.createDirectory(at: SoloFixture.root, withIntermediateDirectories: true)
    defer { try? fm.removeItem(at: SoloFixture.root) }
    var assertions = 0
    func check(_ ok: Bool, _ message: String, line: Int = #line) {
        guard ok else { fatalError("Line \(line) · \(message)") }
        assertions += 1
    }
    func set(_ exercise: String, _ kg: Int?, rest: Int = 0, bodyweight: Bool = false) -> P1WatchSet {
        P1WatchSet(exercise: exercise, reps: 10, kg: kg, rest: rest, rir: "2",
                   setup: "", bodyweight: bodyweight, warmup: false)
    }
    @MainActor func offline(_ targets: [P1WatchSet] = []) throws -> Session {
        SoloFixture.file = SoloFixture.root.appendingPathComponent(UUID().uuidString)
        let session = Session()
        if !targets.isEmpty {
            let plan = P1WatchPlan(date: session.diary.today, id: "solo", name: "Oggi", sets: targets)
            check(session.diary.apply(try JSONEncoder().encode(plan)), "fixture rejected")
        }
        session.phase(.active)
        check(session.coach.refreshes == 1 && session.active, "did not open offline")
        return session
    }

    do {
        let s = try offline()
        let radio = s.radio
        check(s.diary.plan == nil && s.coach.mayReplacePlan?() == true, "no free workout")
        radio.reading(2, armed: false)
        check(s.coach.mayReplacePlan?() == false, "coach can replace live session")
        s.start(2, trial: true, version: s.epoch)
        check(radio.starts.count == 1 && radio.starts[0].trial, "offline trial")
        radio.moving(trial: true)
        radio.release()
        radio.reading(6)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "automatic start or load")
        let epoch = s.epoch
        s.choice = 7
        s.pressing = true
        s.start(6, trial: false, version: epoch)
        check(radio.starts.count == 1, "unapplied Crown value")
        s.phase(.inactive)
        check(!s.active && !s.pressing && s.selectedKG == 7 && radio.suspensions == 1, "wrist down")
        s.start(6, trial: false, version: s.epoch)
        s.phase(.active)
        s.start(6, trial: false, version: epoch)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "gesture survived screen change")
        let beforeChange = s.epoch
        radio.reading(8)
        radio.reading(6)
        s.start(6, trial: false, version: beforeChange)
        s.start(7, trial: false, version: s.epoch)
        check(radio.starts.count == 1, "stale or mismatched weight")
        s.start(6, trial: false, version: s.epoch)
        check(radio.queued && radio.starts.count == 2, "fresh hold rejected")
        s.phase(.inactive)
        s.phase(.active)
        check(!radio.queued && radio.starts.count == 2, "queued action replayed on wake")
        s.start(6, trial: false, version: s.epoch)
        radio.moving()
        let beforeExit = s.epoch
        s.phase(.background)
        check(radio.disconnects == 1 && !s.active && !radio.connected, "background did not request release")
        s.phase(.active)
        radio.reading(6)
        s.start(6, trial: false, version: beforeExit)
        check(radio.starts.count == 3, "old gesture resumed after reconnect")
    }

    do {
        let s = try offline()
        let radio = s.radio
        radio.reading(2)
        s.configure(8, version: s.epoch)
        s.choice = 7
        s.configure(8, version: s.epoch)
        check(radio.loads.isEmpty, "free load without Crown selection")
        let stamp = s.epoch
        s.phase(.inactive)
        s.choice = 7
        s.configure(7, version: s.epoch)
        s.phase(.active)
        s.choice = 7
        s.configure(7, version: stamp)
        check(radio.loads.isEmpty, "stale load across wrist-down")
        radio.canConfigure = false
        s.configure(7, version: s.epoch)
        check(radio.loads.isEmpty, "load without radio authorization")
        radio.canConfigure = true
        s.configure(7, version: s.epoch)
        check(radio.loads == [7] && radio.starts.isEmpty, "explicit Crown load")
    }

    do {
        let s = try offline([set("Squat", 8)])
        let radio = s.radio
        radio.reading(6, armed: false)
        s.configure(8, version: s.epoch)
        s.configure(6, version: s.epoch)
        s.start(6, trial: true, version: s.epoch)
        check(radio.loads.isEmpty && radio.starts.isEmpty, "unverified non-trial load")
        s.prepare("Standard", target: 8, version: s.epoch)
        check(radio.loads == [2] && radio.starts.isEmpty, "explicit trial reduction")
        radio.reading(2, armed: false)
        s.start(2, trial: true, version: s.epoch)
        check(radio.starts.count == 1 && radio.starts[0].trial, "two kg exception")
        radio.release()
        radio.reading(2)
        let stamp = s.epoch
        radio.reading(6)
        s.configure(8, version: stamp)
        s.rotate(6, modeField: false, version: stamp)
        s.configure(6, version: s.epoch)
        s.start(6, trial: false, version: s.epoch)
        check(s.selectedKG == 8 && radio.loads == [2] && radio.starts.count == 1, "implicit override or stale version")
        radio.uncertain = true
        s.configure(8, version: s.epoch)
        radio.uncertain = false
        radio.canConfigure = false
        s.configure(8, version: s.epoch)
        check(radio.loads == [2], "load attempted while uncertain or blocked")
        radio.canConfigure = true
        s.configure(8, version: s.epoch)
        check(radio.loads == [2,8] && radio.starts.count == 1, "explicit prescribed load")
        s.start(8, trial: false, version: s.epoch)
        check(radio.starts.count == 1, "start before weight readback")
        radio.reading(8)
        s.start(8, trial: false, version: s.epoch)
        check(radio.starts.count == 2 && radio.starts[1].kg == 8, "prescribed load failed")
    }

    do {
        let target = 1
        let s = try offline([set("Squat", target)])
        s.radio.reading(2, armed: false)
        s.configure(2, version: s.epoch)
        s.start(2, trial: true, version: s.epoch)
        s.radio.reading(8)
        s.configure(target, version: s.epoch)
        s.start(8, trial: false, version: s.epoch)
        check(s.radio.starts.isEmpty && s.radio.loads.isEmpty, "unsupported target \(target) started")
    }
    for target in [2, 8, 10, 11, 28, 75] {
        let s = try offline([set("Squat", target)])
        s.radio.reading(target)
        s.start(target, trial: false, version: s.epoch)
        check(s.radio.starts.count == 1 && s.radio.starts[0].kg == target, "supported target \(target)")
    }

    do {
        let s = try offline([set("Squat", 8, rest: 180), set("Press", 6),
                             set("Push up", nil, bodyweight: true)])
        let radio = s.radio, book = s.diary
        let end = Date()
        let first = P1RadioSet(id: UUID(), kg: 8, reps: 7, mode: "Standard", endedAt: end)
        radio.reading(8)
        s.start(8, trial: false, version: s.epoch)
        radio.moving()
        s.record(id: first.id, at: end, reps: 7, kg: 8, rir: "2", mode: "Standard")
        check(book.index == 0 && book.pending.isEmpty, "logged an active set")
        radio.release(first)
        s.start(8, trial: false, version: s.epoch)
        s.record(id: UUID(), at: end, reps: 7, kg: 8, rir: "2", mode: "Standard")
        check(radio.starts.count == 1 && book.index == 0, "stale review")
        s.record(id: first.id, at: end, reps: 0, kg: 8, rir: "2", mode: "Standard")
        check(s.saveFailed && radio.consumed == 0 && book.pending.isEmpty, "lost failed review")
        s.record(id: first.id, at: end, reps: 7, kg: 8, rir: "2", mode: "Standard")
        check(!s.saveFailed && book.index == 1 && radio.consumed == 1, "retry failed")
        let prefix = book.latest
        s.record(id: first.id, at: end, reps: 7, kg: 8, rir: "2", mode: "Standard")
        check(book.latest == prefix && radio.consumed == 1 && book.pending.count == 1, "duplicate BLE save")
        check(book.next?.exercise == "Press" && book.last?.reps == 7, "prescription used as result")
        check(book.restEnd == end.addingTimeInterval(180), "wrong rest anchor")
        radio.reading(6)
        s.start(6, trial: false, version: s.epoch)
        s.configure(6, version: s.epoch)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "control during rest")
        let resumed = Session()
        resumed.phase(.active)
        check(resumed.diary.index == 1 && resumed.diary.restEnd == book.restEnd, "offline rest not restored")
        check(resumed.coach.mayReplacePlan?() == false, "mid-plan replacement")
        s.update(book.skipRest())
        s.start(6, trial: false, version: s.epoch)
        check(radio.starts.count == 2 && radio.starts[1].kg == 6, "second exercise")
        radio.moving()
        let second = P1RadioSet(id: UUID(), kg: 6, reps: 9, mode: "Standard", endedAt: Date())
        radio.release(second)
        s.record(id: second.id, at: second.endedAt, reps: 9, kg: 6, rir: nil, mode: "Standard")
        check(book.next?.bodyweight == true && !radio.connected && radio.disconnects == 1, "bodyweight handoff")
        radio.reading(6)
        s.start(6, trial: false, version: s.epoch)
        check(radio.starts.count == 2, "manual exercise armed")
        radio.disconnect()
        let mark = Date()
        s.manual = mark
        check(s.coach.mayReplacePlan?() == false, "manual review replaced")
        s.record(id: nil, at: mark.addingTimeInterval(-1), reps: 3, kg: nil, rir: nil, mode: "Standard")
        check(book.index == 2, "stale manual save")
        s.record(id: nil, at: mark, reps: 11, kg: nil, rir: nil, mode: "Standard")
        check(s.manual == nil && book.finished && book.index == 3 && book.pending.count == 1, "manual completion")
        check(book.last?.mode == "Bodyweight" && book.last?.kg == nil && book.last?.reps == 11, "bodyweight facts")
        let full = book.latest
        s.record(id: nil, at: mark, reps: 11, kg: nil, rir: nil, mode: "Standard")
        let journal = SoloFixture.book()
        check(!s.saveFailed && journal.latest == full && journal.index == 3 && journal.finished, "duplicate manual save")
        check(journal.pending.count == 1 && journal.pending.first == full, "offline upload lost")
        radio.reading(6)
        s.start(6, trial: false, version: s.epoch)
        check(radio.starts.count == 2 && radio.loads.isEmpty, "finished plan rearmed")
    }
    // The Crown can stage a free selection before either radio is available.
    // Preparation and activation are different gestures, including at 75 kg.
    let modes = [("Standard", 2), ("Eccentric", 6), ("Chain", 10), ("Speed", 10)]
    check(P1Wire.modes == modes.map { $0.0 }, "Crown mode order")
    for (index, pair) in modes.enumerated() {
        let (key, minimum) = pair
        let s = try offline()
        let r = s.radio
        check(s.canEdit && !r.connected && s.selectedMode == "Standard", "offline dial")
        let oldStamp = s.epoch
        s.rotate(72, modeField: false, version: oldStamp)
        check(s.selectedKG == 72, "weight before connection")
        s.toggleMode()
        s.rotate(Double(index), modeField: true, version: oldStamp)
        s.rotate(-1, modeField: true, version: s.epoch)
        s.rotate(Double(modes.count), modeField: true, version: s.epoch)
        s.rotate(.nan, modeField: true, version: s.epoch)
        check(s.editingMode && s.selectedMode == "Standard", "invalid or stale mode")
        s.rotate(Double(index), modeField: true, version: s.epoch)
        check(s.selectedMode == key, "Crown mode")
        if key != "Standard" { check(s.selectedKG == P1Wire.presetKG(forMode: key), "load carried into new mode") }
        s.connect(version: s.epoch)
        s.toggleMode()
        s.rotate(Double(minimum), modeField: false, version: s.epoch)
        check(s.selectedKG == minimum, "missing minimum")
        for invalid in [Double(minimum) - 1, 76.0, .infinity, -.infinity, .nan] {
            s.rotate(invalid, modeField: false, version: s.epoch)
            check(s.selectedKG == minimum, "out-of-range rotation")
        }
        s.rotate(75, modeField: false, version: s.epoch)
        s.connect(version: oldStamp)
        s.prepare(key, target: 75, version: s.epoch)
        s.configure(75, mode: key, version: s.epoch)
        s.start(75, mode: key, trial: false, version: s.epoch)
        check(s.selectedKG == 75 && r.connects == 0 && r.loads.isEmpty && r.starts.isEmpty, "offline command")
        let linkStamp = s.epoch
        s.connect(version: linkStamp)
        s.connect(version: linkStamp)
        check(r.connects == 1 && !s.canEdit && s.coach.mayReplacePlan?() == false, "duplicate link")
        r.reading(8, armed: key != "Standard")
        check(s.selectedMode == key && s.selectedKG == 75 && r.starts.isEmpty && r.loads.isEmpty, "lost offline draft or auto-send")
        let prepareStamp = s.epoch
        s.prepare(key, target: 75, version: linkStamp)
        s.prepare(key, target: 74, version: prepareStamp)
        s.start(8, trial: false, version: prepareStamp)
        s.configure(75, mode: key, version: prepareStamp)
        r.settling = true
        s.prepare(key, target: 75, version: prepareStamp)
        r.settling = false
        check(r.loads.isEmpty && r.starts.isEmpty, "stale or unverified setting")
        s.prepare(key, target: 75, version: prepareStamp)
        s.prepare(key, target: 75, version: prepareStamp)
        check(r.settings == [key] && r.loads == [minimum] && r.starts.isEmpty, "preparation must only set the minimum")
        r.mode = key
        r.reading(minimum, armed: false)
        check(s.selectedKG == 75 && s.trialLoad == minimum, "trial overwrote the working target")
        s.start(minimum, mode: key, trial: false, version: s.epoch)
        s.start(75, mode: key, trial: true, version: s.epoch)
        check(r.starts.isEmpty, "trial bypass")
        s.start(minimum, mode: key, trial: true, version: s.epoch)
        check(r.starts.count == 1 && r.starts[0].trial && r.starts[0].kg == minimum && r.starts[0].mode == key, "wrong trial")
        r.moving(trial: true)
        r.trialVerified = true
        r.release()
        check(s.selectedKG == 75 && s.stopCheck == .passed && s.trialLoad == nil, "Stop check lost target")
        check(r.loads == [minimum] && r.starts.count == 1, "trial completion sent an action")
        let configureStamp = s.epoch
        s.configure(75, mode: key, version: configureStamp)
        s.configure(75, mode: key, version: configureStamp)
        s.start(75, mode: key, trial: false, version: s.epoch)
        check(r.settings == [key, key] && r.loads == [minimum, 75] && r.starts.count == 1, "wrong load or start before readback")
        r.reading(75)
        s.start(75, mode: key, trial: false, version: configureStamp)
        s.start(75, mode: modes[(index + 1) % modes.count].0, trial: false, version: s.epoch)
        check(r.starts.count == 1, "stale or cross-mode start")
        let stamp = s.epoch
        s.start(75, mode: key, trial: false, version: stamp)
        s.start(75, mode: key, trial: false, version: stamp)
        check(r.starts.count == 2 && r.starts[1].kg == 75 && r.starts[1].mode == key && !r.starts[1].trial, "explicit start at maximum")
        r.moving()
        s.toggleMode()
        s.rotate(50, modeField: false, version: s.epoch)
        check(!s.canEdit && !s.editingMode && s.selectedKG == 75, "editing a running set")
    }
    for (key, minimum) in modes {
        let s = try offline([set("Squat", 28)])
        let r = s.radio
        r.mode = key
        r.reading(minimum, armed: false)
        let stamp = s.epoch
        check(s.selectedKG == 28 && s.trialLoad == minimum, "trial at minimum blocked by plan")
        s.phase(.inactive)
        s.phase(.active)
        s.start(minimum, mode: key, trial: true, version: stamp, target: 28)
        check(r.loads.isEmpty && r.starts.isEmpty, "stale trial hold survived wake")
        s.start(minimum, mode: key, trial: true, version: s.epoch, target: 28)
        check(r.starts.count == 1 && r.starts[0].trial && r.starts[0].mode == key, "trial at current minimum")
        r.moving(trial: true)
        r.release() // Keep the target editable but disarmed after expiry.
        s.configure(28, mode: key, version: s.epoch)
        s.start(minimum, mode: key, trial: false, version: s.epoch)
        check(s.selectedKG == 28 && s.trialLoad == minimum && s.stopCheck == .retry, "trial expiry lost the target")
        check(r.loads.isEmpty && r.starts.count == 1, "unverified trial armed a set")
        s.start(minimum, mode: key, trial: true, version: s.epoch)
        r.moving(trial: true)
        r.trialVerified = true
        r.release()
        check(s.selectedKG == 28 && r.loads.isEmpty && r.starts.count == 2, "successful retry sent a command")
    }
    do {
        // No plan: turn the Crown before the initial Stop check, then edit
        // again after preparation. Neither expiry nor wake can arm a set.
        let s = try offline()
        let r = s.radio
        r.reading(8, armed: false)
        s.rotate(16, modeField: false, version: s.epoch)
        s.prepare("Standard", target: 16, version: s.epoch)
        r.reading(2, armed: false)
        let stamp = s.epoch
        s.rotate(20, modeField: false, version: stamp)
        check(s.selectedKG == 20 && s.trialLoad == 2, "turning after preparation blocked the trial")
        s.start(2, trial: true, version: stamp, target: 16)
        s.configure(20, version: stamp)
        check(r.starts.isEmpty && r.loads == [2], "stale hold or bypassed check")
        s.start(2, trial: true, version: stamp, target: 20)
        r.moving(trial: true)
        check(s.stopCheck == .checking && s.displayedReps == nil, "trial shown as a working set")
        s.phase(.inactive)
        r.trialVerified = true
        r.release()
        s.phase(.active)
        s.abandonEdits()
        check(s.selectedKG == 20 && s.stopCheck == .passed, "wake or menu discarded target")
        check(r.loads == [2] && r.starts.count == 1, "wake or Stop caused an automatic command")
        s.configure(20, version: s.epoch)
        r.reading(20)
        check(s.selectedKG == 20 && r.loads == [2,20] && r.starts.count == 1, "load auto-started")
        s.start(20, trial: false, version: s.epoch)
        r.moving()
        check(r.starts.count == 2 && !r.starts[1].trial && s.displayedReps == 0, "first rep placeholder")
        r.provisionalReps = true
        check(s.displayedReps == nil, "missing provisional count shown as zero")
        r.reps = 4
        check(s.displayedReps == 4, "live estimate hidden")
        r.release()
        r.settling = true
        check(s.displayedReps == nil, "estimate shown as final")
        r.provisionalReps = false
        r.reps = nil
        check(s.displayedReps == nil, "invented count during settlement")
        r.reps = 5
        check(s.displayedReps == 5, "late final count hidden")
        r.settling = false
        var result = P1RadioSet(id: UUID(), kg: 20, reps: 5, mode: "Standard", endedAt: Date())
        check(Session.reviewStep(result) == 2 && Session.reviewStep(nil) == 0, "unexpected review page")
        result.provisionalReps = true
        check(Session.reviewStep(result) == 1, "estimate bypassed confirmation")
        r.release(result)
        check(s.diary.pending.isEmpty && s.diary.index == 0, "estimate saved without confirmation")
        s.record(id: result.id, at: result.endedAt, reps: 6, kg: 20, rir: nil, mode: "Standard")
        check(s.diary.last?.reps == 6, "repetition correction lost")
    }
    do {
        let s = try offline()
        let r = s.radio
        r.reading(2, armed: false)
        s.rotate(33, modeField: false, version: s.epoch)
        s.start(2, trial: true, version: s.epoch, target: 33)
        r.moving(trial: true)
        r.release()
        check(s.stopCheck == .retry && s.selectedKG == 33 && s.trialLoad == 2, "direct trial lost its draft")
        s.phase(.background)
        s.phase(.active)
        r.reading(2, armed: false)
        check(s.selectedKG == 2 && s.stopCheck == .none && r.loads.isEmpty, "draft leaked across background")
    }
    do {
        // Retain the plan and its next prescribed set while logging actual effort.
        let s = try offline([set("Squat", 28), set("Squat", 28)])
        let r = s.radio
        let plan = s.diary.plan
        s.rotate(42, modeField: false, version: s.epoch)
        check(s.selectedKG == 42 && s.diary.next?.kg == 28, "offline planned override")
        s.connect(version: s.epoch)
        r.reading(28)
        s.start(28, trial: false, version: s.epoch)
        check(s.selectedKG == 42 && r.loads.isEmpty && r.starts.isEmpty, "connected plan overwrote proposal")
        s.configure(42, version: s.epoch)
        r.reading(42)
        check(s.selectedKG == 42 && r.loads == [42] && r.starts.isEmpty, "confirmed override replaced by plan")
        s.start(42, trial: false, version: s.epoch)
        check(r.starts.count == 1 && r.starts[0].kg == 42, "planned override activation")
        r.moving()
        let result = P1RadioSet(id: UUID(), kg: 42, reps: 7, mode: "Standard", endedAt: Date())
        r.release(result)
        s.record(id: result.id, at: result.endedAt, reps: 7, kg: 42, rir: nil, mode: "Standard")
        check(s.diary.plan == plan && s.diary.last?.kg == 42 && s.selectedKG == 28, "override leaked to next set")
    }
    do {
        let s = try offline([set("Squat", 8)])
        let r = s.radio
        r.reading(8)
        s.toggleMode()
        s.rotate(2, modeField: true, version: s.epoch)
        s.toggleMode()
        s.prepare("Chain", target: 8, version: s.epoch)
        check(r.loads.isEmpty && s.diary.next?.kg == 8, "invalid prescription auto-raised")
        s.rotate(18, modeField: false, version: s.epoch)
        s.prepare("Chain", target: 18, version: s.epoch)
        check(r.loads == [10] && r.settings == ["Chain"] && r.starts.isEmpty, "mode override preparation")
        r.mode = "Chain"
        r.reading(10, armed: false)
        s.toggleMode()
        s.rotate(3, modeField: true, version: s.epoch)
        s.toggleMode()
        s.rotate(10, modeField: false, version: s.epoch)
        s.start(10, mode: "Speed", trial: true, version: s.epoch)
        check(r.starts.isEmpty, "same kg in a different mode armed")
        s.prepare("Speed", target: 10, version: s.epoch)
        check(r.loads == [10, 10] && r.settings == ["Chain", "Speed"], "same kg mode transition")
        r.mode = "Speed"
        r.reading(10, armed: false)
        s.toggleMode()
        s.rotate(0, modeField: true, version: s.epoch)
        s.toggleMode()
        s.prepare("Standard", target: 8, version: s.epoch)
        check(r.loads == [10, 10, 2] && r.starts.isEmpty, "return to Standard")
    }
    do {
        let s = try offline()
        let r = s.radio
        r.reading(10)
        s.toggleMode()
        s.rotate(1, modeField: true, version: s.epoch)
        s.prepare("Eccentric", target: 10, version: s.epoch)
        check(r.loads.isEmpty, "settings applied while picking mode")
        s.phase(.inactive)
        s.prepare("Eccentric", target: 10, version: s.epoch)
        s.phase(.active)
        check(!s.editingMode && !s.changedMode && r.loads.isEmpty, "wrist-down cancellation")
        s.toggleMode()
        s.rotate(1, modeField: true, version: s.epoch)
        s.toggleMode()
        let stamp = s.epoch
        r.reading(8)
        s.prepare("Eccentric", target: 10, version: stamp)
        check(!s.changedMode && !s.editingMode && r.loads.isEmpty, "machine changed externally")
        s.rotate(75, modeField: false, version: s.epoch)
        r.disconnect()
        check(!s.changedMode && s.choice == nil && r.mode == nil, "draft leaked across disconnect")
        s.rotate(72, modeField: false, version: s.epoch)
        s.connect(version: s.epoch)
        r.disconnect()
        r.reading(9)
        check(s.selectedKG == 9 && r.loads.isEmpty && r.starts.isEmpty, "failed link retained draft")
    }
    print("OK (\(assertions) Watch Session checks, local journal, no phone or BLE)")
}
try await exerciseSolo()
SWIFT
}
case "${1:-}" in
    --emit-swift) generate ;;
    '') generate | swift -swift-version 5 - ;;
    *) echo 'usage: test-p1-solo.sh [--emit-swift]' >&2; exit 2 ;;
esac
