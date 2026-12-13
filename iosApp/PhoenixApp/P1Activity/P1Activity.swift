import ActivityKit
import AppIntents
import Foundation
import SwiftUI
import WidgetKit

/// The system draws a countdown from a single deadline, without polling the phone.
private struct RestTime: View {
    let end: Date?

    var body: some View {
        let start = Date.now
        if let end, end > start {
            Text(timerInterval: start...end, countsDown: true, showsHours: false)
                .monospacedDigit()
                .multilineTextAlignment(.trailing)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        } else {
            Image(systemName: "figure.strengthtraining.traditional")
        }
    }
}

private struct P1Glance: View {
    let context: ActivityViewContext<P1ActivityAttributes>
    @Environment(\.activityFamily) private var family

    var body: some View {
        let small = family == .small
        let control = context.state.control
        if context.isStale && control?.action != "stop" {
            Image(systemName: "iphone")
                .font(.headline)
                .frame(maxWidth: .infinity)
        } else {
            VStack(alignment: .leading, spacing: small ? 2 : 5) {
                HStack(spacing: 4) {
                    Text(verbatim: context.state.exercise)
                        .font(small ? .subheadline.bold() : .headline)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .privacySensitive()
                    Spacer(minLength: 0)
                    if context.state.restUntil != nil || control == nil {
                        RestTime(end: context.state.restUntil)
                            .font(small ? .headline : .title2.bold())
                            .foregroundStyle(.tint)
                            .frame(width: small ? 55 : 78, alignment: .trailing)
                    }
                }
                if !small || control == nil {
                    Text(verbatim: context.state.target)
                        .font(small ? .caption : .subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.72)
                        .privacySensitive()
                }
                if let control {
                    Button(intent: P1ActivityIntent(control, activityID: context.activityID)) {
                        Text(verbatim: control.label)
                            .font(small ? .caption.bold() : .headline)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity)
                            .privacySensitive()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(control.action == "stop" ? Color.red : Color.accentColor)
                    .controlSize(small ? .small : .regular)
                    .id(control)
                }
            }
            .padding(small ? 0 : 14)
        }
    }
}

@main
struct P1Activity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: P1ActivityAttributes.self) { context in
            P1Glance(context: context)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.center) {
                    P1Glance(context: context)
                }
            } compactLeading: {
                Image(systemName: "figure.strengthtraining.traditional")
            } compactTrailing: {
                if context.isStale {
                    Image(systemName: "iphone")
                } else if let end = context.state.restUntil {
                    RestTime(end: end).frame(width: 48)
                } else {
                    Text(verbatim: "P1")
                }
            } minimal: {
                Image(systemName: context.isStale ? "iphone" : "figure.strengthtraining.traditional")
            }
        }
        .supplementalActivityFamilies([.small])
    }
}
