import ActivityKit
import Foundation

// Shared by the iPhone host and its WidgetKit extension. Neither profile IDs
// nor personal notes, credentials, measured reps or control commands cross here.
@available(iOS 18.0, *)
nonisolated struct P1ActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        let exercise: String
        let target: String
        let restUntil: Date?
    }
}
