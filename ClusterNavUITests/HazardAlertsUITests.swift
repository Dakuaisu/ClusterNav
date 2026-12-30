import XCTest

@MainActor
final class HazardAlertsUITests: XCTestCase {
    func testRoadAlertSettingsAndDataScreen() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                               "-roadAlertCameras", "NO", "-roadAlertBreakers", "YES", "-garageUITest", UUID().uuidString]
        app.launch()
        let settings = app.buttons["rideSettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 20))
        settings.tap()
        let camera = app.switches["speedCamerasToggle"], breakers = app.switches["speedBreakersToggle"]
        for _ in 0..<8 where !camera.isHittable { app.swipeUp() }
        XCTAssertTrue(camera.waitForExistence(timeout: 10) && camera.isHittable)
        XCTAssertEqual(camera.value as? String, "0")
        XCTAssertEqual(breakers.value as? String, "1")
        // A tap is lost while the list still glides.
        for _ in 0..<3 where camera.value as? String != "1" {
            camera.switches.firstMatch.tap()
            let on = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", "1"), object: camera)
            _ = XCTWaiter.wait(for: [on], timeout: 5)
        }
        XCTAssertEqual(camera.value as? String, "1")
        let link = app.buttons["hazardDataLink"]
        for _ in 0..<4 where !link.isHittable { app.swipeUp() }
        XCTAssertTrue(link.waitForExistence(timeout: 10) && link.isHittable)
        link.tap()
        XCTAssertTrue(app.staticTexts["No road alert data installed."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["importHazardPackButton"].exists)
        XCTAssertTrue(app.staticTexts["hazardAttribution"].exists)
        XCTAssertTrue(app.staticTexts["hazardCoverageNote"].exists)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "hazard-data"
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }
}
