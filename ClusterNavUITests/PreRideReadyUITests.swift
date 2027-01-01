import XCTest

@MainActor
final class PreRideReadyUITests: XCTestCase {
    func testReadyPanelAndFullWidthStartKeepSimulatedRideAvailable() {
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
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm, in: app))
        confirm.tap()

        let resize = app.buttons["Resize ride planning panel"]
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        XCTAssertEqual(resize.value as? String, "Expanded")
        let summary = app.staticTexts["selectedRouteSummary"]
        XCTAssertTrue(reveal(summary, in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(summary.label.contains("estimated"))
        let source = app.staticTexts["selectedRouteSource"]
        XCTAssertTrue(source.exists)
        XCTAssertTrue(source.label.contains("Simulated"))
        let option = app.buttons["routeOption-0"]
        XCTAssertTrue(reveal(option, in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "the keyboard must not cover the routes")
        XCTAssertFalse(field.exists)
        option.tap()
        XCTAssertTrue(option.isSelected)

        let ready = app.buttons["Pre-Ride Ready"]
        XCTAssertTrue(reveal(ready, in: app, scrollArea: app.collectionViews.firstMatch))
        ready.tap()

        let route = app.descendants(matching: .any)["readyRouteStatus"]
        let position = app.descendants(matching: .any)["readyPositionStatus"]
        let bike = app.descendants(matching: .any)["readyBikeStatus"]
        let audio = app.descendants(matching: .any)["readyAudioStatus"]
        XCTAssertTrue(reveal(route, in: app, scrollArea: app.collectionViews.firstMatch), app.debugDescription)
        XCTAssertTrue(route.label.contains("Synthetic demo route"))
        XCTAssertTrue(reveal(position, in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(position.label.contains("Simulated position"))
        XCTAssertTrue(reveal(bike, in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(reveal(audio, in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(audio.label.contains("Output:"))

        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(reveal(start, in: app, up: false))
        XCTAssertTrue(start.isEnabled)
        XCTAssertEqual(app.buttons.matching(identifier: "startNavigationButton").count, 1)
        XCTAssertFalse(app.buttons["readyTestAudioButton"].exists)
        let cancel = app.buttons["cancelPreviewButton"]
        XCTAssertLessThan(cancel.frame.maxX, start.frame.minX)
        XCTAssertGreaterThanOrEqual(start.frame.width, app.frame.width - cancel.frame.width - 60, "Start takes the rest of the row")
        XCTAssertGreaterThanOrEqual(start.frame.minX, app.frame.minX)
        XCTAssertLessThanOrEqual(start.frame.maxX, app.frame.maxX)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "ready-full-width-start"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].waitForExistence(timeout: 5))
        let stop = app.buttons["stopButton"]
        XCTAssertTrue(reveal(stop, in: app))
        stop.tap()
        let endDialog = app.alerts["End this ride?"]
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["End ride"].tap()
        XCTAssertTrue(app.textFields["searchField"].waitForExistence(timeout: 5))
    }

    private func openCoordinates(in app: XCUIApplication) {
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 5))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        XCTAssertEqual(resize.value as? String, "Expanded")

        let coordinates = app.buttons["coordinatesButton"]
        XCTAssertTrue(reveal(coordinates, in: app, scrollArea: app.collectionViews.firstMatch))
        coordinates.tap()
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication,
                        scrollArea: XCUIElement? = nil, up: Bool = true) -> Bool {
        if element.waitForExistence(timeout: 3), element.isHittable { return true }
        // A flick passes a whole row of a short list, as on an iPhone SE.
        let container = scrollArea ?? app
        func drag(up: Bool) {
            let middle = container.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            middle.withOffset(CGVector(dx: 0, dy: up ? 50 : -50))
                .press(forDuration: 0.05, thenDragTo: middle.withOffset(CGVector(dx: 0, dy: up ? -50 : 50)), withVelocity: .slow, thenHoldForDuration: 0.1)
        }
        for step in 0..<48 {
            if element.exists && element.isHittable { return true }
            drag(up: step < 16 ? up : !up)
        }
        return element.exists && element.isHittable
    }
}
