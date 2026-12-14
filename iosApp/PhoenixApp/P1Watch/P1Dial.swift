import SwiftUI

/// One stable geometry for setup, effort and recovery. The clock remains watchOS's.
struct P1Dial: View {
    enum Action {
        case button(String, String), start(Int), stop, skip, hint(String)
    }
    struct Crown {
        let value: Double
        let range: ClosedRange<Int>
        let forMode: Bool
        let change: (Double) -> Void

        fileprivate var detent: Double {
            let lower = Double(range.lowerBound)
            guard value.isFinite else { return lower }
            return min(Double(range.upperBound), max(lower, value.rounded()))
        }
    }

    let series: String
    let title: String
    let value: String
    var suffix = ""
    let detail: String
    var unit = ""
    var exercise = ""
    var goal: Int?
    var fraction: Double?
    let action: Action
    var version = 0
    var menu: (() -> Void)?
    var mode: (() -> Void)?
    var weight: (() -> Void)?
    var crown: Crown?
    let perform: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var opaque
    @ScaledMetric(relativeTo: .body) private var bodySize: CGFloat = 18

    private var accent: Color {
        switch action {
        case .skip: return .cyan
        case .start, .stop: return .green
        default: return .orange
        }
    }

    private var symbol: String {
        switch action {
        case .skip: return "timer"
        case .stop: return "figure.strengthtraining.traditional"
        default: return "dumbbell.fill"
        }
    }

    var body: some View {
        GeometryReader { proxy in
            let w = proxy.size.width
            let h = proxy.size.height
            let inset = w * 0.073
            let type = min(w * 0.104, max(w * 0.081, bodySize))
            let playSize = max(48, min(w * 0.28, h * 0.23))
            let gap = max(6, w * 0.04)
            let contentWidth = w - 2 * inset
            let top = max(38, h * 0.17)
            let titleHeight = max(40, h * 0.175)
            let bottom = max(10, h * 0.06)
            let middle = h - top - titleHeight - playSize - bottom

            VStack(alignment: .leading, spacing: 0) {
                seriesLabel
                    .font(.system(size: type * 0.86, weight: .semibold, design: .rounded))
                    .foregroundStyle(accent)
                    .padding(.leading, w * 0.035)
                    .padding(.top, h * 0.052)
                    .frame(width: w * 0.54, height: top, alignment: .leading)
                titleLabel
                    .font(.system(size: type * 1.16, weight: .semibold, design: .rounded))
                    .frame(width: contentWidth, height: titleHeight, alignment: .leading)
                reading(width: contentWidth, height: middle, type: type)
                    .frame(width: contentWidth, height: middle, alignment: .leading)
                actions(size: playSize, gap: gap, width: contentWidth)
                    .font(.system(size: type, weight: .semibold, design: .rounded))
                    .frame(width: contentWidth, height: playSize, alignment: .leading)
            }
            .fontDesign(.rounded)
            .lineLimit(1)
            .minimumScaleFactor(0.72)
            .multilineTextAlignment(.leading)
            .padding(.horizontal, inset)
            .frame(width: w, height: h, alignment: .topLeading)
            .background {
                Color.black
                if !opaque {
                    RadialGradient(colors: [accent.opacity(0.20), .clear],
                                   center: .bottomTrailing, startRadius: 0, endRadius: w * 0.88)
                }
            }
        }
        .ignoresSafeArea()
    }

    @ViewBuilder private var seriesLabel: some View {
        let label = HStack(spacing: 4) {
            Image(systemName: symbol).imageScale(.small)
            Text(verbatim: series).monospacedDigit()
            if menu != nil { Image(systemName: "chevron.down").imageScale(.small) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        if let menu {
            Button(action: menu) { label }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(verbatim: series))
                .accessibilityHint("Opzioni di allenamento")
        } else {
            label.accessibilityElement(children: .ignore).accessibilityLabel(Text(verbatim: series))
        }
    }

    @ViewBuilder private var titleLabel: some View {
        if let mode {
            let editing = crown?.forMode == true
            Button(action: mode) {
                HStack(spacing: 7) {
                    Text(verbatim: title)
                        .foregroundStyle(editing ? Color.orange : .primary)
                    Image(systemName: editing ? "digitalcrown.horizontal.arrow.clockwise" : "chevron.up.chevron.down")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(editing ? Color.orange : .secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Modalità, " + title)
            .accessibilityHint(editing ? "Tocca per regolare il peso" : "Tocca e ruota la Digital Crown per scegliere la modalità")
        } else {
            Text(verbatim: title).lineLimit(2)
        }
    }

    private func reading(width: CGFloat, height: CGFloat, type: CGFloat) -> some View {
        let editing = crown?.forMode == true
        let size = min(width * (value.contains(":") ? 0.34 : 0.40), height * 0.74)
        let number = HStack(alignment: .lastTextBaseline, spacing: 4) {
            Text(verbatim: value)
                .font(.system(size: size, weight: .bold, design: .rounded))
                .monospacedDigit().tracking(-size * 0.045)
                .foregroundStyle(value.contains(":") ? accent : .primary)
                .contentTransition(reduceMotion ? .identity : .numericText())
                .animation(reduceMotion ? nil : .snappy(duration: 0.18), value: value)
                .lineLimit(1)
                .minimumScaleFactor(0.48)
            if !suffix.isEmpty {
                Text(verbatim: suffix)
                    .font(.system(size: size * 0.48, weight: .semibold, design: .rounded))
                    .monospacedDigit().foregroundStyle(.secondary)
            }
            if !unit.isEmpty {
                Text(verbatim: unit)
                    .font(.system(size: type * 0.95, weight: .medium, design: .rounded))
                    .foregroundStyle(.secondary).lineLimit(2)
                    .layoutPriority(1)
                    .minimumScaleFactor(0.75)
            }
            if let crown, !crown.forMode {
                Spacer(minLength: 0)
                Image(systemName: "digitalcrown.horizontal.arrow.clockwise")
                    .font(.footnote).foregroundStyle(accent)
                    .accessibilityHidden(true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)

        return VStack(alignment: .leading, spacing: 0) {
            if let crown {
                number.p1Crown(crown, version: version, onTap: weight)
                    .accessibilityLabel(editing ? "Modalità" : "Chilogrammi per cavo")
                    .accessibilityValue(Text(verbatim: editing ? title : value))
                    .accessibilityHint(Text(verbatim: editing ? "Ruota per scegliere la modalità" :
                        (weight == nil ? "Ruota per cambiare il peso" : "Ruota per cambiare il peso. Tocca per preparare il tasto Azione")))
            } else { number }
            if !detail.isEmpty {
                Text(verbatim: detail)
                    .font(.system(size: type * 0.91, weight: .medium, design: .rounded))
                    .foregroundStyle(unit.isEmpty ? Color.secondary : accent)
                    .lineLimit(1)
                    .minimumScaleFactor(0.72)
                    .layoutPriority(1)
            }
            if case .stop = action, let fraction, fraction.isFinite {
                Capsule()
                    .fill(accent.opacity(0.22))
                    .overlay(alignment: .leading) {
                        Capsule().fill(accent)
                            .frame(width: width * CGFloat(min(1, max(0, fraction))))
                    }
                    .frame(height: 4)
                    .padding(.top, 4)
                    .accessibilityHidden(true)
            }
        }
        .padding(.bottom, height * 0.09)
    }

    // A follow-up tap on Connect, Apply, Done or Skip must never hit Play.
    // Reserve the trailing circle exclusively for Start. Stop stays full width.
    @ViewBuilder private func actions(size: CGFloat, gap: CGFloat, width: CGFloat) -> some View {
        let leading = width - size - gap
        switch action {
        case .start(let kg):
            HStack(spacing: gap) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: exercise).lineLimit(2).minimumScaleFactor(0.75)
                    if let goal {
                        Text("\(goal) rip.").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .frame(width: leading, alignment: .leading)
                Button(action: perform) {
                    Image(systemName: "play.fill")
                        .font(.system(size: size * 0.42, weight: .bold))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .buttonBorderShape(.circle)
                .p1Control(tint: .green)
                .frame(width: size, height: size)
                .accessibilityLabel(Text(verbatim: "Avvia a \(kg) kg per cavo, \(title)"))
                .accessibilityHint("Attiva la resistenza della P1 Max")
                .id(version)
            }
        case .stop:
            Button(action: perform) {
                Label("Stop", systemImage: "stop.fill")
                    .font(.title3.bold())
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .p1Control(tint: .red)
            .frame(width: width, height: max(44, size * 0.88))
            .accessibilityLabel("Stop")
        case .skip:
            HStack(spacing: gap) {
                control("Salta", "forward.end.fill", width: leading, size: size)
                if let fraction, fraction.isFinite {
                    Gauge(value: min(1, max(0, fraction))) {
                        Image(systemName: "timer")
                    }.gaugeStyle(.accessoryCircularCapacity)
                        .tint(accent)
                        .frame(width: size, height: size)
                        .accessibilityHidden(true)
                        .allowsHitTesting(false)
                }
            }
        case .button(let title, let symbol):
            if unit.isEmpty {
                control(title, symbol, width: width, size: size)
            } else {
                HStack(spacing: gap) {
                    control(title, symbol, width: leading, size: size)
                    Image(systemName: "play.fill")
                        .font(.title3)
                        .foregroundStyle(.tertiary)
                        .frame(width: size, height: size)
                        .accessibilityHidden(true)
                        .allowsHitTesting(false)
                }
            }
        case .hint(let text):
            Text(verbatim: text).foregroundStyle(.orange).lineLimit(2)
        }
    }

    private func control(_ title: String, _ symbol: String, width: CGFloat, size: CGFloat) -> some View {
        Button(action: perform) {
            HStack(spacing: 5) {
                Image(systemName: symbol).imageScale(.small).accessibilityHidden(true)
                Text(verbatim: title)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .p1Control()
        .frame(width: width, height: max(44, size * 0.88))
        .accessibilityLabel(Text(verbatim: title))
    }
}

private extension View {
    @ViewBuilder func p1Control(tint: Color? = nil) -> some View {
        if #available(watchOS 26.0, *) {
            if let tint { self.buttonStyle(.glassProminent).tint(tint) }
            else { self.buttonStyle(.glass) }
        } else {
            if let tint { self.buttonStyle(.borderedProminent).tint(tint) }
            else { self.buttonStyle(.bordered) }
        }
    }
}

// The Crown needs a live writable binding while watchOS is delivering detents.
// Keep it on the focused view; SwiftUI may reuse that view for many telemetry
// updates. Only a context switch should reset the detents and input focus.
private struct P1CrownContext: Hashable {
    let version: Int
    let forMode: Bool
    let range: ClosedRange<Int>
}

extension View {
    func p1Crown(_ input: P1Dial.Crown, version: Int = 0, frozen: Bool = false,
                 onTap: (() -> Void)? = nil) -> some View {
        modifier(P1CrownInput(input: input, frozen: frozen, onTap: onTap))
            .id(P1CrownContext(version: version, forMode: input.forMode, range: input.range))
    }
}

private struct P1CrownInput: ViewModifier {
    let input: P1Dial.Crown
    let frozen: Bool
    let onTap: (() -> Void)?
    @State private var detent: Double
    @FocusState private var focused: Bool
    @Environment(\.scenePhase) private var phase

    init(input: P1Dial.Crown, frozen: Bool, onTap: (() -> Void)?) {
        self.input = input
        self.frozen = frozen
        self.onTap = onTap
        _detent = State(initialValue: input.detent)
    }

    func body(content: Content) -> some View {
        content
            .focusable()
            .focused($focused)
            .digitalCrownRotation(detent: $detent, from: Double(input.range.lowerBound),
                                  through: Double(input.range.upperBound), by: 1,
                                  sensitivity: input.forMode ? .medium : .high,
                                  isContinuous: false, isHapticFeedbackEnabled: true)
            .defaultFocus($focused, true)
            .task(id: phase) {
                guard phase == .active else {
                    focused = false
                    return
                }
                // The view can appear after the window has already assigned
                // initial focus, e.g. on connection or sheet dismissal.
                await Task.yield()
                if !Task.isCancelled { focused = true }
            }
            .onTapGesture {
                guard phase == .active, !frozen else { return }
                focused = true
                onTap?()
            }
            .onChange(of: input.detent) { previous, value in
                // A fast turn can already be one tick ahead of the parent.
                if detent == previous { detent = value }
            }
            .onChange(of: detent) { _, value in
                guard value != input.detent else { return }
                guard phase == .active, !frozen, value.isFinite,
                      Double(input.range.lowerBound) <= value,
                      value <= Double(input.range.upperBound) else {
                    detent = input.detent
                    return
                }
                input.change(value)
            }
            .accessibilityAdjustableAction { direction in
                guard phase == .active, !frozen else { return }
                let next = Int(detent) + (direction == .increment ? 1 : -1)
                if input.range.contains(next) { detent = Double(next) }
            }
    }
}
