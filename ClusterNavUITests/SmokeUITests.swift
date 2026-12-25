import XCTest

/// One short end-to-end flow, run on its own by `scripts/test.sh smoke`: enter a
/// destination, check the pin that was understood, start a simulated ride, see a
/// turn, end the ride. It shares nothing with the larger suite.
@MainActor
final class SmokeUITests: XCTestCase {
    func testEnterDestinationCheckPinRideAndEnd() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()

        openCoordinates(in: app)
        let field = app.textFields["pasteField"]
        XCTAssertTrue(reveal(field, in: app, scrollArea: app.collectionViews.firstMatch))
        field.tap()
        if !app.keyboards.firstMatch.waitForExistence(timeout: 5) { field.tap() }
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10))
        field.typeText("12.9716, 77.5946")
        let use = app.buttons["usePastedButton"]
        XCTAssertTrue(reveal(use, in: app, scrollArea: app.collectionViews.firstMatch))
        use.tap()

        let pin = app.staticTexts["destinationCoordinate"]
        XCTAssertTrue(reveal(pin, in: app), "confirmation did not open")
        XCTAssertEqual(pin.label, "12.971600, 77.594600", "the proposed pin is not the entered destination")
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm, in: app))
        confirm.tap()

        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 5), "route preview did not open")
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].waitForExistence(timeout: 10), "no turn was shown")

        let stop = app.buttons["stopButton"]
        XCTAssertTrue(reveal(stop, in: app))
        stop.tap()
        let endDialog = app.alerts["End this ride?"]
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["End ride"].tap()
        XCTAssertTrue(reveal(app.textFields["searchField"], in: app, scrollArea: app.collectionViews.firstMatch,
                             up: false),
                      "ending the ride did not return to the picker")
    }

    private func openCoordinates(in app: XCUIApplication) {
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 5), "destination picker did not appear")
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        XCTAssertEqual(resize.value as? String, "Expanded")

        let home = app.buttons["shortcut-Home"]
        XCTAssertTrue(reveal(home, in: app, scrollArea: app.collectionViews.firstMatch, up: false))
        let coordinates = app.buttons["coordinatesButton"]
        let rowY = home.frame.midY - app.frame.minY
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0))
            .withOffset(CGVector(dx: 0, dy: rowY))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0))
            .withOffset(CGVector(dx: 0, dy: rowY))
        for _ in 0..<3 where !coordinates.isHittable { start.press(forDuration: 0.05, thenDragTo: end) }
        XCTAssertTrue(coordinates.isHittable)
        coordinates.tap()
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication,
                        scrollArea: XCUIElement? = nil, up: Bool = true) -> Bool {
        if element.waitForExistence(timeout: 5), element.isHittable { return true }
        let container = scrollArea ?? app
        for _ in 0..<8 {
            if element.exists && element.isHittable { return true }
            up ? container.swipeUp() : container.swipeDown()
        }
        return element.exists && element.isHittable
    }
}
