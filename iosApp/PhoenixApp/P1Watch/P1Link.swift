import Foundation
import Combine
import WatchConnectivity
import WatchKit

struct P1Snapshot {
    let fields: [String: String]
    init(_ fields: [String: String] = [:]) { self.fields = fields }

    subscript(_ key: String) -> String { fields[key] ?? "" }
    var phase: String { fields["phase"] ?? "offline" }
    var token: String { self["token"] }
    var online: Bool { phase != "offline" && !token.isEmpty && !self["heartbeat"].isEmpty }
    var kg: Int? { Int(self["kg"]) }
    var reps: Int? { Int(self["reps"]) }
    var limits: ClosedRange<Int>? {
        guard let lo = Int(self["min"]), let hi = Int(self["max"]), 0 < lo, lo <= hi else { return nil }
        return lo...hi
    }
    var rest: Int64 { phase == "rest" ? Int64(self["restEnd"]) ?? 0 : 0 }
    var deadline: Date { Date(timeIntervalSince1970: Double(rest) / 1000) }
    var checkRunning: Bool {
        online && self["preflight"] == "1" && self["armed"] == "0" &&
            self["checkRunning"] == "1" && self["canStop"] == "1"
    }
    func allows(_ action: String) -> Bool {
        guard online else { return false }
        switch action {
        case "stop": return self["canStop"] == "1"
        case "enable":
            return phase == "idle" && self["canEnable"] == "1" && self["armed"] == "0" && self["preflight"] != "1"
        case "checkLoad", "checkStart":
            guard self["preflight"] == "1", self["armed"] == "0", self["canStop"] != "1",
                  self["checkRunning"] != "1" else { return false }
            if action == "checkLoad" { return self["canCheckLoad"] == "1" }
            return self["canCheckStart"] == "1" && self["kg"] == "2"
        case "start", "load":
            guard self["armed"] == "1", self["preflight"] != "1" else { return false }
            if action == "start" {
                return phase == "idle" && self["canStart"] == "1" && self["canConfirm"] != "1"
            }
            return (phase == "idle" || phase == "rest") && self["canLoad"] == "1"
        case "save": return phase == "review" && self["canSave"] == "1"
        case "retrySave": return phase == "retrySave"
        case "skip": return phase == "rest"
        default: return false
        }
    }
}

// Keep only one foreground observation. A command never survives a timeout,
// a wrist-down transition or a newer stop. Only read requests recur.
@MainActor
final class P1Link: NSObject, ObservableObject, WCSessionDelegate {
    @Published private(set) var state = P1Snapshot()
    @Published private(set) var pending: String?
    @Published private(set) var rejected = false
    @Published private(set) var checkStop = false
    // Local observation only. A changed weight must pass through a busy
    // receipt and then a separate, measured idle snapshot on this same set.
    private var loadReadback: (kg: Int, origin: P1Snapshot, issued: ContinuousClock.Instant)?
    var requestedKg: Int? { loadReadback?.kg }
    // Presentation only. A receipt must not imply release or a saved set.
    private(set) var awaitingRelease = false
    private(set) var saving = false
    var pollMilliseconds: Int {
        if pending != nil || requestedKg != nil ||
            (state["preflight"] == "1" && canStop && !state.checkRunning) { return 250 }
        if canStop || state.phase == "review" && !state.allows("save") { return 500 }
        return 1000
    }
    // A positive reply means the phone accepted the gesture. Only a later
    // revision can acknowledge the machine transition.
    private var startingRevision: String?
    var canStop: Bool {
        state.allows("stop") || startingRevision != nil || pending == "start" ||
            pending == "checkStart" || pending == "stop"
    }
    private var visible = false
    private var request: UUID?
    private var sent = ContinuousClock.Instant.now
    private var received = ContinuousClock.Instant.now
    private var restToSignal: Int64?
    private var lastSignal: Int64?
    private var session: WCSession? { WCSession.isSupported() ? WCSession.default : nil }

    override init() {
        super.init()
        session?.delegate = self
        session?.activate()
    }

    func foreground(_ active: Bool) {
        visible = active
        if active { tick() } else { disconnect() }
    }

    private func disconnect() {
        checkStop = checkStop || canStop || state.phase == "active"
        startingRevision = nil
        loadReadback = nil
        awaitingRelease = false
        saving = false
        request = nil
        pending = nil
        state = P1Snapshot()
        restToSignal = nil
    }

    func tick() {
        guard visible else { return }
        guard let session, session.activationState == .activated, session.isReachable else {
            disconnect()
            return
        }
        if request != nil && sent.duration(to: .now) >= .seconds(2) { disconnect() }
        if request == nil { send("sync", via: session) }
        if pending != "skip" { signalRestIfDue() }
    }

    private func signalRestIfDue() {
        if let end = restToSignal, end == state.rest, end != lastSignal, state.deadline <= .now {
            lastSignal = end
            restToSignal = nil
            WKInterfaceDevice.current().play(.notification)
        }
    }

    func perform(_ action: String, token: String, kg: Int? = nil, reps: Int? = nil, rir: String = "") {
        guard visible, token == state.token, action == "stop" ? canStop : state.allows(action) && !canStop,
              action == "stop" || loadReadback == nil,
              pending == nil || (action == "stop" && pending != "stop") else { return }
        guard let session, session.activationState == .activated, session.isReachable,
              action == "stop" || received.duration(to: .now) < .seconds(3) else {
            disconnect()
            return
        }
        var extra = ["token": token, "heartbeat": state["heartbeat"]]
        if action == "load" || action == "start" {
            guard let kg, state.limits?.contains(kg) == true,
                  action != "start" || kg == state.kg else { return }
            extra["kg"] = String(kg)
            if action == "load", let previous = state.kg, previous != kg {
                loadReadback = (kg, state, .now)
            }
        }
        if action == "save" {
            guard let reps, (1...999).contains(reps), ["", "0", "1", "2", "3", "4+"].contains(rir) else { return }
            extra["reps"] = String(reps)
            extra["rir"] = rir
        }
        if action == "stop" {
            loadReadback = nil
            awaitingRelease = true
        }
        // Retry the phone's confirmed draft verbatim. Never reconstruct a set
        // on the wrist or replay a write automatically after reconnection.
        if action == "retrySave", kg != nil || reps != nil || !rir.isEmpty { return }
        if action == "save" || action == "retrySave" { saving = true }
        rejected = false
        pending = action
        send(action, via: session, fields: extra)
    }

    private func send(_ action: String, via session: WCSession, fields: [String: String] = [:]) {
        let id = UUID()
        request = id
        sent = .now
        var message = fields
        message["action"] = action
        if action != "sync" { message["id"] = id.uuidString }
        session.sendMessage(message, replyHandler: { [weak self] reply in
            let values = reply as? [String: String]
            Task { @MainActor in self?.accept(values, for: id) }
        }, errorHandler: { [weak self] _ in
            Task { @MainActor in self?.accept(nil, for: id) }
        })
    }

    private func observeLoad(_ snapshot: P1Snapshot) {
        guard let load = loadReadback else { return }
        guard !rejected, load.issued.duration(to: .now) < .seconds(3),
              snapshot.token != load.origin.token, snapshot["heartbeat"] != state["heartbeat"],
              snapshot["exercise"] == load.origin["exercise"], snapshot["target"] == load.origin["target"],
              snapshot["armed"] == "1", snapshot["preflight"] == "0", snapshot["canStop"] == "0" else {
            loadReadback = nil
            return
        }
        if snapshot.phase == "busy" { return }
        loadReadback = nil
        // canLoad requires fresh symmetric BLE telemetry matching both cables.
        // An accepted command, or the displayed number alone, proves neither.
        if pending == nil, state.phase == "busy", snapshot.token != state.token,
           snapshot.phase == "idle", snapshot.kg == load.kg, snapshot.limits?.contains(load.kg) == true,
           snapshot.allows("load") {
            WKInterfaceDevice.current().play(.success)
        }
    }

    private func accept(_ reply: [String: String]?, for id: UUID) {
        guard visible, request == id else { return }
        guard let reply, sent.duration(to: .now) < .seconds(2) else { disconnect(); return }
        let snapshot = P1Snapshot(reply)
        guard snapshot.online else {
            disconnect()
            // A response confirms the phone was reached, even if the workout
            // screen is suspended. Discard every permission and cached metric.
            if reply["phase"] == "offline" { state = P1Snapshot(["phase": "offline"]) }
            return
        }
        if pending != nil { rejected = snapshot["accepted"] != "1" }
        else if state.token != snapshot.token { rejected = false }
        if !snapshot.allows("stop") || rejected { awaitingRelease = false }
        if snapshot.phase != "busy" || rejected { saving = false }
        observeLoad(snapshot)
        if (pending == "start" || pending == "checkStart") && !rejected { startingRevision = state.token }
        if startingRevision != snapshot.token { startingRevision = nil }
        if snapshot.checkRunning && !state.checkRunning && pending != "stop" {
            WKInterfaceDevice.current().play(.notification)
        }
        // A sync may straddle the very last timer tick.
        if pending == nil && snapshot.phase == "idle" { signalRestIfDue() }
        if snapshot.rest != state.rest {
            restToSignal = snapshot.deadline > .now ? snapshot.rest : nil
        }
        received = .now
        checkStop = false
        request = nil
        state = snapshot
        pending = nil
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        Task { @MainActor [weak self] in self?.tick() }
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        Task { @MainActor [weak self] in self?.tick() }
    }
}
