import UIKit
import shared

/// Only build the system material on iOS 26. Earlier systems and the increased
/// contrast / reduced transparency settings retain the solid shared controls.
@available(iOS 26.0, *)
final class GlassRenderer: NSObject, AppleGlassRenderer {
    func makeBar() -> UIView { ControlBar() }

    func render(view: UIView, controls: GlassControls?) {
        (view as? ControlBar)?.apply(controls)
    }
}

private extension UIColor {
    convenience init(packed: Int32) {
        let bits = UInt32(bitPattern: packed)
        self.init(red: CGFloat((bits >> 16) & 255) / 255,
                  green: CGFloat((bits >> 8) & 255) / 255,
                  blue: CGFloat(bits & 255) / 255,
                  alpha: CGFloat(bits >> 24) / 255)
    }
}

/// Keep the entire control in one optical layer. The selection uses a tinted
/// plane inside that layer. Its animation never moves any of the hit targets.
@available(iOS 26.0, *)
private final class ControlBar: UIView {
    private static let symbols = [
        "chart.bar.fill", "sparkles", "house.fill", "person.fill", "gearshape.fill"
    ]
    private let material = UIVisualEffectView()
    private let selection = UIView()
    private let badge = UIView()
    private var buttons: [UIButton] = []
    private var model: GlassControls?
    private let profile = 3
    private var lastSelection: Int?
    private var lastWidth: CGFloat = 0
    private var titleSize: CGFloat = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        isAccessibilityElement = false
        backgroundColor = .clear
        addSubview(material)
        selection.isUserInteractionEnabled = false
        material.contentView.addSubview(selection)
        badge.isUserInteractionEnabled = false
        badge.layer.cornerRadius = 4
        badge.isHidden = true
        material.contentView.addSubview(badge)
    }

    required init?(coder: NSCoder) { fatalError("Created by the Compose host") }

    func apply(_ next: GlassControls?) {
        // Dropping the model on release breaks the callback chain to the stack.
        let previous = model
        model = next
        guard let next else { return }
        let dock = next.connectionSymbol.isEmpty
        let expected = dock ? Self.symbols.count : 1
        guard next.labels.count == expected, next.spokenLabels.count == expected,
              buttons.isEmpty || buttons.count == expected else {
            isHidden = true
            return
        }
        isHidden = false
        overrideUserInterfaceStyle = next.dark ? .dark : .light
        if previous == nil || previous?.reduceMotion != next.reduceMotion {
            let glass = UIGlassEffect()
            glass.isInteractive = !next.reduceMotion
            material.effect = glass
        }
        if buttons.isEmpty {
            accessibilityTraits = dock ? .tabBar : []
            for index in next.labels.indices {
                let button = UIButton(type: .system)
                button.tag = index
                button.addTarget(self, action: #selector(tap(_:)), for: .touchUpInside)
                if dock && index == profile {
                    let hold = UILongPressGestureRecognizer(target: self, action: #selector(held(_:)))
                    hold.cancelsTouchesInView = true
                    button.addGestureRecognizer(hold)
                }
                buttons.append(button)
                material.contentView.addSubview(button)
            }
        }
        let accent = UIColor(packed: next.accentArgb)
        selection.backgroundColor = accent.withAlphaComponent(next.dark ? 0.21 : 0.12)
        badge.backgroundColor = UIColor(packed: next.badgeArgb)
        badge.isHidden = !dock || next.badgeArgb == 0
        for (index, button) in buttons.enumerated() {
            let selected = index == Int(next.selectedIndex)
            button.accessibilityLabel = next.spokenLabels[index]
            button.accessibilityTraits = dock && selected ? [.button, .selected] : .button
            if dock && index == profile {
                button.accessibilityCustomActions = [
                    UIAccessibilityCustomAction(name: next.profileActionLabel) { [weak self] _ in
                        self?.model?.showProfiles()
                        return true
                    }
                ]
            }
            var config = UIButton.Configuration.plain()
            config.contentInsets = .zero
            config.baseForegroundColor = selected ? accent : .label
            config.image = UIImage(systemName: dock ? Self.symbols[index] : next.connectionSymbol)
            config.preferredSymbolConfigurationForImage = UIImage.SymbolConfiguration(
                pointSize: dock ? 19 : 18, weight: selected ? .semibold : .medium
            )
            config.imagePlacement = .top
            config.imagePadding = 3
            button.configuration = config
        }
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard let model, !buttons.isEmpty else { return }
        let dock = model.connectionSymbol.isEmpty
        material.frame = bounds.insetBy(dx: 2, dy: 2)
        let row = material.bounds.insetBy(dx: dock ? 5 : 0, dy: dock ? 4 : 0)
        let width = row.width / CGFloat(buttons.count)
        let rtl = effectiveUserInterfaceLayoutDirection == .rightToLeft
        let font = UIFontMetrics(forTextStyle: .caption2)
            .scaledFont(for: .systemFont(ofSize: 11, weight: .semibold), maximumPointSize: 13)
        let showTitles = dock && !model.compact && model.labels.allSatisfy {
            ($0 as NSString).size(withAttributes: [.font: font]).width <= width - 4
        }
        for (index, button) in buttons.enumerated() {
            let x = row.minX + CGFloat(rtl ? buttons.count - 1 - index : index) * width
            button.frame = CGRect(x: x, y: row.minY, width: width, height: row.height)
            let title = showTitles ? model.labels[index] : nil
            if button.configuration?.title != title || (showTitles && titleSize != font.pointSize) {
                var config = button.configuration
                config?.title = title
                config?.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { attributes in
                    var result = attributes
                    result.font = font
                    return result
                }
                button.configuration = config
            }
            if index == profile {
                badge.frame = CGRect(x: button.frame.midX + 9, y: button.frame.midY - 18, width: 8, height: 8)
                material.contentView.bringSubviewToFront(badge)
            }
        }
        titleSize = font.pointSize
        let index = Int(model.selectedIndex)
        selection.isHidden = !dock || !buttons.indices.contains(index)
        guard !selection.isHidden else { return }
        let target = buttons[index].frame
        selection.layer.cornerRadius = target.height / 2
        if let lastSelection, lastSelection != index, lastWidth == width, !model.reduceMotion {
            UIView.animate(withDuration: 0.32, delay: 0, usingSpringWithDamping: 0.86,
                           initialSpringVelocity: 0, options: [.beginFromCurrentState, .allowUserInteraction]) {
                self.selection.frame = target
            }
        } else if selection.frame != target {
            selection.frame = target
        }
        lastWidth = width
        lastSelection = index
    }

    @objc private func tap(_ button: UIButton) {
        model?.activate(index: Int32(button.tag))
    }

    @objc private func held(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began { model?.showProfiles() }
    }
}
