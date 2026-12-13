#!/usr/bin/env bash
# Usage: bash scripts/test-p1-watch.sh [--emit-swift] [path/to/P1Link.swift]
# --emit-swift creates a portable, self-contained source stream for swift - on macOS.
# No radios, devices, network or simulator; all tests call the checkout's P1Link.
set -euo pipefail
emit=0
if [[ "${1:-}" == --emit-swift ]]; then emit=1; shift; fi
here=$(cd "$(dirname "$0")" && pwd)
src="${1:-$here/../iosApp/PhoenixApp/P1Watch/P1Link.swift}"
[[ -r "$src" && $# -le 1 ]] || { echo "Expected readable P1Link.swift at $src" >&2; exit 2; }
grep -q '^final class P1Link:' "$src"
generate() {
    cat <<'SWIFT'
import Foundation

// Plain value storage only. UI and WatchConnectivity are deliberately absent.
protocol ObservableObject: AnyObject {}
@propertyWrapper struct Published<Value> { var wrappedValue: Value }
enum WCSessionActivationState { case inactive, activated }
protocol WCSessionDelegate: AnyObject {
    func sessionReachabilityDidChange(_ session: WCSession)
}
final class WCSession {
    typealias Reply = ([String: Any]) -> Void
    struct Outbound {
        let fields: [String: String]
        let reply: Reply
        let fail: (Error) -> Void
    }
    static let `default` = WCSession()
    static func isSupported() -> Bool { true }
    weak var delegate: WCSessionDelegate?
    var activationState = WCSessionActivationState.inactive
    var isReachable = true
    var sent = [Outbound]()
    func activate() { activationState = .activated }
    func sendMessage(_ fields: [String: Any], replyHandler: @escaping Reply,
                     errorHandler: @escaping (Error) -> Void) {
        guard let msg = fields as? [String: String] else { fatalError("Non-string message") }
        sent.append(Outbound(fields: msg, reply: replyHandler, fail: errorHandler))
    }
    func reachable(_ value: Bool) {
        isReachable = value
        delegate?.sessionReachabilityDidChange(self)
    }
}
struct WKInterfaceDevice {
    enum Haptic { case notification, success }
    static func current() -> Self { Self() }
    static var notifications = 0
    static var successes = 0
    func play(_ kind: Haptic) {
        switch kind {
        case .notification: Self.notifications += 1
        case .success: Self.successes += 1
        }
    }
}
SWIFT
    # Keep P1Snapshot and P1Link verbatim. Replace only their framework imports.
    sed '/^import /d' "$src"
    cat <<'SWIFT'

@MainActor
enum Simulation {
    typealias Fields = [String: String]
    static let radio = WCSession.default
    static var count = 0
    static func check(_ passed: Bool, _ reason: String, line: UInt = #line) {
        guard passed else { fatalError("FAIL at line \(line) • \(reason)") }
        count += 1
    }
    static func snapshot(_ token: String, kg: String = "8", phase: String = "idle",
                         start: Bool = true, accepted: String = "1") -> Fields {
        ["token": token, "heartbeat": "pulse-" + token, "armed": "1", "preflight": "0", "phase": phase, "kg": kg,
         "min": "2", "max": "10", "canLoad": phase == "idle" ? "1" : "0",
         "canStart": start && phase == "idle" ? "1" : "0",
         "canStop": phase == "active" ? "1" : "0",
         "canSave": phase == "review" ? "1" : "0", "accepted": accepted]
    }
    static func settle() async {
        // The real callback hops to MainActor. Yield the actor instead of
        // blocking its thread or replacing the async logic in the source.
        try? await Task.sleep(for: .milliseconds(10))
    }
    static func last(_ action: String) -> WCSession.Outbound {
        guard let msg = radio.sent.last else { fatalError("Missing \(action)") }
        check(msg.fields["action"] == action, "Expected \(action), got \(msg.fields)")
        return msg
    }
    static func sync(_ link: P1Link, _ response: Fields) async {
        let n = radio.sent.count
        link.tick()
        check(radio.sent.count == n + 1, "Sync was not sent exactly once")
        last("sync").reply(response)
        await settle()
        check(link.state.token == response["token"], "No snapshot after sync")
    }

    static func verification(_ link: P1Link) async {
        var trial = snapshot("check-load", phase: "busy")
        trial["preflight"] = "1"
        trial["armed"] = "0"
        trial["canCheckLoad"] = "1"
        await sync(link, trial)
        let before = radio.sent.count
        link.perform("checkStart", token: "check-load")
        link.perform("checkLoad", token: "old")
        check(radio.sent.count == before && !link.canStop, "Stale or ungranted trial command")
        link.perform("checkLoad", token: "check-load")
        let prepare = last("checkLoad")
        check(prepare.fields.count == 4 && prepare.fields["kg"] == nil, "Unexpected checkLoad payload")
        trial["canCheckLoad"] = "0"
        trial["canCheckStart"] = "1"
        trial["token"] = "check-ready"
        trial["kg"] = "2"
        prepare.reply(trial)
        await settle()
        check(radio.sent.count == before + 1 && !link.canStop, "Check load automatically started a trial")
        link.perform("checkStart", token: "check-ready")
        let first = last("checkStart")
        check(first.fields.count == 4 && link.canStop, "Trial did not offer immediate Stop")
        link.perform("stop", token: "check-ready")
        let early = last("stop")
        check(early.fields["verifiedPress"] == nil, "Watch must not mark a verified press")
        early.reply(trial)
        await settle()
        first.reply(snapshot("late", phase: "active"))
        await settle()
        check(!link.canStop && link.state.token == "check-ready", "Delayed trial accepted after Stop")
        link.perform("checkStart", token: "check-ready")
        last("checkStart").reply(trial)
        await settle()
        check(link.canStop, "Stop lost before trial telemetry")
        let signals = WKInterfaceDevice.notifications
        trial["token"] = "running"
        trial["phase"] = "active"
        trial["canCheckStart"] = "0"
        trial["canStop"] = "1"
        trial["checkRunning"] = "1"
        await sync(link, trial)
        await sync(link, trial)
        check(WKInterfaceDevice.notifications == signals + 1, "Missing or repeated Stop cue")
        link.perform("stop", token: "running")
        let stop = last("stop")
        check(stop.fields.count == 4 && stop.fields["verifiedPress"] == nil, "Nonstandard Stop fields")
        stop.reply(snapshot("armed", kg: "2"))
        await settle()
        check(!link.canStop && !link.state.allows("checkStart"), "Trial privilege after arming")
        print("PASS • separate preparation, intentional trial, immediate Stop and active cue")
    }

    static func weightFeedback(_ link: P1Link) async {
        let initial = WKInterfaceDevice.successes
        let busy = snapshot("loading", kg: "2", phase: "busy")
        let measured = snapshot("measured")
        await sync(link, snapshot("before-weight", kg: "2"))
        link.tick()
        let reading = last("sync")
        link.perform("load", token: "before-weight", kg: 8)
        let changing = last("load")
        check(link.requestedKg == 8 && link.pollMilliseconds == 250, "Missing pending weight")
        reading.reply(measured)
        await settle()
        check(link.pending == "load" && link.state.kg == 2, "Late read superseded a quick press")
        changing.reply(busy)
        await settle()
        check(WKInterfaceDevice.successes == initial && link.requestedKg == 8, "Receipt is not telemetry")
        await sync(link, measured)
        check(link.requestedKg == nil && WKInterfaceDevice.successes == initial + 1, "Missing measured weight cue")
        await sync(link, measured)
        await sync(link, snapshot("manual", kg: "10"))
        check(WKInterfaceDevice.successes == initial + 1, "Repeated or unrelated weight cue")

        var revoked = measured
        revoked["canLoad"] = "0"
        var differentSet = measured
        differentSet["target"] = "other"
        var stalePulse = measured
        stalePulse["heartbeat"] = busy["heartbeat"]
        let denied = snapshot("loading", kg: "2", phase: "busy", accepted: "0")
        for (receipt, reading) in [(busy, revoked), (busy, differentSet), (busy, stalePulse),
                                   (busy, snapshot("wrong", kg: "7")), (denied, measured),
                                   (measured, measured), (busy, snapshot("before-weight"))] {
            await sync(link, snapshot("before-weight", kg: "2"))
            link.perform("load", token: "before-weight", kg: 8)
            last("load").reply(receipt)
            await settle()
            await sync(link, reading)
            check(link.requestedKg == nil && WKInterfaceDevice.successes == initial + 1, "False weight cue")
        }
        await sync(link, snapshot("before-weight", kg: "2"))
        link.perform("load", token: "before-weight", kg: 8)
        last("load").reply(busy)
        await settle()
        link.foreground(false)
        link.foreground(true)
        last("sync").reply(measured)
        await settle()
        check(link.requestedKg == nil && WKInterfaceDevice.successes == initial + 1, "Cue survived wrist down")
        print("PASS • quick load overtakes sync, one haptic only for a fresh matching measurement")
    }

    static func reviewAndRest(_ link: P1Link) async {
        await sync(link, snapshot("still-moving", phase: "active"))
        link.perform("stop", token: "still-moving")
        last("stop").reply(snapshot("releasing", phase: "active"))
        await settle()
        check(link.awaitingRelease && link.canStop, "Receipt hid Stop during release")
        link.perform("stop", token: "releasing")
        check(last("stop").fields["token"] == "releasing", "Stop unavailable while releasing")
        var review = snapshot("review", phase: "review")
        review["canSave"] = "0"
        last("stop").reply(review)
        await settle()
        check(!link.awaitingRelease && !link.canStop, "Release pending after review")
        let settling = radio.sent.count
        link.perform("save", token: "review", reps: 10, rir: "2")
        check(radio.sent.count == settling, "Save before settling")
        await sync(link, snapshot("settled", phase: "review"))
        let ready = radio.sent.count
        link.perform("save", token: "settled", reps: 0)
        link.perform("save", token: "settled", reps: 10, rir: "5")
        check(radio.sent.count == ready, "Invalid review")
        link.perform("save", token: "settled", reps: 10, rir: "4+")
        link.perform("save", token: "settled", reps: 12)
        let save = last("save")
        check(radio.sent.count == ready + 1 && save.fields["reps"] == "10" &&
            save.fields["rir"] == "4+" && link.pending == "save", "Lost or duplicate review")
        var rest = snapshot("rest", phase: "rest")
        rest["restEnd"] = String(Int64(Date.now.timeIntervalSince1970 * 1000) + 60_000)
        save.reply(snapshot("saving", phase: "busy"))
        await settle()
        check(link.saving && link.pending == nil, "Shown as saved on receipt")
        await sync(link, rest)
        check(!link.saving && link.state.rest > 0, "Saving still shown during recovery")
        let before = WKInterfaceDevice.notifications
        let beforeSkip = radio.sent.count
        link.perform("skip", token: "rest")
        check(radio.sent.count == beforeSkip + 1 && link.pending == "skip", "Missing first skip")
        link.perform("skip", token: "rest")
        check(radio.sent.count == beforeSkip + 1 && link.pending == "skip", "Duplicate skip")
        last("skip").reply(snapshot("ready-again"))
        await settle()
        check(WKInterfaceDevice.notifications == before && link.state.phase == "idle", "Cue after skip")
        print("PASS • review permissions, rep correction, one-tap RIR, recovery and skip")
    }

    static func retryDraft(_ link: P1Link) async {
        let before = radio.sent.count
        link.perform("retrySave", token: link.state.token)
        check(radio.sent.count == before, "Retry offered outside failed save")
        let failed = snapshot("draft", phase: "retrySave")
        await sync(link, failed)
        let ready = radio.sent.count
        link.perform("save", token: "draft", reps: 8)
        link.perform("retrySave", token: "older")
        link.perform("retrySave", token: "draft", reps: 8)
        check(radio.sent.count == ready, "Replaced or stale draft")
        link.perform("retrySave", token: "draft")
        link.perform("retrySave", token: "draft")
        let retry = last("retrySave")
        check(radio.sent.count == ready + 1 && retry.fields.count == 4 && link.saving, "Duplicate or modified retry")
        retry.reply(snapshot("writing", phase: "busy"))
        await settle()
        check(link.saving && link.state.phase == "busy", "Receipt prematurely completed retry")
        await sync(link, snapshot("draft-again", phase: "retrySave"))
        check(!link.saving && link.state.allows("retrySave"), "Lost retry after write failure")
        let second = radio.sent.count
        link.perform("retrySave", token: "draft-again")
        last("retrySave").reply(snapshot("saved", phase: "done"))
        await settle()
        link.perform("retrySave", token: "saved")
        check(radio.sent.count == second + 1 && !link.saving && link.state.phase == "done", "Replayed saved draft")
        print("PASS • explicit draft retry, receipt, repeat failure and confirmed completion")
    }

    static func run() async {
        let link = P1Link()
        link.foreground(true)
        check(radio.sent.count == 1, "Unexpected message on foreground")
        last("sync").reply(snapshot("initial", kg: "2"))
        await settle()
        check(link.state.kg == 2 && !link.canStop, "Initial snapshot")
        link.perform("load", token: "initial", kg: 11)
        link.perform("start", token: "initial", kg: 8)
        check(radio.sent.count == 1, "Out-of-range load or unconfirmed start")
        link.perform("load", token: "initial", kg: 8)
        let load = last("load")
        check(load.fields["kg"] == "8" && load.fields["heartbeat"] == "pulse-initial", "Load contents")
        link.perform("start", token: "initial", kg: 8)
        check(radio.sent.count == 2, "Start while load pending")
        load.reply(snapshot("initial", kg: "2"))
        await settle()
        link.perform("start", token: "initial", kg: 8)
        check(radio.sent.count == 2, "An acknowledgement is not a measured load")
        await sync(link, snapshot("locked", start: false))
        link.perform("start", token: "locked", kg: 8)
        check(radio.sent.count == 3, "canStart=0 was ignored")
        await sync(link, snapshot("ready"))
        link.perform("start", token: "initial", kg: 8)
        link.perform("start", token: "ready", kg: 7)
        check(radio.sent.count == 4, "Stale token, wrong load or automatic start")
        print("PASS • load bounds, pending, confirmation, permission and stale token")

        link.perform("start", token: "ready", kg: 8)
        check(link.pending == "start" && link.canStop, "No immediate Stop")
        let start = last("start")
        check(start.fields["kg"] == "8" && start.fields["token"] == "ready", "Start contents")
        start.reply(snapshot("ready"))
        await settle()
        check(link.pending == nil && link.canStop, "Lost Stop after same-revision acceptance")
        link.perform("start", token: "ready", kg: 8)
        check(radio.sent.count == 5, "Duplicate start")
        await sync(link, snapshot("moving", phase: "active"))
        link.perform("stop", token: "moving")
        link.perform("stop", token: "moving")
        check(radio.sent.count == 7 && link.pending == "stop", "Duplicate Stop")
        last("stop").reply(snapshot("review", phase: "review"))
        await settle()
        check(!link.canStop && link.state.phase == "review", "Stop not acknowledged")
        print("PASS • confirmed start, retained Stop, active and review")

        await sync(link, snapshot("next"))
        link.perform("start", token: "next", kg: 8)
        let slow = last("start")
        link.perform("stop", token: "next")
        let stop = last("stop")
        check(link.pending == "stop", "Stop did not supersede pending start")
        stop.reply(snapshot("stopped", phase: "review"))
        await settle()
        slow.reply(snapshot("stale", phase: "active"))
        await settle()
        check(link.state.token == "stopped" && !link.canStop, "Late start resurrected a stopped set")
        print("PASS • Stop preempts pending start and late replies are discarded")

        await sync(link, snapshot("again"))
        link.perform("start", token: "again", kg: 8)
        let lost = last("start")
        let n = radio.sent.count
        radio.reachable(false)
        await settle()
        check(link.checkStop && !link.state.online && link.pending == nil, "Missing physical Stop alert")
        link.perform("start", token: "again", kg: 8)
        link.tick()
        check(radio.sent.count == n, "Command leaked while offline")
        radio.reachable(true)
        await settle()
        check(radio.sent.count == n + 1, "Reconnect did not emit exactly one read")
        let reconnect = last("sync")
        lost.reply(snapshot("ghost", phase: "active"))
        await settle()
        check(!link.state.online && link.checkStop, "Old reply cleared offline alert")
        reconnect.reply(snapshot("restored"))
        await settle()
        check(link.state.token == "restored" && !link.checkStop && radio.sent.count == n + 1, "Replayed a start")
        print("PASS • link loss, physical Stop alert and read-only reconnect")

        await sync(link, snapshot("live", phase: "active"))
        link.perform("stop", token: "live")
        last("stop").fail(NSError(domain: "FakeConnectionLoss", code: 1))
        await settle()
        check(!link.state.online && link.checkStop && link.pending == nil, "Stop failure should ask for physical release")
        let idle: Fields = ["phase":"idle", "token":"before", "heartbeat":"pulse", "armed":"0", "canEnable":"1"]
        link.tick()
        last("sync").reply(idle)
        await settle()
        link.perform("enable", token: "before")
        let screen = last("enable")
        check(screen.fields.count == 4 && screen.fields["kg"] == nil, "Opening verification carried a weight")
        screen.reply(["phase":"busy", "token":"phone", "heartbeat":"pulse2", "preflight":"1", "accepted":"1"])
        await settle()
        let during = radio.sent.count
        link.perform("enable", token: "phone")
        link.perform("load", token: "phone", kg: 8)
        check(link.state.online && radio.sent.count == during, "Repeated activation or premature load")
        await verification(link)
        await weightFeedback(link)
        await reviewAndRest(link)
        await retryDraft(link)
        await sync(link, snapshot("active-again", phase: "active"))
        link.perform("stop", token: "active-again")
        last("stop").fail(NSError(domain: "FakeConnectionLoss", code: 1))
        await settle()
        // A stale permission bit must never override preflight or an explicit revocation.
        var prepared = snapshot("phone-prepare")
        prepared["canConfirm"] = "1"
        check(!P1Snapshot(prepared).allows("start"), "Conflicting start during Live Activity confirmation")
        var checkFields = snapshot("trial")
        checkFields["preflight"] = "1"
        let trial = P1Snapshot(checkFields)
        check(!trial.allows("load") && !trial.allows("start"), "Preflight leaked weight or start")
        checkFields["canStop"] = "1"
        check(P1Snapshot(checkFields).allows("stop"), "Missing Stop during verification")
        checkFields["preflight"] = "0"
        checkFields["armed"] = "0"
        let blocked = P1Snapshot(checkFields)
        check(!blocked.allows("load") && !blocked.allows("start"), "Revoked controls still available")
        // A reply from a suspended phone is different from an unreachable phone.
        // Neither state may retain a grant, even if stale fields arrive with it.
        link.tick()
        last("sync").reply(["phase": "offline", "token": "", "heartbeat": "", "canLoad": "0"])
        await settle()
        check(link.state.fields["phase"] == "offline", "Phone replied but is shown as unreachable")
        check(!link.state.online && link.checkStop, "Offline reply cleared physical Stop alert")
        radio.reachable(false)
        await settle()
        check(link.state.fields.isEmpty && link.checkStop, "Lost link still shown as reachable")
        let finalCount = radio.sent.count
        link.foreground(false)
        link.tick()
        check(radio.sent.count == finalCount, "Background command or sync")
        let writes = radio.sent.filter { $0.fields["action"] != "sync" }
        let ids = Set(writes.compactMap { UUID(uuidString: $0.fields["id"] ?? "") })
        check(ids.count == writes.count, "Missing or reused command ID")
        print("PASS • failed Stop, suspension, unique IDs")
        print("OK (\(count) assertions, real P1Link.swift, simulated WCSession, no hardware)")
    }
}

await Simulation.run()
SWIFT
}
if (( emit )); then
    generate
else
    generate | swift -swift-version 5 -
fi
