import Foundation
import UIKit
import WatchConnectivity
import shared

/// Offline context contains only the current owner's daily plan and receipt.
/// Legacy trainer requests are live only, never persisted or transferred.
@MainActor
final class P1WatchBridge: NSObject, WCSessionDelegate, P1WatchSeedObserver {
    static let shared = P1WatchBridge()
    private typealias Fields = [String: String]

    private var installed = false
    private var resigning = false
    private var link: WCSession?
    private var snapshot: Fields = [:]
    private var updated: Date?
    private var pulses: [(key: String, token: String, issued: Date, checkRunning: Bool)] = []
    private var startAccepted: Date?
    private var recentIDs: [UUID] = []
    private var pending: String?
    private var accepted = false

    func install() {
        guard !installed else { return }
        installed = true
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(update(_:)), name: .init("P1Watch.snapshot"), object: nil)
        center.addObserver(self, selector: #selector(receipt(_:)), name: .init("P1Watch.reply"), object: nil)
        center.addObserver(self, selector: #selector(status), name: .init("P1Watch.query"), object: nil)
        P1WatchSeed.shared.observe(observer: self)
        center.addObserver(self, selector: #selector(resign), name: UIApplication.willResignActiveNotification, object: nil)
        center.addObserver(self, selector: #selector(resume), name: UIApplication.didBecomeActiveNotification, object: nil)
        guard WCSession.isSupported() else { return }
        let session = WCSession.default
        link = session
        session.delegate = self
        session.activate()
    }

    private var activeLink: WCSession? {
        guard let link, link.activationState == .activated else { return nil }
        return link
    }

    private var connected: Bool {
        guard let session = activeLink else { return false }
        return session.isPaired && session.isWatchAppInstalled && session.isReachable
    }

    private var foreground: Bool {
        !resigning && UIApplication.shared.applicationState == .active
    }

    // Only a phone-verified session can continue while locked. Never derive
    // eligibility from Watch input, an Activity, or a saved session.
    private var nativeSession: Bool {
        foreground || (UIApplication.shared.applicationState == .background &&
            snapshot["backgroundEligible"] == "1" && snapshot["armed"] == "1")
    }

    @objc private func status() {
        publishStatus(reachable: connected && (foreground || (nativeSession && fresh(updated))))
    }

    private func publishStatus(reachable: Bool) {
        NotificationCenter.default.post(name: .init("P1Watch.status"), object: nil, userInfo: [
            "paired": activeLink?.isPaired == true ? "1" : "0",
            "installed": activeLink?.isWatchAppInstalled == true ? "1" : "0",
            "reachable": reachable ? "1" : "0"
        ])
    }

    private func invalidate() {
        snapshot.removeAll()
        updated = nil
        pulses.removeAll()
        startAccepted = nil
        // An in-process Live Activity command can synchronously publish a
        // snapshot before its receipt, even without an installed Watch app.
    }

    @objc private func resign() {
        // A pre-existing Stop grant survives suspension, other grants do not.
        resigning = true
        updated = nil
        expireGrants()
        publishStatus(reachable: false)
    }

    @objc private func resume() {
        resigning = false
        updated = nil
        expireGrants()
        status()
        publishPlan()
    }

    // A prescription is an optional offline seed. This reader never refreshes
    // a workout grant, touches the trainer, or requests account credentials.
    private func dailyPlan() -> Fields {
        guard let link = activeLink, link.isPaired, link.isWatchAppInstalled else { return [:] }
        let seed = P1WatchSeed.shared.read()
        guard seed.keys.allSatisfy({ $0 == "planJSON" || $0 == "completedJSON" }),
              seed.values.allSatisfy({ !$0.isEmpty }),
              let encoded = try? PropertyListSerialization.data(fromPropertyList: seed,
                                                                 format: .binary, options: 0),
              encoded.count <= 60 * 1024 else { return [:] }
        return seed
    }

    nonisolated func planChanged() {
        DispatchQueue.main.async { self.publishPlan() }
    }

    private func publishPlan() {
        guard let link = activeLink, link.isPaired, link.isWatchAppInstalled else { return }
        let seed = dailyPlan()
        guard link.applicationContext as? Fields != seed else { return }
        // Empty context also replaces a stale owner when switching profiles.
        // A failed delivery can be retried on the next activation or sync.
        try? link.updateApplicationContext(seed)
    }

    private func expireGrants() {
        for index in pulses.indices { pulses[index].issued = .distantPast }
    }

    @objc private func update(_ note: Notification) {
        defer { status() }
        guard connected, let fields = note.userInfo as? Fields,
              let phase = fields["phase"], phase != "offline",
              let token = fields["token"], !token.isEmpty else {
            invalidate()
            return
        }
        snapshot = fields
        if nativeSession {
            updated = Date()
        } else {
            updated = nil
            expireGrants()
        }
    }

    @objc private func receipt(_ note: Notification) {
        guard let pending, let fields = note.userInfo as? Fields, fields["id"] == pending else { return }
        accepted = fields["accepted"] == "1"
        self.pending = nil
    }

    private func fresh(_ date: Date?) -> Bool {
        guard let date else { return false }
        return (0.0...3.0).contains(-date.timeIntervalSinceNow)
    }

    private var checkRunning: Bool {
        foreground && snapshot["preflight"] == "1" && snapshot["armed"] == "0" &&
            snapshot["checkRunning"] == "1" && snapshot["canStop"] == "1"
    }

    private func response() -> Fields {
        guard connected, nativeSession,
              fresh(updated), let token = snapshot["token"] else {
            return ["phase": "offline", "token": "", "heartbeat": "",
                    "canLoad": "0", "canStart": "0", "canStop": "0", "canSave": "0"]
        }
        let key = UUID().uuidString
        pulses.append((key, token, Date(), checkRunning))
        if pulses.count > 8 { pulses.removeFirst() }
        var fields = snapshot
        fields["heartbeat"] = key
        return fields
    }

    private func permits(_ fields: Fields, action: String) -> Bool {
        guard let phase = snapshot["phase"], let key = fields["heartbeat"],
              let pulse = pulses.first(where: { $0.key == key }) else { return false }
        // Stop is bound to this watch connection but must survive a revision
        // change, an interrupted UI and the transition from Start to active.
        if action == "stop" {
            return fields.count == 4 && fields["token"] != nil &&
                (snapshot["canStop"] == "1" || fresh(startAccepted))
        }
        guard nativeSession, fresh(updated), fresh(pulse.issued),
              fields["token"] == pulse.token, pulse.token == snapshot["token"] else { return false }
        switch action {
        case "enable":
            // A navigation request only. Never translate it to a trainer command.
            return foreground && phase == "idle" && fields.count == 4 && snapshot["canEnable"] == "1" &&
                snapshot["preflight"] == "0" && snapshot["armed"] == "0"
        case "checkLoad", "checkStart":
            guard foreground, fields.count == 4, snapshot["preflight"] == "1", snapshot["armed"] == "0",
                  snapshot["canStop"] != "1", snapshot["checkRunning"] != "1" else { return false }
            if action == "checkLoad" { return snapshot["canCheckLoad"] == "1" }
            return snapshot["canCheckStart"] == "1" && snapshot["kg"] == "2"
        case "load", "start":
            guard snapshot["armed"] == "1", fields.count == 5,
                  let raw = fields["kg"], let kg = Int(raw), String(kg) == raw,
                  let min = Int(snapshot["min"] ?? ""), let max = Int(snapshot["max"] ?? ""),
                  kg >= min, kg <= max else { return false }
            if action == "load" { return (phase == "idle" || phase == "rest") && snapshot["canLoad"] == "1" }
            return phase == "idle" && snapshot["canStart"] == "1" && snapshot["kg"] == raw
        case "save":
            guard fields.count == 6, let raw = fields["reps"], let reps = Int(raw),
                  String(reps) == raw, (1...999).contains(reps), let rir = fields["rir"] else { return false }
            return phase == "review" && snapshot["canSave"] == "1" && ["", "0", "1", "2", "3", "4+"].contains(rir)
        case "skip":
            return fields.count == 4 && phase == "rest"
        case "retrySave":
            return fields.count == 4 && phase == "retrySave"
        default:
            return false
        }
    }

    private func apply(_ fields: Fields) -> Bool {
        guard connected, fields["verifiedPress"] == nil, let action = fields["action"],
              permits(fields, action: action) else { return false }
        // Emergency Stop does not need a current grant. Only a press from a
        // Watch that saw this running trial can count toward verification.
        var command = fields
        if ["checkLoad", "checkStart", "load", "start"].contains(action) {
            // The originating Watch abandons an unanswered command after 2 s.
            // Bound the entire path from the last phone-issued pulse, including
            // transit and the final paced BLE write. Stop is never delayed.
            guard let pulse = pulses.first(where: { $0.key == fields["heartbeat"] }) else { return false }
            let elapsed = -pulse.issued.timeIntervalSinceNow
            guard (0.0..<1.95).contains(elapsed) else { return false }
            let remaining = 1950 - Int((elapsed * 1000).rounded(.up))
            guard remaining > 0 else { return false }
            command["budgetMs"] = String(min(remaining, 1400))
        }
        if action == "stop", checkRunning, fresh(updated),
           let pulse = pulses.first(where: { $0.key == fields["heartbeat"] }),
           pulse.checkRunning, fresh(pulse.issued), pulse.token == snapshot["token"],
           fields["token"] == pulse.token {
            command["verifiedPress"] = "1"
        }
        return submit(command, origin: "native")
    }

    // The widget cannot invoke the native watch's one-message start path.
    func submitLive(_ fields: [String: String]) -> Bool {
        guard fields["verifiedPress"] == nil, let action = fields["action"],
              ["prepare", "confirm", "stop", "skip", "save"].contains(action),
              action == "stop" || foreground else { return false }
        return submit(fields, origin: "live")
    }

    private func submit(_ fields: Fields, origin: String) -> Bool {
        guard pending == nil, let id = fields["id"], let uuid = UUID(uuidString: id),
              !recentIDs.contains(uuid) else { return false }
        recentIDs.append(uuid)
        if recentIDs.count > 128 { recentIDs.removeFirst() }
        pending = id
        accepted = false
        // NotificationCenter calls KMP inline. No observer or no matching
        // receipt is a rejection. Never wait for Bluetooth or a network write.
        var command = fields
        command["origin"] = origin
        NotificationCenter.default.post(name: .init("P1Watch.command"), object: nil, userInfo: command)
        pending = nil
        if accepted {
            expireGrants()
            if fields["action"] == "start" || fields["action"] == "checkStart" { startAccepted = Date() }
            if fields["action"] == "stop" { startAccepted = nil }
        }
        return accepted
    }

    private func handle(_ fields: Fields) -> Fields {
        if fields == ["action": "sync"] {
            // A Watch message can wake a suspended phone before any timer.
            // Refresh the projection synchronously, never the BLE sample time.
            if connected {
                if !foreground { updated = nil }
                NotificationCenter.default.post(name: .init("P1Watch.refresh"), object: nil)
                if !foreground && updated == nil {
                    expireGrants()
                    publishStatus(reachable: false)
                }
            }
            return response()
        }
        let ok = apply(fields)
        var result = response()
        result["accepted"] = ok ? "1" : "0"
        return result
    }

    // WCSession delivers on a serial background queue. Marshal in arrival order,
    // including session changes, before inspecting state or notifying KMP.
    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any],
                             replyHandler: @escaping ([String: Any]) -> Void) {
        let fields = message as? [String: String] ?? [:]
        let wantsPlan = message["action"] as? String == "dailyPlan"
        DispatchQueue.main.async {
            if wantsPlan {
                guard fields == ["action": "dailyPlan"], session === self.activeLink else {
                    replyHandler([:])
                    return
                }
                replyHandler(self.dailyPlan())
                return
            }
            replyHandler(self.handle(fields))
        }
    }

    private nonisolated func linkChanged(reactivate: Bool = false) {
        DispatchQueue.main.async {
            // By the time this block runs the session may already be reachable
            // again. Revoke work accepted on the previous link before reading it.
            self.publishStatus(reachable: false)
            self.invalidate()
            if reactivate { self.link?.activate() }
            self.status()
            self.publishPlan()
        }
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
                             error: Error?) { linkChanged() }
    nonisolated func sessionReachabilityDidChange(_ session: WCSession) { linkChanged() }
    nonisolated func sessionWatchStateDidChange(_ session: WCSession) { linkChanged() }
    nonisolated func sessionDidBecomeInactive(_ session: WCSession) { linkChanged() }
    nonisolated func sessionDidDeactivate(_ session: WCSession) { linkChanged(reactivate: true) }
}
