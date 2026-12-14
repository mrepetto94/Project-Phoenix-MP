#!/usr/bin/env bash
# On macOS run this directly or pipe --emit-swift into swift -swift-version 5 -.
# Use the real bridge and Foundation notifications, with no BLE, UIKit or Watch hardware.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../iosApp/PhoenixApp/PhoenixApp/P1WatchBridge.swift"

generate() {
    cat <<'SWIFT'
import Foundation
enum WCSessionActivationState { case inactive, activated }
protocol WCSessionDelegate: AnyObject {}
final class WCSession {
    static let `default` = WCSession()
    static func isSupported() -> Bool { true }
    weak var delegate: WCSessionDelegate?
    var activationState = WCSessionActivationState.inactive
    var isPaired = true
    var isWatchAppInstalled = true
    var isReachable = true
    var applicationContext = [String: Any]()
    var contextWrites = 0
    func updateApplicationContext(_ data: [String: Any]) throws {
        applicationContext = data
        contextWrites += 1
    }
    func activate() { activationState = .activated }
}
protocol P1WatchSeedObserver: AnyObject { func planChanged() }
@MainActor
final class P1WatchSeed {
    static let shared = P1WatchSeed()
    var seed = [String: String]()
    var listener: P1WatchSeedObserver?
    func observe(observer: P1WatchSeedObserver) { listener = observer }
    func changed() async {
        listener?.planChanged()
        await withCheckedContinuation { continuation in
            DispatchQueue.main.async { continuation.resume() }
        }
    }
    func read() -> [String: String] { seed }
}
@MainActor
final class UIApplication {
    enum State { case active, inactive, background }
    static let shared = UIApplication()
    static let willResignActiveNotification = Notification.Name("WillResign")
    static let didBecomeActiveNotification = Notification.Name("DidBecomeActive")
    var applicationState = State.active
}
SWIFT
    sed '/^import /d' "$src"
    cat <<'SWIFT'

@MainActor
final class Simulation: NSObject {
    typealias Fields = [String: String]
    let app = UIApplication.shared
    let radio = WCSession.default
    let bridge = P1WatchBridge.shared
    let center = NotificationCenter.default
    var count = 0
    var sent = [Fields]()
    var reachable = false
    var publishOnRefresh = true
    var current: Fields = [
        "token": "one", "phase": "idle", "kg": "8", "min": "2", "max": "10",
        "armed": "1", "canLoad": "1", "canStart": "1", "canStop": "0", "canSave": "0",
        "preflight": "0", "canEnable": "0", "backgroundEligible": "1"
    ]
    func check(_ ok: Bool, _ reason: String, line: UInt = #line) {
        guard ok else { fatalError("FAIL at line \(line) • \(reason)") }
        count += 1
    }
    func publish() {
        center.post(name: .init("P1Watch.snapshot"), object: nil, userInfo: current)
    }
    @objc func refresh(_ note: Notification) {
        if publishOnRefresh { publish() }
    }
    @objc func status(_ note: Notification) {
        reachable = note.userInfo?["reachable"] as? String == "1"
    }
    @objc func command(_ note: Notification) {
        let cmd = note.userInfo as! Fields
        sent.append(cmd)
        center.post(name: .init("P1Watch.reply"), object: nil, userInfo: ["id": cmd["id"]!, "accepted": "1"])
    }
    func send(_ message: Fields = ["action": "sync"]) async -> Fields {
        await withCheckedContinuation { continuation in
            bridge.session(radio, didReceiveMessage: message) { reply in
                continuation.resume(returning: reply as! Fields)
            }
        }
    }
    func request(_ snapshot: Fields, _ action: String, _ kg: String = "8") -> Fields {
        var msg = ["id": UUID().uuidString, "action": action,
                   "token": snapshot["token"] ?? "", "heartbeat": snapshot["heartbeat"] ?? ""]
        if action == "load" || action == "start" { msg["kg"] = kg }
        if action == "save" { msg["reps"] = "10"; msg["rir"] = "2" }
        return msg
    }
    func offlinePlan() async {
        let request = ["action": "dailyPlan"]
        let seed = P1WatchSeed.shared
        check(await send(request).isEmpty, "Unexpected plan without active owner")
        seed.seed = ["planJSON": #"{"id":"squat"}"#]
        center.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        check(radio.applicationContext as? Fields == seed.seed, "Plan not published on activation")
        let writes = radio.contextWrites
        await seed.changed()
        check(radio.contextWrites == writes, "Unchanged context published twice")
        app.applicationState = .background
        check(await send(request) == seed.seed, "Locked phone could not supply the daily plan")
        check(await send(["action": "dailyPlan", "kg": "8"]).isEmpty, "Plan request accepted extra fields")
        seed.seed = ["completedJSON": #"{"complete":true}"#]
        radio.isReachable = false
        await seed.changed()
        check(radio.applicationContext as? Fields == seed.seed, "Offline Watch lost completion context")
        radio.isReachable = true
        check(await send(request) == seed.seed, "Completion missing from handshake")
        radio.isPaired = false
        check(await send(request).isEmpty, "Plan leaked to an unpaired Watch")
        radio.isPaired = true
        radio.isWatchAppInstalled = false
        check(await send(request).isEmpty, "Plan leaked to an uninstalled Watch")
        radio.isWatchAppInstalled = true
        seed.seed = ["token": "invalid", "planJSON": "{}"]
        check(await send(request).isEmpty, "Unexpected fields in seed")
        seed.seed = ["planJSON": String(repeating: "x", count: 65536)]
        check(await send(request).isEmpty, "Oversized payload admitted")
        seed.seed = [:]
        await seed.changed()
        check(radio.applicationContext.isEmpty, "Revoked owner retained application context")
        check(sent.isEmpty, "Reading a plan reached the trainer")
        app.applicationState = .active
    }
    func verification() async {
        current = ["phase": "busy", "token": "prepare", "armed": "0", "preflight": "1",
                   "kg": "8", "canCheckLoad": "1", "canCheckStart": "0", "canStop": "0"]
        let stale = await send()
        try? await Task.sleep(for: .milliseconds(2050))
        publish()
        check(await send(request(stale, "checkLoad"))["accepted"] == "0", "Delayed checkLoad still accepted")
        let setup = await send()
        check(await send(request(setup, "checkStart"))["accepted"] == "0", "Started before preparation")
        check(await send(request(setup, "checkLoad"))["accepted"] == "1", "Preparation rejected")
        check((1...1400).contains(Int(sent.last?["budgetMs"] ?? "") ?? 0), "Missing writer deadline")
        current["canCheckLoad"] = "0"
        current["canCheckStart"] = "1"
        current["token"] = "ready"
        current["kg"] = "2"
        let ready = await send()
        var modified = request(ready, "checkStart")
        modified["kg"] = "2"
        check(await send(modified)["accepted"] == "0", "Accepted extra trial fields")
        check(!bridge.submitLive(request(ready, "checkStart")), "Widget initiated trial")
        check(await send(request(ready, "checkStart"))["accepted"] == "1", "Trial rejected")
        check(await send(request(ready, "stop"))["accepted"] == "1", "Immediate Stop blocked")
        check(sent.last?["verifiedPress"] == nil, "Premature Stop qualified")
        current["token"] = "active"
        current["phase"] = "active"
        current["canCheckStart"] = "0"
        current["canStop"] = "1"
        let starting = await send()
        current["checkRunning"] = "1"
        publish()
        check(await send(request(starting, "stop"))["accepted"] == "1", "Early press did not stop")
        check(sent.last?["verifiedPress"] == nil, "Early Stop retroactively verified")
        let active = await send()
        var forged = request(active, "stop")
        forged["verifiedPress"] = "1"
        check(await send(forged)["accepted"] == "0" && !bridge.submitLive(forged), "Accepted forged proof")
        check(bridge.submitLive(request(active, "stop")), "Widget cannot stop")
        check(sent.last?["verifiedPress"] == nil, "Widget verified the trial")
        check(await send(request(active, "stop"))["accepted"] == "1", "Expired pulse cannot stop")
        check(sent.last?["verifiedPress"] == nil, "Expired pulse verified")
        let currentGrant = await send()
        check(await send(request(currentGrant, "stop"))["accepted"] == "1", "Verified Stop rejected")
        check(sent.last?["verifiedPress"] == "1" && sent.last?["origin"] == "native", "Fresh Stop not marked")
        let resigning = await send()
        center.post(name: UIApplication.willResignActiveNotification, object: nil)
        app.applicationState = .background
        check(await send(request(resigning, "stop"))["accepted"] == "1", "Background Stop lost")
        check(sent.last?["verifiedPress"] == nil, "Background Stop verified")
        check(await send(request(ready, "checkStart"))["accepted"] == "0", "Background check started")
        check(sent.filter { $0["verifiedPress"] != nil }.count == 1, "Unexpected proof count")
    }
    func run() async {
        center.addObserver(self, selector: #selector(refresh(_:)), name: .init("P1Watch.refresh"), object: nil)
        center.addObserver(self, selector: #selector(status(_:)), name: .init("P1Watch.status"), object: nil)
        center.addObserver(self, selector: #selector(command(_:)), name: .init("P1Watch.command"), object: nil)
        defer { center.removeObserver(self) }
        bridge.install()
        await offlinePlan()
        publish()
        let initial = await send()
        check(initial["phase"] == "idle" && reachable, "Foreground handshake")
        center.post(name: UIApplication.willResignActiveNotification, object: nil)
        check(!reachable, "Resign did not revoke reachability")
        app.applicationState = .background
        publishOnRefresh = false
        check(await send()["phase"] == "offline", "No fresh background snapshot")
        publishOnRefresh = true
        let locked = await send()
        check(locked["phase"] == "idle" && reachable, "Fresh background handshake")
        check(await send(request(initial, "start"))["accepted"] == "0", "Reused foreground grant")
        check(await send(request(locked, "enable"))["accepted"] == "0", "Enabled in background")
        check(await send(request(locked, "load", "11"))["accepted"] == "0", "Accepted invalid weight")
        check(await send(request(locked, "start", "7"))["accepted"] == "0", "Accepted wrong start weight")
        check(!bridge.submitLive(request(locked, "prepare")), "Widget started preparation while locked")
        check(sent.isEmpty, "Unexpected side effect")
        let load = request(locked, "load", "7")
        check(await send(load)["accepted"] == "1", "Native load rejected")
        check(sent.last?["origin"] == "native" && sent.last?["kg"] == "7", "Wrong command forwarded")
        check(await send(load)["accepted"] == "0", "Duplicate load accepted")
        let abandoned = await send()
        publishOnRefresh = false
        check(await send()["phase"] == "offline" && !reachable, "Missing refresh retained the link")
        publishOnRefresh = true
        let grant = await send()
        check(await send(request(abandoned, "start"))["accepted"] == "0", "Grant survived a missing refresh")
        check(await send(request(grant, "start"))["accepted"] == "1", "Native start rejected")
        check(await send(request(grant, "stop"))["accepted"] == "1", "Lost immediate Stop")
        current["phase"] = "review"
        current["canSave"] = "1"
        check(await send(request(await send(), "save"))["accepted"] == "1", "Native save rejected")
        let review = await send()
        check(await send(request(review, "retrySave"))["accepted"] == "0", "Retry during review")
        current["phase"] = "retrySave"
        current["token"] = "draft"
        current["canSave"] = "0"
        let failed = await send()
        check(await send(request(review, "retrySave"))["accepted"] == "0", "Stale draft retry")
        var rewritten = request(failed, "retrySave")
        rewritten["reps"] = "12"
        check(await send(rewritten)["accepted"] == "0", "Changed draft through retry")
        let retry = request(failed, "retrySave")
        check(await send(retry)["accepted"] == "1", "Locked native retry rejected")
        check(sent.last?["origin"] == "native" && sent.last?.count == 5, "Unexpected retry fields")
        check(await send(retry)["accepted"] == "0", "Duplicate draft retry")
        current["phase"] = "rest"
        check(await send(request(await send(), "skip"))["accepted"] == "1", "Native skip rejected")
        current["phase"] = "idle"
        let old = await send()
        current["backgroundEligible"] = "0"
        check(await send()["phase"] == "offline", "Ineligible snapshot leaked")
        current["backgroundEligible"] = "1"
        current["armed"] = "0"
        current["canEnable"] = "1"
        check(await send()["phase"] == "offline", "Unarmed background session exposed")
        current["armed"] = "1"
        let new = await send()
        check(await send(request(old, "start"))["accepted"] == "0", "Lease loss resurrected grant")
        radio.isReachable = false
        bridge.sessionReachabilityDidChange(radio)
        check(await send()["phase"] == "offline", "Offline link exposed")
        radio.isReachable = true
        bridge.sessionReachabilityDidChange(radio)
        _ = await send()
        check(await send(request(new, "load"))["accepted"] == "0", "Replay across disconnect")
        let beforeResume = await send()
        app.applicationState = .active
        center.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        publish()
        check(await send(request(beforeResume, "start"))["accepted"] == "0", "Background grant survived resume")
        current["armed"] = "0"
        current["backgroundEligible"] = "0"
        publish()
        check(await send(request(await send(), "enable"))["accepted"] == "1", "Foreground navigation blocked")
        check(sent.compactMap { $0["action"] } == ["load", "start", "stop", "save", "retrySave", "skip", "enable"], "Unexpected command list")
        current["phase"] = "retrySave"
        publish()
        check(!bridge.submitLive(request(await send(), "retrySave")), "Widget submitted a draft retry")
        await verification()
        print("OK (\(count) assertions, real P1WatchBridge, simulated lifecycle and transport)")
    }
}
await Simulation().run()
SWIFT
}
if [[ ${1:-} == --emit-swift ]]; then
    generate
else
    generate | swift -swift-version 5 -
fi
