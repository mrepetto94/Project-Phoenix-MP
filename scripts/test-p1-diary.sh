#!/usr/bin/env bash
# Check the Watch journal in a temporary directory without the phone, a radio or a network.
set -euo pipefail
src="$(cd "$(dirname "$0")" && pwd)/../iosApp/PhoenixApp/P1Watch/P1WatchDiary.swift"
generate() {
    cat "$src"
    cat <<'SWIFT'

@MainActor
func exerciseDiary() throws {
    var assertions = 0
    func check(_ success: Bool, _ line: Int = #line) {
        assertions += 1
        if !success { fatalError("Watch diary failed on line \(line)") }
    }
    let fm = FileManager.default
    let dir = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try fm.createDirectory(at: dir, withIntermediateDirectories: true)
    defer { try? fm.removeItem(at: dir) }
    let file = dir.appendingPathComponent("test.json")
    var now = ISO8601DateFormatter().date(from: "2026-12-13T23:05:00Z")!
    func openJournal() -> P1WatchDiary { P1WatchDiary(fileURL: file, now: { now }) }
    let first = #"{"exercise":"Belt squat","kg":28,"reps":8,"rest":180,"rir":"2–3","setup":null}"#
    let second = #"{"exercise":"Press","bodyweight":true,"reps":10,"warmup":true,"rest":0}"#
    func workout(_ id: String = "a", item: String? = nil, date: String = "2026-12-14") -> Data {
        Data(#"{"date":"\#(date)","name":"Legs","id":"\#(id)","sets":[\#(item ?? first),\#(second)]}"#.utf8)
    }
    func receipt(_ id: String, _ count: Int, _ complete: Bool) -> Data {
        Data(#"{"id":"\#(id)","sets":\#(count),"complete":\#(complete)}"#.utf8)
    }
    func dict(_ data: Data) throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: data) as! [String: Any]
    }
    var store = openJournal()
    check(store.today == "2026-12-14")
    check(store.pending.isEmpty && store.plan == nil && store.index == 0)
    check(!store.apply(workout(date: "2026-12-13")))
    check(!store.apply(workout("bad id")))
    check(store.apply(workout()))
    check(store.apply(workout()) && store.count == 2 && store.index == 0)
    check(store.next?.setup == "" && store.next?.kg == 28 && store.next?.rir == "2–3")
    for invalid in [
        first.replacingOccurrences(of: "2–3", with: "3–2"),
        first.replacingOccurrences(of: "28", with: "76"),
        first.replacingOccurrences(of: "180", with: "901"),
        first.replacingOccurrences(of: "null", with: "true"),
        #"{"exercise":"Test","bodyweight":true,"kg":4}"#
    ] {
        check(!store.apply(workout("new", item: invalid)))
        check(store.planID == "a")
    }
    check(!store.finish() && !store.save(reps: 8, kg: nil, rir: "2"))
    check(!store.save(reps: 8, kg: 28, rir: "12"))
    check(!store.save(reps: 0, kg: 8, rir: nil))
    check(store.pending.isEmpty)
    check(store.save(reps: 7, kg: 6, rir: "2", endedAt: now))
    check(store.index == 1 && store.next?.bodyweight == true)
    check(store.restEnd == now.addingTimeInterval(180))
    let partial = try dict(store.pending[0])
    let sessionID = partial["id"] as! String
    let prior = (partial["sets"] as! [NSDictionary])[0]
    check(prior["kg"] as? Int == 6 && prior["reps"] as? Int == 7)
    check(partial["complete"] as? Bool == false && partial["planId"] as? String == "a")
    store = openJournal()
    check(store.index == 1 && store.last?.reps == 7 && store.restEnd == now.addingTimeInterval(180))
    check(!store.startFree())
    _ = store.apply(workout("other"))
    check(store.planID == "a")
    check(store.skipRest() && openJournal().restEnd == nil)
    check(!store.save(reps: 10, kg: 6, rir: "1"))
    now = now.addingTimeInterval(75)
    check(store.save(reps: 10, kg: nil, rir: nil, endedAt: now))
    check(store.finished && store.index == 2 && store.next == nil && store.restEnd == nil)
    check(store.last?.warmup == true && store.last?.mode == "Bodyweight")
    check(!store.save(reps: 10, kg: 4, rir: "1"))
    check(store.pending.count == 1 && store.hasPending)
    let full = store.pending[0]
    let final = try dict(full)
    let records = final["sets"] as! [NSDictionary]
    check(records.first == prior && records[1]["kg"] is NSNull && records[1]["rir"] is NSNull)
    check(final["id"] as? String == sessionID && final["complete"] as? Bool == true)
    check(!store.acknowledge(receipt(sessionID, 1, false)))
    check(!store.acknowledge(receipt("wrong", 2, true)))
    check(!store.acknowledge(receipt(sessionID, 2, false)))
    check(store.acknowledge(receipt(sessionID, 2, true)))
    store = openJournal()
    check(!store.hasPending && store.finished)
    _ = store.apply(workout())
    check(store.finished)
    check(store.startFree() && store.next == nil && store.plan == nil)
    check(store.save(reps: 4, kg: 7, rir: "4+", mode: "Manual", endedAt: now))
    check(!store.finished && store.hasPending)
    let free = try dict(store.pending[0])
    check(free["planId"] is NSNull)
    check(store.finish() && store.finished)
    check(!store.acknowledge(receipt(free["id"] as! String, 1, false)))
    _ = store.apply(workout())
    check(store.finished && store.plan == nil)
    now = now.addingTimeInterval(86_400)
    check(store.refreshDay() && store.today == "2026-12-15")
    check(store.index == 0 && store.pending.count == 1 && !store.finished)
    check(!store.importCompleted(full))
    check(store.apply(workout(date: store.today)))
    check(store.save(reps: 5, kg: 5, rir: nil, endedAt: now))
    check(store.finish() && store.pending.count == 2)
    let overnight = openJournal()
    check(overnight.index == 1 && overnight.pending.count == 2)
    check(overnight.acknowledge(receipt(free["id"] as! String, 1, true)))
    check(openJournal().pending.count == 1)

    let other = dir.appendingPathComponent("second.json")
    now = now.addingTimeInterval(-86_400)
    let watch = P1WatchDiary(fileURL: other, now: { now })
    check(watch.apply(workout()) && watch.importCompleted(full))
    check(watch.finished && watch.index == 2 && watch.pending.isEmpty)
    _ = watch.apply(workout())
    check(watch.finished && watch.startFree())
    check(watch.save(reps: 3, kg: 3, rir: nil, endedAt: now))
    check(!watch.importCompleted(full))
    check(watch.index == 1 && !watch.finished)
    let damaged = dir.appendingPathComponent("corrupt")
    try Data("broken".utf8).write(to: damaged)
    let blocked = P1WatchDiary(fileURL: damaged, now: { now })
    check(!blocked.save(reps: 5, kg: 5, rir: nil, endedAt: now))
    check(try Data(contentsOf: damaged) == Data("broken".utf8))
    print("OK (\(assertions) Watch diary assertions, offline)")
}
try await exerciseDiary()
SWIFT
}
case "${1:-}" in
    --emit-swift) generate ;;
    '') generate | swift -swift-version 5 - ;;
    *) echo 'usage: test-p1-diary.sh [--emit-swift]' >&2; exit 2 ;;
esac
