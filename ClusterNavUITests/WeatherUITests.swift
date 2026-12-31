import XCTest

@MainActor
final class WeatherUITests: XCTestCase {
    func testWeatherIsOptInAndStaysHiddenDuringSimulation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-weatherAlongRoute", "NO"]
        app.launch()

        let settings = app.buttons["rideSettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        let toggle = app.switches["weatherToggle"]
        for _ in 0..<8 where !toggle.isHittable { app.swipeUp() }
        XCTAssertTrue(toggle.isHittable && toggle.isEnabled)
        XCTAssertEqual(toggle.value as? String, "0")
        toggle.switches.firstMatch.tap()
        let on = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: toggle)
        if XCTWaiter.wait(for: [on], timeout: 5) != .completed {
            toggle.switches.firstMatch.tap()
            XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: toggle)],
                                          timeout: 5), .completed)
        }
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "weather-setting"
        shot.lifetime = .keepAlways
        add(shot)
        app.buttons["Done"].tap()

        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 20))
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 20))
        XCTAssertFalse(app.descendants(matching: .any)["weatherPreview"].exists)
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].waitForExistence(timeout: 20))
        XCTAssertFalse(app.descendants(matching: .any)["weatherRideCard"].exists)
    }
}
