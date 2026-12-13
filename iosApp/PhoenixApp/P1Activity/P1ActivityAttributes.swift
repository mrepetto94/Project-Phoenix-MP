import ActivityKit
import AppIntents
import Foundation

// The single action is a projection of the current phone screen. It contains
// no stable profile identifier, API token, setup notes or Bluetooth payload.
@available(iOS 18.0, *)
nonisolated struct P1ActivityAttributes: ActivityAttributes {
    struct Control: Codable, Hashable {
        let action: String
        let token: String
        let value: String

        var label: String {
            switch action {
            case "prepare": return "Prepara \(value) kg"
            case "confirm": return "Avvia \(value) kg"
            case "stop": return "Stop"
            case "save": return "Salva \(value)"
            case "skip": return "Salta recupero"
            default: return ""
            }
        }
    }

    struct ContentState: Codable, Hashable {
        let exercise: String
        let target: String
        let restUntil: Date?
        let control: Control?
    }
}

// Both targets compile the intent. Only the live phone process has a listener.
// No Siri/Shortcuts surface and no foreground launch on a stale interaction.
@available(iOS 18.0, *)
nonisolated struct P1ActivityIntent: LiveActivityIntent {
    static var title: LocalizedStringResource { "Serie P1" }
    static var isDiscoverable: Bool { false }
    static var openAppWhenRun: Bool { false }

    @Parameter(title: "Azione") var action: String
    @Parameter(title: "Attività") var activityID: String
    @Parameter(title: "Revisione") var revision: String
    @Parameter(title: "Valore") var value: String

    init() {}

    init(_ control: P1ActivityAttributes.Control, activityID: String) {
        self.activityID = activityID
        action = control.action
        revision = control.token
        value = control.value
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        let request = P1ActivityRequest()
        NotificationCenter.default.post(
            name: .init("P1LiveActivity.action"), object: request,
            userInfo: ["activityID": activityID, "action": action, "token": revision, "value": value]
        )
        guard request.accepted else {
            throw NSError(domain: "P1Activity", code: 1, userInfo: [
                NSLocalizedDescriptionKey: "Controlla la serie su iPhone."
            ])
        }
        return .result()
    }
}

@available(iOS 18.0, *)
@MainActor
final class P1ActivityRequest: NSObject {
    var accepted = false
}
