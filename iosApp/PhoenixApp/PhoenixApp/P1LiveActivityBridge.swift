import ActivityKit
import Foundation

/// Only the P1 device build embeds this optional extension. Running the
/// standalone Phoenix target, disabling activities or removing the extension
/// when signing must not change the behaviour of the training session.
@available(iOS 18.0, *)
@MainActor
final class P1LiveActivityBridge: NSObject {
    static let shared = P1LiveActivityBridge()
    private typealias Snapshot = P1ActivityAttributes.ContentState
    private typealias Session = Activity<P1ActivityAttributes>

    private var session: Session?
    private var pending: Task<Void, Never>?
    private var last: Snapshot?

    func install() {
        guard let plugins = Bundle.main.builtInPlugInsURL,
              FileManager.default.fileExists(atPath: plugins.appendingPathComponent("P1Activity.appex").path)
        else { return }
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(receive(_:)), name: .init("P1LiveActivity.update"), object: nil)
        center.addObserver(self, selector: #selector(close), name: .init("P1LiveActivity.end"), object: nil)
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
        let snapshot = Snapshot(
            exercise: String(exercise.prefix(72)),
            target: String(target.prefix(96)),
            restUntil: date > .now ? date : nil
        )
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
