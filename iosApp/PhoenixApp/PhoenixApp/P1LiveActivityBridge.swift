import ActivityKit
import Foundation
import UIKit

/// Only the P1 device build embeds this optional extension. Running the
/// standalone Phoenix target, disabling activities or removing the extension
/// when signing must not change the behaviour of the training session.
@available(iOS 18.0, *)
@MainActor
final class P1LiveActivityBridge: NSObject {
    static let shared = P1LiveActivityBridge()
    private typealias Snapshot = P1ActivityAttributes.ContentState
    private typealias Control = P1ActivityAttributes.Control
    private typealias Session = Activity<P1ActivityAttributes>

    private var session: Session?
    private var pending: Task<Void, Never>?
    private var last: Snapshot?
    private var base: Snapshot?
    private var control: Control?
    private var updated: ContinuousClock.Instant?

    private struct Preparation {
        let source: Control
        let requested: ContinuousClock.Instant
        var confirmation: String?
        var valid: Bool { requested.duration(to: .now) < .seconds(8) }
    }
    private var preparation: Preparation?
    // KMP publishes the next revision synchronously, immediately before its
    // acknowledgement. Hold that snapshot for this call only to avoid a
    // transient empty button and a redundant ActivityKit update.
    private var awaitingPreparation: [String: String]?

    func install() {
        guard let plugins = Bundle.main.builtInPlugInsURL,
              FileManager.default.fileExists(atPath: plugins.appendingPathComponent("P1Activity.appex").path)
        else { return }
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(wrist(_:)), name: .init("P1Watch.snapshot"), object: nil)
        center.addObserver(self, selector: #selector(handleLiveControl(_:)), name: .init("P1LiveActivity.action"), object: nil)
        center.addObserver(self, selector: #selector(receive(_:)), name: .init("P1LiveActivity.update"), object: nil)
        center.addObserver(self, selector: #selector(close), name: .init("P1LiveActivity.end"), object: nil)
        center.addObserver(self, selector: #selector(resign), name: UIApplication.willResignActiveNotification, object: nil)
        // A terminated process may have left an old activity on the Lock Screen.
        close()
    }

    @objc private func receive(_ notification: Notification) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled,
              let data = notification.userInfo,
              let exercise = data["exercise"] as? String, !exercise.isEmpty,
              let target = data["target"] as? String,
              let value = data["restEndsAtMs"] as? String, let milliseconds = Int64(value)
        else {
            close()
            return
        }
        let date = Date(timeIntervalSince1970: Double(milliseconds) / 1000)
        base = Snapshot(
            exercise: String(exercise.prefix(72)),
            target: String(target.prefix(96)),
            restUntil: date > .now ? date : nil,
            control: nil
        )
        render()
    }

    // KMP publishes even when no native watch app is installed. The ordinary
    // activity remains the source of the guest timer and screen lifetime.
    @objc private func wrist(_ note: Notification) {
        let fields = note.userInfo as? [String: String] ?? [:]
        updated = .now
        if awaitingPreparation != nil && fields["canConfirm"] == "1" {
            awaitingPreparation = fields
            return
        }
        awaitingPreparation = nil
        if fields["phase"] != "idle" || fields["armed"] != "1" || fields["canStart"] != "1" {
            preparation = nil
        }
        control = choice(fields)
        render()
    }

    @objc private func resign() {
        updated = nil
        preparation = nil
        awaitingPreparation = nil
        if control?.action != "stop" {
            control = nil
            render()
        }
    }

    private func choice(_ fields: [String: String]) -> Control? {
        guard let phase = fields["phase"], phase != "offline",
              let token = fields["token"], !token.isEmpty else { return nil }
        if fields["canStop"] == "1" {
            return Control(action: "stop", token: token, value: "")
        }
        guard UIApplication.shared.applicationState == .active else { return nil }
        if phase == "rest" {
            return Control(action: "skip", token: token, value: "")
        }
        if phase == "review", fields["canSave"] == "1", let reps = fields["reps"],
           let count = Int(reps), String(count) == reps, (1...999).contains(count) {
            return Control(action: "save", token: token, value: reps)
        }
        // Only KMP can arm the link, after a locally verified manual Stop.
        guard phase == "idle", fields["armed"] == "1", fields["canStart"] == "1",
              let kg = fields["kg"], let weight = Int(kg),
              let lower = Int(fields["min"] ?? ""), let upper = Int(fields["max"] ?? ""),
              String(weight) == kg, weight > 0, weight >= lower, weight <= upper else { return nil }
        if fields["canConfirm"] == "1" {
            // The acknowledgement of the first tap must precede the new
            // revision. Never adopt a second confirmation token or weight.
            guard let grant = preparation, grant.valid, grant.source.value == kg,
                  grant.source.token != token, grant.confirmation == nil || grant.confirmation == token
            else {
                preparation = nil
                return nil
            }
            preparation?.confirmation = token
            return Control(action: "confirm", token: token, value: kg)
        }
        if let grant = preparation, grant.valid, grant.source.token == token { return nil }
        preparation = nil
        return Control(action: "prepare", token: token, value: kg)
    }

    @objc private func handleLiveControl(_ note: Notification) {
        guard let request = note.object as? P1ActivityRequest,
              let state = note.userInfo as? [String: String],
              let session, let control, last?.control == control,
              state == ["activityID": session.id, "action": control.action,
                        "token": control.token, "value": control.value]
        else { return }
        if control.action == "stop" {
            guard session.activityState == .active || session.activityState == .stale else { return }
        } else {
            guard UIApplication.shared.applicationState == .active,
                  ActivityAuthorizationInfo().areActivitiesEnabled,
                  session.activityState == .active, session.content.state.control == control,
                  let updated, updated.duration(to: .now) < .seconds(3) else { return }
        }
        let requested: ContinuousClock.Instant = .now
        var fields = ["id": UUID().uuidString, "action": control.action, "token": control.token]
        switch control.action {
        case "prepare":
            guard preparation == nil else { return }
            awaitingPreparation = [:]
            fields["kg"] = control.value
        case "confirm":
            guard let grant = preparation, grant.valid, grant.confirmation == control.token,
                  grant.source.token != control.token, grant.source.value == control.value else { return }
            preparation = nil
            fields["kg"] = control.value
        case "save":
            fields["reps"] = control.value
            fields["rir"] = ""
        case "skip", "stop":
            break
        default:
            return
        }
        request.accepted = P1WatchBridge.shared.submitLive(fields)
        let received = awaitingPreparation
        awaitingPreparation = nil
        if request.accepted, control.action == "prepare", let received {
            preparation = Preparation(source: control, requested: requested)
            if !received.isEmpty {
                self.control = choice(received)
                render()
            }
        }
        if request.accepted && control.action != "stop" && self.control == control {
            self.control = nil
        }
    }

    private func render() {
        guard let base else { return }
        let snapshot = Snapshot(exercise: base.exercise, target: base.target,
                                restUntil: base.restUntil, control: control)
        guard last != snapshot else { return }
        last = snapshot
        enqueue { [weak self] in
            guard let self, self.last == snapshot else { return }
            let content = ActivityContent(
                state: snapshot,
                staleDate: (snapshot.restUntil ?? Date.now).addingTimeInterval(300)
            )
            if let session = self.session {
                // Respect a dismissal instead of relaunching during the same workout.
                if session.activityState == .active || session.activityState == .stale {
                    await session.update(content)
                }
            } else {
                self.session = try? Session.request(
                    attributes: P1ActivityAttributes(), content: content, pushType: nil
                )
                if self.session == nil { self.last = nil }
            }
        }
    }

    @objc private func close() {
        preparation = nil
        awaitingPreparation = nil
        control = nil
        updated = nil
        base = nil
        last = nil
        enqueue { [weak self] in
            guard let self else { return }
            let current = self.session
            self.session = nil
            if let current { await current.end(nil, dismissalPolicy: .immediate) }
            for previous in Session.activities where previous.id != current?.id {
                await previous.end(nil, dismissalPolicy: .immediate)
            }
        }
    }

    // Serialize even across suspension points. Handoff must end the previous
    // athlete's activity before a new snapshot can be published.
    private func enqueue(_ action: @escaping @MainActor () async -> Void) {
        let previous = pending
        pending = Task { @MainActor in
            await previous?.value
            await action()
        }
    }
}
