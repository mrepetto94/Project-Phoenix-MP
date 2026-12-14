import ClockKit
import WatchKit

/// A static launcher in the Watch app's own signed target. The face needs no
/// network, workout data, Bluetooth, or access to the start/stop App Intent.
final class P1Launcher: NSObject, CLKComplicationDataSource {
    func getComplicationDescriptors(handler: @escaping ([CLKComplicationDescriptor]) -> Void) {
        handler([CLKComplicationDescriptor(identifier: "open-p1", displayName: "P1 Max",
                                           supportedFamilies: [.graphicCorner, .graphicCircular])])
    }

    func getCurrentTimelineEntry(for complication: CLKComplication,
                                 withHandler handler: @escaping (CLKComplicationTimelineEntry?) -> Void) {
        handler(icon(for: complication.family).map {
            CLKComplicationTimelineEntry(date: Date(), complicationTemplate: $0)
        })
    }

    func getLocalizableSampleTemplate(for complication: CLKComplication,
                                      withHandler handler: @escaping (CLKComplicationTemplate?) -> Void) {
        handler(icon(for: complication.family))
    }

    private func icon(for family: CLKComplicationFamily) -> CLKComplicationTemplate? {
        guard let glyph = UIImage(systemName: "dumbbell.fill") else { return nil }
        let monochrome = CLKImageProvider(onePieceImage: glyph)
        let image = CLKFullColorImageProvider(fullColorImage: glyph, tintedImageProvider: monochrome)
        image.accessibilityLabel = "Apri P1 Max"
        switch family {
        case .graphicCorner:
            return CLKComplicationTemplateGraphicCornerCircularImage(imageProvider: image)
        case .graphicCircular:
            return CLKComplicationTemplateGraphicCircularImage(imageProvider: image)
        default:
            return nil
        }
    }
}
