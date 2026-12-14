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
    var canStop = false, running = false, trialRunning = false
    var canStart = false, trialVerified = false, canConfigure = false
    var canTrial: Bool { connected && !trialVerified && kg == 2 && !busy }
    var idle: Bool { connected && !busy && !running && !canStop }
    var mode: String? = "Standard"
    var kg: Int?
    var completed: P1RadioSet?
    private(set) var starts: [(kg: Int, trial: Bool)] = []
    private(set) var loads: [Int] = []
    private(set) var suspensions = 0, disconnects = 0, consumed = 0
    private(set) var queued = false

    func reading(_ kg: Int, armed: Bool = true) {
        self.kg = kg
        connected = true
        connecting = false
        trialVerified = armed
        canConfigure = true
        canStart = armed
        onChange?()
    }
    // Count every call, even one that the real BLE engine would reject.
    func start(kg: Int, trial: Bool) -> Bool {
        starts.append((kg, trial))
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
            (mode == "Standard" ? (2...10).contains(kg) : P1Wire.presetKG(forMode: mode) == kg)
    }
    func configure(kg: Int, mode: String = "Standard") -> Bool {
        loads.append(kg)
        settings.append(mode)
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
        canStart = connected && result == nil && trialVerified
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
        check(!s.active && !s.pressing && s.choice == nil && radio.suspensions == 1, "wrist down")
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
        s.configure(2, version: s.epoch)
        check(radio.loads == [2] && radio.starts.isEmpty, "explicit trial reduction")
        radio.reading(2, armed: false)
        s.start(2, trial: true, version: s.epoch)
        check(radio.starts.count == 1 && radio.starts[0].trial, "two kg exception")
        radio.release()
        radio.reading(2)
        let stamp = s.epoch
        radio.reading(6)
        s.configure(8, version: stamp)
        s.choice = 6
        s.configure(6, version: s.epoch)
        s.start(6, trial: false, version: s.epoch)
        check(radio.loads == [2] && radio.starts.count == 1, "override prescription or stale version")
        s.choice = nil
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

    for target in [1, 11, 28, 75] {
        let s = try offline([set("Squat", target)])
        s.radio.reading(2, armed: false)
        s.configure(2, version: s.epoch)
        s.start(2, trial: true, version: s.epoch)
        s.radio.reading(8)
        s.configure(target, version: s.epoch)
        s.start(8, trial: false, version: s.epoch)
        check(s.radio.starts.isEmpty && s.radio.loads.isEmpty, "unsupported target \(target) started")
    }
    for target in [2, 8, 10] {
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
    for (index,key) in P1Wire.modes.enumerated() where key != "Standard" {
        let s = try offline()
        let radio = s.radio
        let kg = P1Wire.presetKG(forMode: key)!
        radio.reading(10)
        let oldStamp = s.epoch
        s.toggleMode()
        check(s.editingMode && s.selectedMode == "Standard", "mode focus")
        s.rotate(Double(index), modeField: true, version: oldStamp)
        check(!s.changedMode, "old crown field")
        s.rotate(Double(index), modeField: true, version: s.epoch)
        check(s.selectedKG == kg && s.changedMode && radio.loads.isEmpty, "Crown is preview only")
        s.start(10, trial: false, version: s.epoch)
        s.configure(kg, version: s.epoch)
        s.changeMode(key, kg: kg+1, version: s.epoch)
        s.changeMode(key, kg: kg, version: oldStamp)
        s.changeMode("Standard", kg: 2, version: s.epoch)
        check(radio.starts.isEmpty && radio.loads.isEmpty, "conflicting or stale gesture")
        s.phase(.inactive)
        s.changeMode(key, kg: kg, version: s.epoch)
        s.phase(.active)
        check(!s.editingMode && !s.changedMode && radio.loads.isEmpty, "wrist-down cancellation")
        s.toggleMode()
        s.rotate(Double(index), modeField: true, version: s.epoch)
        radio.reading(8)
        s.changeMode(key, kg: kg, version: s.epoch)
        check(radio.loads.isEmpty && !s.editingMode, "machine load changed externally")
        s.toggleMode()
        s.rotate(Double(index), modeField: true, version: s.epoch)
        let version = s.epoch
        radio.settling = true
        s.changeMode(key, kg: kg, version: version)
        radio.settling = false
        check(radio.loads.isEmpty, "unsettled")
        s.changeMode(key, kg: kg, version: version)
        s.changeMode(key, kg: kg, version: version)
        check(radio.settings == [key] && radio.loads == [kg], "exactly one explicit mode change")
        radio.mode = key
        radio.reading(kg, armed: false)
        s.start(kg, trial:false, version:s.epoch)
        check(radio.starts.isEmpty, "manual start only")
        s.toggleMode()
        s.rotate(0, modeField: true, version: s.epoch)
        s.changeMode("Standard", kg: 2, version: s.epoch)
        check(radio.loads == [kg,2] && radio.starts.isEmpty, "return to Standard")
    }
    for (target, key) in [(15, "Chain"), (20, "Speed")] {
        let s = try offline([set("Squat", target)])
        let r = s.radio
        r.reading(2, armed: false)
        s.configure(2, version:s.epoch)
        s.start(2, trial:true, version:s.epoch)
        r.reading(8)
        s.start(8, trial:false, version:s.epoch)
        s.toggleMode()
        s.rotate(1, modeField:true, version:s.epoch)
        s.changeMode("Eccentric",kg:10,version:s.epoch)
        check(r.loads.isEmpty && r.starts.isEmpty, "no substitution for planned preset")
        s.rotate(Double(P1Wire.modes.firstIndex(of:key)!), modeField:true, version:s.epoch)
        s.changeMode(key, kg:target, version:s.epoch)
        check(r.loads == [target] && r.settings == [key], "matching planned preset unavailable")
        r.mode = key
        r.reading(target,armed:false)
        s.start(target, trial:false, version:s.epoch)
        s.toggleMode()
        s.rotate(0, modeField:true, version:s.epoch)
        s.changeMode("Standard",kg:2,version:s.epoch)
        check(r.loads == [target] && r.starts.isEmpty, "a planned preset cannot arm Standard")
    }
    do {
        let s = try offline([set("Squat", 8)])
        s.radio.reading(8)
        s.toggleMode()
        s.rotate(1, modeField: true, version:s.epoch)
        s.changeMode("Eccentric",kg:10,version:s.epoch)
        check(s.radio.loads.isEmpty,"do not override today's 8 kg prescription")
    }
    do {
        let s = try offline()
        s.radio.reading(8)
        s.rotate(75,modeField:false,version:s.epoch)
        check(s.selectedKG == 75,"full range in preview")
        s.configure(75, version:s.epoch)
        s.start(75, trial:false, version:s.epoch)
        check(s.radio.starts.isEmpty && s.radio.loads.isEmpty, "manual panel above 10")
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
