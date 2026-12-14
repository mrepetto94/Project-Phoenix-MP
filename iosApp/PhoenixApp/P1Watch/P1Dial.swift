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
    @FocusState private var focused: Bool
    private static let orange = Color(red: 1, green: 0.58, blue: 0.16)
    private var accent: Color { Self.orange }

    var body: some View {
        GeometryReader { proxy in
            let w = proxy.size.width
            let h = proxy.size.height
            ZStack {
                Color.black
                if let fraction { scale(fraction).allowsHitTesting(false).accessibilityHidden(true) }
                Group {
                    if let menu {
                        Button(action: menu) {
                            HStack(spacing: 3) {
                                Text(verbatim: series)
                                Image(systemName: "chevron.down").imageScale(.small)
                            }
                            .frame(maxWidth: .infinity, minHeight: 42, alignment: .leading)
                            .contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityHint("Opzioni di allenamento")
                    } else {
                        Text(verbatim: series).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .font(.system(size: w * 0.073, weight: .semibold, design: .rounded))
                .foregroundStyle(accent)
                .frame(width: w * 0.47).position(x: w * 0.348, y: h * 0.097)
                Group {
                    if let mode {
                        Button(action: mode) {
                            HStack(spacing: 4) {
                                Text(verbatim: title)
                                Image(systemName: "chevron.up.chevron.down").font(.footnote.weight(.semibold))
                            }
                            .frame(maxWidth: .infinity, minHeight: 40)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Modalità, " + title)
                        .accessibilityHint("Tocca e ruota la Digital Crown per scegliere la modalità")
                    } else { Text(verbatim: title) }
                }
                .font(.system(size: w * 0.102, weight: .semibold, design: .rounded))
                .foregroundStyle(crown?.forMode == true ? accent : .white)
                .frame(width: w * 0.74).position(x: w * 0.5, y: h * 0.239)
                metric(width: w, height: h).position(x: w * 0.5, y: h * 0.439)
                Text(verbatim: detail)
                    .font(.system(size: w * 0.078, weight: .medium, design: .rounded))
                    .foregroundStyle(.white)
                    .frame(width: w * 0.764).position(x: w * 0.5, y: h * 0.653)
                footer
                    .frame(width: w * 0.78, height: h * 0.187)
                    .id(version)
                    .position(x: w * 0.5, y: h * 0.84)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.65)
        }
        .ignoresSafeArea()
    }

    private func metric(width: CGFloat, height: CGFloat) -> some View {
        let text = HStack(alignment: .lastTextBaseline, spacing: 3) {
            Text(verbatim: value)
                .font(.system(size: width * (value.contains(":") ? 0.36 : 0.45),
                              weight: .bold, design: .rounded))
                .monospacedDigit().tracking(-width * 0.022)
                .foregroundStyle(crown?.forMode == true ? .white : accent)
            if !suffix.isEmpty {
                Text(verbatim: suffix)
                    .font(.system(size: width * 0.151, weight: .semibold, design: .rounded))
                    .foregroundStyle(.secondary)
            }
        }
        .frame(width: width * 0.755, height: height * 0.235)
        .contentShape(Rectangle())
        .onTapGesture { if !pressing.wrappedValue { weight?() } }
        .accessibilityElement(children: .combine)

        return Group {
            if let crown {
                text.focusable(true).focused($focused)
                    .digitalCrownRotation(Binding(get: { crown.value }, set: {
                        if !pressing.wrappedValue { crown.change($0) }
                    }), from: Double(crown.range.lowerBound), through: Double(crown.range.upperBound), by: 1,
                    sensitivity: crown.forMode ? .low : .medium, isContinuous: false, isHapticFeedbackEnabled: true)
                    .task(id: crown.forMode) {
                        await Task.yield()
                        if !Task.isCancelled { focused = true }
                    }
                    .accessibilityLabel(crown.forMode ? "Modalità" : "Chilogrammi per cavo")
                    .accessibilityValue(Text(verbatim: crown.forMode ? title : value))
                    .accessibilityAdjustableAction { dir in
                        guard !pressing.wrappedValue else { return }
                        let next = Int(crown.value.rounded()) + (dir == .increment ? 1 : -1)
                        if crown.range.contains(next) { crown.change(Double(next)) }
                    }
            } else { text }
        }
    }

    private func scale(_ progress: Double) -> some View {
        Canvas { context, sz in
            let unit = sz.width / 410
            for side in 0...1 {
                for i in 0..<25 {
                    let a = (Double(i)/24 - 0.5) * Double.pi * 0.69
                    let inset = (18 + 29 * (1 - cos(a))) * unit
                    let n = side == 0 ? 24 - i : 25 + i
                    let major = n % 5 == 2
                    var pen = context
                    pen.translateBy(x: side == 0 ? inset : sz.width - inset, y: sz.height * (0.492 + 0.348 * sin(a)))
                    pen.scaleBy(x: side == 0 ? 1 : -1, y: 1)
                    pen.rotate(by: .degrees(-a * 22))
                    let r = CGRect(x: 0, y: 0, width: (major ? 20 : 11)*unit, height: (major ? 5.5 : 3.7)*unit)
                    let filled = Double(n) < (progress * 50).rounded()
                    pen.fill(Path(roundedRect: r, cornerRadius: unit * 2), with: .color(filled ? Self.orange : .white.opacity(0.23)))
                }
            }
        }
    }

    @ViewBuilder private var footer: some View {
        switch action {
        case .hint(let title):
            Text(verbatim: title).font(.headline).foregroundStyle(accent)
        case .stop:
            Button(action: perform) {
                label("Stop", "stop.fill").font(.title3.bold()).foregroundStyle(.white)
                    .background(surface(.red, intensity: 0.56))
            }.buttonStyle(.plain)
        case .skip:
            Button(action: perform) {
                label("Salta", "forward.end.fill").foregroundStyle(.white)
                    .background(surface(.white, intensity: 0.14))
            }.buttonStyle(.plain)
        case .button(let title, let symbol):
            Button(action: perform) {
                label(title, symbol).foregroundStyle(accent)
                    .background(surface(accent, intensity: 0.17))
            }.buttonStyle(.plain)
        case .hold(let kg):
            label("Tieni per avviare", "play.fill")
                .foregroundStyle(accent)
                .background {
                    surface(accent, intensity: 0.17)
                    Capsule().fill(accent.opacity(0.3))
                        .scaleEffect(x: pressing.wrappedValue ? 1 : 0, anchor: .leading)
                        .animation(pressing.wrappedValue && !reduceMotion ? .linear(duration: 1.2) : nil,
                                   value: pressing.wrappedValue)
                }
                .clipShape(Capsule())
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel("Tieni per avviare a \(kg) kg per cavo")
                .onLongPressGesture(minimumDuration: 1.2, maximumDistance: 16, perform: perform,
                                    onPressingChanged: { pressing.wrappedValue = $0 })
        }
    }

    private func label(_ text: String, _ symbol: String) -> some View {
        Label(text, systemImage: symbol)
            .font(.system(.callout, design: .rounded, weight: .semibold))
            .padding(.horizontal, 13)
            .frame(maxWidth: .infinity, maxHeight: .infinity).contentShape(Capsule())
    }

    private func surface(_ color: Color, intensity: Double) -> some View {
        Capsule().fill(color.opacity(intensity))
            .overlay(Capsule().strokeBorder(LinearGradient(colors: [color.opacity(0.72), color.opacity(0.1),
                color.opacity(0.32)], startPoint: .top, endPoint: .bottom), lineWidth: 1))
    }
}
