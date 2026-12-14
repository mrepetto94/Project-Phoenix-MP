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
    var canStop = false, running = false
    var canStart = false, canConfigure = false
    var idle: Bool { connected && !busy && !running && !canStop }
    var mode: String?
    var kg: Int?
    var completed: P1RadioSet?
    private(set) var starts: [(kg: Int, mode: String)] = []
    private(set) var stops = 0
    func stop() {
        stops += 1
        release()
    }
    private(set) var loads: [Int] = []
    private(set) var suspensions = 0, disconnects = 0, consumed = 0
    private(set) var queued = false

    private(set) var connects = 0
    func connect() {
        connects += 1
        connecting = true
        onChange?()
    }
    func reading(_ kg: Int) {
        if mode == nil { mode = "Standard" }
        self.kg = kg
        busy = false
        connected = true
        connecting = false
        canConfigure = true
        canStart = true
        onChange?()
    }
    // Count every call, even one that the real BLE engine would reject.
    func start(kg: Int, mode: String) -> Bool {
        starts.append((kg, mode))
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
    func moving() {
        queued = false
        running = true
        busy = false
        onChange?()
    }
    func release(_ result: P1RadioSet? = nil) {
        queued = false
        busy = false
        running = false
        canStop = false
        completed = result
        canConfigure = connected && result == nil
        canStart = canConfigure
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

// Two Date() reads can land on the same clock tick. Use the exact
// confirmation boundary in this fixture, without changing Session.
private extension Session {
    var confirmedAtForTest: Date { actionChanged }
}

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

    // Hardware and Shortcut inputs use the actual in-memory Session. No
    // connection, configuration, health data or motors are touched here.
    do {
        check(Session.onWrist == nil, "cold shortcut created an owner")
        let s = try offline()
        let r = s.radio
        check(Session.onWrist === s && s.performAction(pressedAt: Date()) == .unavailable,
              "cold start from shortcut")
        check(r.connects == 0 && r.loads.isEmpty, "shortcut initiated configuration")
        r.reading(20)
        let press = s.confirmedAtForTest
        let old = press.addingTimeInterval(-0.001)
        check(s.performAction(pressedAt: old, now: press) == .unavailable, "event predates confirmation")
        check(s.performAction(pressedAt: press, now: press.addingTimeInterval(3)) == .unavailable,
              "delayed button activated load")
        check(s.performAction(pressedAt: press, now: press.addingTimeInterval(-1)) == .unavailable,
              "future timestamp")
        check(s.performAction(pressedAt: press, now: press) == .requested && r.starts.count == 1 &&
              r.starts[0].kg == 20 && r.starts[0].mode == "Standard", "hardware start")
        check(s.performAction(pressedAt: nil) == .stopped && r.stops == 1, "pre-ACK Stop")
        check(s.performAction(pressedAt: press) == .unavailable && r.starts.count == 1, "replay")
        check(s.performAction(pressedAt: nil) == .needsTap, "unidentified surface started a set")
        s.prepareAction(version: s.epoch)
        let until = s.actionReadyUntil!
        check(s.performAction(pressedAt: nil, now: until) == .needsTap, "expired one-shot")
        s.expireAction(until)
        s.prepareAction(version: s.epoch)
        check(s.performAction(pressedAt: nil) == .requested && r.starts.count == 2, "shortcut fallback")
        check(s.actionReadyUntil == nil, "fallback survived Start")
        r.moving()
        s.phase(.inactive)
        check(s.performAction(pressedAt: nil) == .stopped && r.stops == 2, "Stop while inactive")
        check(s.performAction(pressedAt: Date()) == .unavailable, "inactive activation")
        s.phase(.active)
        check(s.performAction(pressedAt: nil) == .needsTap, "empty repeat activated load")
        s.prepareAction(version: s.epoch)
        s.rotate(21, modeField: false, version: s.epoch)
        check(s.actionReadyUntil == nil && s.performAction(pressedAt: Date()) == .unavailable,
              "draft must be explicitly configured")
        s.rotate(20, modeField: false, version: s.epoch)
        s.prepareAction(version: s.epoch)
        s.options = true
        check(s.actionReadyUntil == nil && s.performAction(pressedAt: Date()) == .unavailable, "sheet")
        s.options = false
        let oldScreen = s.epoch
        s.abandonEdits()
        check(!s.start(20, version: oldScreen), "tap survived menu presentation")
        s.prepareAction(version: s.epoch)
        r.reading(16)
        check(s.actionReadyUntil == nil && s.performAction(pressedAt: nil) == .needsTap, "panel change")
        r.moving()
        check(s.performAction(pressedAt: Date()) == .unavailable && r.stops == 2, "machine owned set")
        r.release()
        s.phase(.background)
        check(s.performAction(pressedAt: Date()) == .unavailable && r.starts.count == 2, "background")
    }
    do {
        let s = try offline([set("Squat", 20)])
        let r = s.radio
        r.reading(8)
        check(s.performAction(pressedAt: Date()) == .unavailable, "wrong observed load")
        s.configure(20, version: s.epoch)
        check(s.performAction(pressedAt: Date()) == .unavailable, "during load change")
        r.reading(20)
        r.uncertain = true
        check(s.performAction(pressedAt: Date()) == .unavailable, "unresolved Stop")
        r.uncertain = false
        r.settling = true
        check(s.performAction(pressedAt: Date()) == .unavailable, "awaiting final reps")
        r.settling = false
        s.toggleMode()
        check(s.performAction(pressedAt: Date()) == .unavailable, "mode wheel")
        s.toggleMode()
        s.prepareAction(version: s.epoch)
        let next = try offline()
        check(Session.onWrist === next && s.performAction(pressedAt: nil) == .unavailable,
              "lost window ownership")
        check(!s.start(20, version: s.epoch), "inactive window accepted tap")
        check(r.starts.isEmpty && r.stops == 0, "non-ready action wrote motor")
    }

    // Use the same callbacks as the on-screen play and stop buttons. Each
    // gesture belongs to exactly one confirmed screen and can be consumed once.
    do {
        let s = try offline()
        let r = s.radio
        r.reading(20)
        let initial = s.epoch
        s.options = true
        check(!s.start(20, version: initial), "tap through menu")
        s.options = false
        s.toggleMode()
        check(!s.start(20, version: s.epoch), "tap while picking a mode")
        s.toggleMode()
        let ready = s.epoch
        check(s.start(20, version: ready), "first tap did not request start")
        check(r.canStop && r.starts.count == 1 && r.queued, "Stop not immediately available")
        check(!s.start(20, version: ready) && r.starts.count == 1, "duplicate tap")
        r.stop()
        check(!r.queued && !s.start(20, version: ready), "start resurrected after cancellation")
        r.reading(20)
        let stamp = s.epoch
        check(s.performAction(pressedAt: Date()) == .requested, "Action button unavailable")
        check(!s.start(20, version: stamp) && r.starts.count == 2, "tap raced Action button")
        check(s.performAction(pressedAt: nil) == .stopped && r.stops == 2, "hardware Stop")
    }

    do {
        let s = try offline()
        let radio = s.radio
        check(s.diary.plan == nil && s.coach.mayReplacePlan?() == true, "no free workout")
        radio.reading(2)
        check(s.coach.mayReplacePlan?() == false, "coach can replace live session")
        s.start(2, version: s.epoch)
        check(radio.starts.count == 1 && radio.starts[0].kg == 2, "offline working set")
        radio.moving()
        check(s.displayedReps == 0, "two kg set missing live reps")
        radio.release()
        radio.reading(6)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "automatic start or load")
        let epoch = s.epoch
        s.choice = 7
        s.start(6, version: epoch)
        check(radio.starts.count == 1, "unapplied Crown value")
        s.phase(.inactive)
        check(!s.active && s.selectedKG == 7 && radio.suspensions == 1, "wrist down")
        s.start(6, version: s.epoch)
        s.phase(.active)
        s.start(6, version: epoch)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "gesture survived screen change")
        let beforeChange = s.epoch
        radio.reading(8)
        radio.reading(6)
        s.start(6, version: beforeChange)
        s.start(7, version: s.epoch)
        check(radio.starts.count == 1, "stale or mismatched weight")
        s.start(6, version: s.epoch)
        check(radio.queued && radio.starts.count == 2, "fresh tap rejected")
        s.phase(.inactive)
        s.phase(.active)
        check(!radio.queued && radio.starts.count == 2, "queued action replayed on wake")
        s.start(6, version: s.epoch)
        radio.moving()
        let beforeExit = s.epoch
        s.phase(.background)
        check(radio.disconnects == 1 && !s.active && !radio.connected, "background did not request release")
        s.phase(.active)
        radio.reading(6)
        s.start(6, version: beforeExit)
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
        radio.reading(2)
        let stamp = s.epoch
        radio.reading(6)
        s.configure(8, version: stamp)
        s.rotate(6, modeField: false, version: stamp)
        s.configure(6, version: s.epoch)
        s.start(6, version: s.epoch)
        check(s.selectedKG == 8 && radio.loads.isEmpty && radio.starts.isEmpty, "implicit override or stale version")
        radio.uncertain = true
        s.configure(8, version: s.epoch)
        radio.uncertain = false
        radio.canConfigure = false
        s.configure(8, version: s.epoch)
        check(radio.loads.isEmpty, "load attempted while uncertain or blocked")
        radio.canConfigure = true
        s.configure(8, version: s.epoch)
        check(radio.loads == [8] && radio.starts.isEmpty, "explicit prescribed load")
        s.start(8, version: s.epoch)
        check(radio.starts.isEmpty, "start before weight readback")
        radio.reading(8)
        s.start(8, version: s.epoch)
        check(radio.starts.count == 1 && radio.starts[0].kg == 8, "prescribed load failed")
    }

    do {
        let target = 1
        let s = try offline([set("Squat", target)])
        s.radio.reading(2)
        s.configure(2, version: s.epoch)
        s.start(2, version: s.epoch)
        s.radio.reading(8)
        s.configure(target, version: s.epoch)
        s.start(8, version: s.epoch)
        check(s.radio.starts.isEmpty && s.radio.loads.isEmpty, "unsupported target \(target) started")
    }
    for target in [2, 8, 10, 11, 28, 75] {
        let s = try offline([set("Squat", target)])
        s.radio.reading(target)
        s.start(target, version: s.epoch)
        check(s.radio.starts.count == 1 && s.radio.starts[0].kg == target, "supported target \(target)")
    }

    do {
        let s = try offline([set("Squat", 8, rest: 180), set("Press", 6),
                             set("Push up", nil, bodyweight: true)])
        let radio = s.radio, book = s.diary
        let end = Date()
        let first = P1RadioSet(id: UUID(), kg: 8, reps: 7, mode: "Standard", endedAt: end)
        radio.reading(8)
        s.start(8, version: s.epoch)
        radio.moving()
        s.record(id: first.id, at: end, reps: 7, kg: 8, rir: "2", mode: "Standard")
        check(book.index == 0 && book.pending.isEmpty, "logged an active set")
        radio.release(first)
        s.start(8, version: s.epoch)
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
        s.start(6, version: s.epoch)
        s.configure(6, version: s.epoch)
        check(radio.starts.count == 1 && radio.loads.isEmpty, "control during rest")
        let resumed = Session()
        resumed.phase(.active)
        check(resumed.diary.index == 1 && resumed.diary.restEnd == book.restEnd, "offline rest not restored")
        check(resumed.coach.mayReplacePlan?() == false, "mid-plan replacement")
        resumed.phase(.background)
        s.phase(.active) // The original window owns the next on-screen tap.
        s.update(book.skipRest())
        s.start(6, version: s.epoch)
        check(radio.starts.count == 2 && radio.starts[1].kg == 6, "second exercise")
        radio.moving()
        let second = P1RadioSet(id: UUID(), kg: 6, reps: 9, mode: "Standard", endedAt: Date())
        radio.release(second)
        s.record(id: second.id, at: second.endedAt, reps: 9, kg: 6, rir: nil, mode: "Standard")
        check(book.next?.bodyweight == true && !radio.connected && radio.disconnects == 1, "bodyweight handoff")
        radio.reading(6)
        s.start(6, version: s.epoch)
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
        s.start(6, version: s.epoch)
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
        s.configure(75, mode: key, version: s.epoch)
        s.start(75, mode: key, version: s.epoch)
        check(s.selectedKG == 75 && r.connects == 0 && r.loads.isEmpty && r.starts.isEmpty, "offline command")
        let linkStamp = s.epoch
        s.connect(version: linkStamp)
        s.connect(version: linkStamp)
        check(r.connects == 1 && !s.canEdit && s.coach.mayReplacePlan?() == false, "duplicate link")
        r.reading(8)
        check(s.selectedMode == key && s.selectedKG == 75 && r.starts.isEmpty && r.loads.isEmpty, "lost offline draft or auto-send")
        let configureStamp = s.epoch
        s.configure(75, mode: key, version: linkStamp)
        s.configure(74, mode: key, version: configureStamp)
        s.start(8, version: configureStamp)
        r.settling = true
        s.configure(75, mode: key, version: configureStamp)
        r.settling = false
        check(r.loads.isEmpty && r.starts.isEmpty, "stale or unverified setting")
        s.configure(75, mode: key, version: configureStamp)
        s.configure(75, mode: key, version: configureStamp)
        check(r.settings == [key] && r.loads == [75] && r.starts.isEmpty, "only the selected setting may be sent")
        s.start(75, mode: key, version: s.epoch)
        check(r.starts.isEmpty, "start before setting readback")
        r.mode = key
        r.reading(75)
        check(s.selectedKG == 75 && s.selectedMode == key && r.starts.isEmpty, "readback lost target or started set")
        s.start(75, mode: key, version: configureStamp)
        s.start(75, mode: modes[(index + 1) % modes.count].0, version: s.epoch)
        s.start(74, mode: key, version: s.epoch)
        check(r.starts.isEmpty, "stale or cross-mode start")
        let stamp = s.epoch
        s.start(75, mode: key, version: stamp)
        s.start(75, mode: key, version: stamp)
        check(r.starts.count == 1 && r.starts[0].kg == 75 && r.starts[0].mode == key, "explicit start at maximum")
        r.moving()
        s.toggleMode()
        s.rotate(50, modeField: false, version: s.epoch)
        check(!s.canEdit && !s.editingMode && s.selectedKG == 75, "editing a running set")
    }
    for (key, minimum) in modes {
        let s = try offline([set("Squat", 28)])
        let r = s.radio
        r.mode = key
        r.reading(minimum)
        let stamp = s.epoch
        check(s.selectedKG == 28 && r.starts.isEmpty && r.loads.isEmpty, "prescription changed on connection")
        s.phase(.inactive)
        s.phase(.active)
        s.configure(28, mode: key, version: stamp)
        s.start(minimum, mode: key, version: s.epoch)
        check(r.loads.isEmpty && r.starts.isEmpty, "stale action or wrong weight accepted")
        s.configure(28, mode: key, version: s.epoch)
        check(r.loads == [28] && r.settings == [key] && r.starts.isEmpty, "plan must apply directly")
        r.reading(28)
        r.canStart = false
        s.start(28, mode: key, version: s.epoch)
        r.canStart = true
        r.uncertain = true
        s.start(28, mode: key, version: s.epoch)
        r.uncertain = false
        r.settling = true
        s.start(28, mode: key, version: s.epoch)
        r.settling = false
        check(r.starts.isEmpty, "busy, uncertain or unconfirmed start")
        let oldTap = s.epoch
        r.disconnect()
        r.mode = key
        r.reading(28)
        s.start(28, mode: key, version: oldTap)
        check(r.loads == [28] && r.starts.isEmpty, "old tap survived reconnection")
        s.start(28, mode: key, version: s.epoch)
        check(r.starts.count == 1 && r.starts[0].kg == 28 && r.starts[0].mode == key, "fresh set on reconnect")
    }
    do {
        let s = try offline()
        let r = s.radio
        r.reading(8)
        s.rotate(16, modeField: false, version: s.epoch)
        s.configure(16, version: s.epoch)
        r.reading(16)
        let stamp = s.epoch
        s.rotate(20, modeField: false, version: stamp)
        s.start(16, version: stamp)
        s.configure(16, version: stamp)
        check(s.selectedKG == 20 && r.loads == [16] && r.starts.isEmpty, "old selection survived rotation")
        s.phase(.inactive)
        s.phase(.active)
        s.abandonEdits()
        check(s.selectedKG == 20 && r.loads == [16] && r.starts.isEmpty, "wake or menu discarded or applied target")
        s.configure(20, version: s.epoch)
        r.reading(20)
        check(s.selectedKG == 20 && r.loads == [16,20] && r.starts.isEmpty, "load auto-started")
        s.start(20, version: s.epoch)
        r.moving()
        check(r.starts.count == 1 && s.displayedReps == 0, "first rep placeholder")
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
        r.reading(2)
        s.rotate(33, modeField: false, version: s.epoch)
        let stamp = s.epoch
        s.phase(.background)
        s.phase(.active)
        r.reading(2)
        s.configure(33, version: stamp)
        check(s.selectedKG == 2 && r.loads.isEmpty && r.starts.isEmpty, "draft leaked across background")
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
        s.start(28, version: s.epoch)
        check(s.selectedKG == 42 && r.loads.isEmpty && r.starts.isEmpty, "connected plan overwrote proposal")
        s.configure(42, version: s.epoch)
        r.reading(42)
        check(s.selectedKG == 42 && r.loads == [42] && r.starts.isEmpty, "confirmed override replaced by plan")
        s.start(42, version: s.epoch)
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
        s.configure(8, mode: "Chain", version: s.epoch)
        check(r.loads.isEmpty && s.diary.next?.kg == 8, "invalid prescription auto-raised")
        s.rotate(18, modeField: false, version: s.epoch)
        s.configure(18, mode: "Chain", version: s.epoch)
        check(r.loads == [18] && r.settings == ["Chain"] && r.starts.isEmpty, "mode override preparation")
        r.mode = "Chain"
        r.reading(18)
        s.toggleMode()
        s.rotate(3, modeField: true, version: s.epoch)
        s.toggleMode()
        s.rotate(18, modeField: false, version: s.epoch)
        s.start(18, mode: "Speed", version: s.epoch)
        check(r.starts.isEmpty, "same kg in a different mode armed")
        s.configure(18, mode: "Speed", version: s.epoch)
        check(r.loads == [18, 18] && r.settings == ["Chain", "Speed"], "same kg mode transition")
        r.mode = "Speed"
        r.reading(18)
        s.toggleMode()
        s.rotate(0, modeField: true, version: s.epoch)
        s.toggleMode()
        s.configure(8, mode: "Standard", version: s.epoch)
        check(r.loads == [18, 18, 8] && r.starts.isEmpty, "return to Standard")
    }
    do {
        let s = try offline()
        let r = s.radio
        r.reading(10)
        s.toggleMode()
        s.rotate(1, modeField: true, version: s.epoch)
        s.configure(10, mode: "Eccentric", version: s.epoch)
        check(r.loads.isEmpty, "settings applied while picking mode")
        s.phase(.inactive)
        s.configure(10, mode: "Eccentric", version: s.epoch)
        s.phase(.active)
        check(!s.editingMode && s.selectedMode == "Standard" && r.loads.isEmpty, "wrist-down cancellation")
        s.toggleMode()
        s.rotate(1, modeField: true, version: s.epoch)
        s.toggleMode()
        let stamp = s.epoch
        r.reading(8)
        s.configure(10, mode: "Eccentric", version: stamp)
        check(s.selectedMode == "Standard" && !s.editingMode && r.loads.isEmpty, "machine changed externally")
        s.rotate(75, modeField: false, version: s.epoch)
        r.disconnect()
        check(s.selectedMode == "Standard" && s.choice == nil && r.mode == nil, "draft leaked across disconnect")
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
