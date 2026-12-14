import XCTest

final class CrownUITests: XCTestCase {
    @MainActor func testSingleTapSet() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-workout"]
        app.launch()
        func button(_ prefix: String) -> XCUIElement {
            let item = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 8), prefix)
            XCTAssertTrue(item.isHittable, prefix)
            return item
        }
        func capture(_ name: String) {
            let image = XCTAttachment(screenshot: app.screenshot())
            image.name = name
            image.lifetime = .keepAlways
            add(image)
        }
        let apply = button("Imposta")
        let applyRect = apply.frame
        capture("Imposta")
        apply.tap()
        let start = button("Avvia")
        let playRect = start.frame
        XCTAssertGreaterThanOrEqual(playRect.width, 44)
        XCTAssertGreaterThanOrEqual(playRect.height, 44)
        XCTAssertFalse(playRect.intersects(applyRect))
        capture("Avvia")
        start.tap()
        let stop = button("Stop")
        XCTAssertGreaterThanOrEqual(stop.frame.height, 44)
        capture("Stop")
        stop.tap()
        let skip = button("Salta")
        XCTAssertFalse(playRect.intersects(skip.frame))
        capture("Recupero")
        skip.tap()
        XCTAssertTrue(button("Avvia").exists)
        XCTAssertFalse(app.buttons["Stop"].exists)
    }

    @MainActor func testCrown() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        func visible(_ label: String) -> Bool {
            app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch.waitForExistence(timeout: 8)
        }
        func current(_ prefix: String) -> String {
            let field = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 5))
            return field.label
        }
        func turn(_ prefix: String) {
            let before = current(prefix)
            let wheel = XCUIDevice.shared
            wheel.rotateDigitalCrown(delta: 0.25)
            if current(prefix) == before { wheel.rotateDigitalCrown(delta: -0.25) }
            let after = current(prefix)
            print("P1 CROWN \(before) -> \(after)")
            XCTAssertNotEqual(before, after)
        }
        XCTAssertTrue(visible("Peso 8"))
        turn("Peso ")
        let saved = current("Peso ")
        app.buttons["Modalità, Standard"].firstMatch.tap()
        XCTAssertTrue(visible("Scelta Standard"))
        turn("Scelta ")
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Modalità,'")).firstMatch.tap()
        XCTAssertTrue(visible(saved))
        turn("Peso ")
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Serie 1'")).firstMatch.tap()
        let close = app.buttons["Chiudi"].firstMatch
        XCTAssertTrue(close.waitForExistence(timeout: 8))
        close.tap()
        turn("Peso ")
    }
}
