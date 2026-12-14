import SwiftUI

/// One stable geometry for setup, effort and recovery. The clock remains watchOS's.
struct P1Dial: View {
    enum Action {
        case button(String, String), hold(Int), stop, skip, hint(String)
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
    var fraction: Double?
    let action: Action
    var version = 0
    var menu: (() -> Void)?
    var mode: (() -> Void)?
    var weight: (() -> Void)?
    var crown: Crown?
    var pressing: Binding<Bool> = .constant(false)
    let perform: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .callout) private var labelSize: CGFloat = 16
    private static let orange = Color(red: 1, green: 0.61, blue: 0.17)
    private static let ready = Color(red: 0.25, green: 0.94, blue: 0.52)
    private static let stopRed = Color(red: 0.81, green: 0.08, blue: 0.14)
    private static let rest = Color(red: 0.41, green: 0.83, blue: 1)
    private static let holdDuration = 1.2

    private var metricColor: Color {
        if let crown { return crown.forMode ? .white : Self.orange }
        if case .skip = action { return Self.rest }
        return .white
    }

    var body: some View {
        GeometryReader { proxy in
            let w = proxy.size.width
            let h = proxy.size.height
            let type = min(w * 0.092, max(w * 0.076, labelSize))
            // Reserve the upper-right corner for the system clock. Independently
            // sized rows keep the two tap regions clear of the Crown field.
            ZStack {
                Color.black
                seriesLabel
                    .font(.system(size: type * 0.91, weight: .semibold, design: .rounded))
                    .foregroundStyle(Self.orange)
                    .frame(width: w * 0.54, height: h * 0.16)
                    .position(x: w * 0.37, y: h * 0.092)
                titleLabel
                    .font(.system(size: type * 1.16, weight: .semibold, design: .rounded))
                    .foregroundStyle(crown?.forMode == true ? Self.orange : .white)
                    .frame(width: w * 0.91, height: h * 0.16)
                    .position(x: w / 2, y: h * 0.252)
                metric(width: w, height: h)
                    .position(x: w / 2, y: h * 0.464)
                Text(verbatim: detail)
                    .font(.system(size: type, weight: .medium, design: .rounded))
                    .foregroundStyle(.white.opacity(0.9))
                    .minimumScaleFactor(0.79)
                    .frame(width: w * 0.91, height: h * 0.10)
                    .position(x: w / 2, y: h * 0.649)
                if let fraction, fraction.isFinite, crown == nil {
                    progress(fraction)
                        .frame(width: w * 0.62, height: max(2, h * 0.012))
                        .position(x: w / 2, y: h * 0.716)
                        .accessibilityHidden(true)
                        .allowsHitTesting(false)
                }
                footer
                    .font(.system(size: type, weight: .bold, design: .rounded))
                    .frame(width: w * 0.88, height: max(44, h * 0.205))
                    .position(x: w / 2, y: h * 0.85)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.72)
        }
        .ignoresSafeArea()
    }

    @ViewBuilder private var seriesLabel: some View {
        if let menu {
            Button(action: menu) {
                HStack(spacing: 4) {
                    Text(verbatim: series)
                    Image(systemName: "chevron.down")
                        .imageScale(.small).accessibilityHidden(true)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(verbatim: series))
            .accessibilityHint("Opzioni di allenamento")
        } else {
            Text(verbatim: series).frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private var titleLabel: some View {
        if let mode {
            Button(action: mode) {
                HStack(spacing: 6) {
                    Text(verbatim: title)
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(Self.orange)
                        .accessibilityHidden(true)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Modalità, " + title)
            .accessibilityHint("Tocca e ruota la Digital Crown per scegliere la modalità")
        } else {
            Text(verbatim: title)
                .lineLimit(2)
                .multilineTextAlignment(.center)
        }
    }

    private func metric(width: CGFloat, height: CGFloat) -> some View {
        // Measure by visible numerals. The font's full line includes generous
        // ascender/descender space that previously shrank even a single digit.
        let size = min(width * (value.contains(":") ? 0.31 : 0.38), height * 0.313)
        let text = HStack(alignment: .lastTextBaseline, spacing: 3) {
            Text(verbatim: value)
                .font(.system(size: size, weight: .bold, design: .rounded))
                .monospacedDigit().tracking(-size * 0.04)
                .foregroundStyle(metricColor)
                .minimumScaleFactor(0.52)
            if !suffix.isEmpty {
                Text(verbatim: suffix)
                    .font(.system(size: width * 0.137, weight: .semibold, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(.white.opacity(0.72))
                    .layoutPriority(1)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(width: width * 0.92, height: height * 0.264)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)

        return Group {
            if let crown {
                text.p1Crown(crown, version: version, frozen: pressing.wrappedValue, onTap: weight)
                    .accessibilityLabel(crown.forMode ? "Modalità" : "Chilogrammi per cavo")
                    .accessibilityValue(Text(verbatim: crown.forMode ? title : value))
                    .accessibilityHint(Text(verbatim: crown.forMode ? "Ruota per scegliere la modalità" :
                        (weight == nil ? "Ruota per cambiare il peso" : "Tocca per preparare il tasto Azione")))
            } else if let weight {
                text.onTapGesture { if !pressing.wrappedValue { weight() } }
            } else { text }
        }
    }

    // A single quiet track for reps or remaining rest. Weight has no goal.
    private func progress(_ fraction: Double) -> some View {
        let color: Color
        if case .skip = action { color = Self.rest } else { color = Self.ready }
        return GeometryReader { proxy in
            Capsule().fill(.white.opacity(0.2))
                .overlay(alignment: .leading) {
                    Capsule().fill(color)
                        .frame(width: proxy.size.width * CGFloat(min(1, max(0, fraction))))
                }
        }
    }

    @ViewBuilder private var footer: some View {
        switch action {
        case .hint(let title):
            Text(verbatim: title).foregroundStyle(Self.orange)
        case .stop:
            Button(action: perform) {
                label("Stop", "stop.fill")
                    .font(.system(.title3, design: .rounded, weight: .bold))
                    .foregroundStyle(.white)
                    .background(Self.stopRed, in: Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Stop")
        case .skip:
            Button(action: perform) {
                label("Salta", "forward.end.fill").foregroundStyle(.white)
                    .background(.white.opacity(0.15), in: Capsule())
            }.buttonStyle(.plain)
        case .button(let title, let symbol):
            Button(action: perform) {
                label(title, symbol).foregroundStyle(Self.orange)
                    .background(Self.orange.opacity(0.18), in: Capsule())
            }.buttonStyle(.plain)
        case .hold(let kg):
            label("Tieni per avviare", "play.fill")
                .foregroundStyle(.black)
                .background(Self.ready, in: Capsule())
                .overlay(alignment: .bottom) {
                    Capsule().fill(.black.opacity(0.7))
                        .frame(height: 3)
                        .scaleEffect(x: pressing.wrappedValue ? 1 : 0, anchor: .leading)
                        .padding(.horizontal, 24)
                        .padding(.bottom, 6)
                        .animation(pressing.wrappedValue && !reduceMotion
                                   ? .linear(duration: Self.holdDuration) : nil,
                                   value: pressing.wrappedValue)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel(Text(verbatim: "Tieni per avviare a \(kg) kg per cavo"))
                .onLongPressGesture(minimumDuration: Self.holdDuration, maximumDistance: 16,
                                    perform: perform, onPressingChanged: { pressing.wrappedValue = $0 })
                .id(version)
        }
    }

    private func label(_ text: String, _ symbol: String) -> some View {
        HStack(spacing: 6) {
            Image(systemName: symbol).imageScale(.small).accessibilityHidden(true)
            Text(verbatim: text)
        }
        .padding(.horizontal, 10)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Capsule())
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
