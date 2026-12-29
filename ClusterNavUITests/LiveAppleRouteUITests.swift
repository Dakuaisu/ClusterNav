import XCTest

/// Real Apple Maps search and routing; network required. Runs only with
/// TEST_RUNNER_N250_LIVE=1 and the simulator location set (see docs/setup.md).
@MainActor
final class LiveAppleRouteUITests: XCTestCase {
    func testSearchRouteChoiceAndStart() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["N250_LIVE"] == "1", "live Apple test not requested")
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-appleRouteGuidanceNoticeAccepted", "YES"]
        app.launch()

        let search = app.textFields["searchField"]
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.tap()
        search.typeText("Orion Mall")
        let first = app.buttons["suggestion-0"]
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        XCTAssertTrue(reveal(first, in: app.collectionViews.firstMatch))
        snapshot("1-search", app)
        first.tap()

        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(app.buttons["cancelDestinationButton"].waitForExistence(timeout: 20))
        XCTAssertTrue(reveal(confirm, in: app))
        snapshot("2-confirm", app)
        confirm.tap()

        XCTAssertTrue(app.buttons["routeOption-0"].waitForExistence(timeout: 60))
        setPanelSize("Expanded", in: app)
        snapshot("3-routes", app)
        let options = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'routeOption-'"))
        let alternatives = options.count
        print("route options:", alternatives)
        if alternatives > 1 {
            let alternative = options.element(boundBy: 1)
            XCTAssertTrue(reveal(alternative, in: app.collectionViews.firstMatch))
            alternative.tap()
            XCTAssertTrue(alternative.isSelected)
            snapshot("4-alternative-selected", app)
            let firstRoute = app.buttons["routeOption-0"]
            XCTAssertTrue(reveal(firstRoute, in: app.collectionViews.firstMatch, up: false))
            firstRoute.tap()
            XCTAssertTrue(firstRoute.isSelected)
        }

        setPanelSize("Compact", in: app)
        XCTAssertTrue(app.staticTexts["Tap a route, or hold to add a stop"].waitForExistence(timeout: 5))
        XCTAssertTrue(waitUntilHittable(app.buttons["recenterMapButton"]))
        snapshot("5-map-routes", app)
        setPanelSize("Medium", in: app)

        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        let turn = app.descendants(matching: .any)["currentTurn"]
        XCTAssertTrue(turn.waitForExistence(timeout: 20))
        XCTAssertTrue(waitUntilHittable(app.buttons["stopButton"]))
        snapshot("6-navigating", app)
        let firstTurn = turn.label
        let progressed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label != %@", firstTurn), object: turn)
        XCTAssertEqual(XCTWaiter.wait(for: [progressed], timeout: 90), .completed)
        snapshot("6b-navigating-later", app)
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(XCUIApplication(bundleIdentifier: "com.apple.springboard").wait(for: .runningForeground, timeout: 10))
        let island = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        island.name = "8-dynamic-island"
        island.lifetime = .keepAlways
        add(island)
        app.activate()
        XCTAssertTrue(waitUntilHittable(app.buttons["recenterMapButton"], timeout: 10))
        snapshot("7-map-navigating", app)
        app.buttons["stopButton"].tap()
        let endDialog = app.alerts["End this ride?"]
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["End ride"].tap()
        XCTAssertTrue(app.textFields["searchField"].waitForExistence(timeout: 5))
    }

    private func setPanelSize(_ size: String, in app: XCUIApplication) {
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 5))
        for _ in 0..<3 where resize.value as? String != size { resize.tap() }
        XCTAssertEqual(resize.value as? String, size)
    }

    private func waitUntilHittable(_ element: XCUIElement, timeout: TimeInterval = 5) -> Bool {
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: element)
        return XCTWaiter.wait(for: [ready], timeout: timeout) == .completed
    }

    private func reveal(_ element: XCUIElement, in container: XCUIElement, up: Bool = true) -> Bool {
        if element.waitForExistence(timeout: 5), element.isHittable { return true }
        for _ in 0..<8 {
            if element.exists && element.isHittable { return true }
            up ? container.swipeUp() : container.swipeDown()
        }
        return element.exists && element.isHittable
    }

    private func snapshot(_ name: String, _ app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
