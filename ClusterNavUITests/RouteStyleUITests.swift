import XCTest

@MainActor
final class RouteStyleUITests: XCTestCase {
    func testRouteStylePickerIsReachableAndAppleHidesPavedPreference() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        let settings = app.buttons["rideSettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        let picker = app.segmentedControls["curvinessPicker"]
        for _ in 0..<8 where !picker.isHittable { app.swipeUp() }
        XCTAssertTrue(picker.isHittable)
        XCTAssertTrue(picker.buttons["Fast"].exists && picker.buttons["Flowing"].exists && picker.buttons["Twisty"].exists)
        picker.buttons["Flowing"].tap()
        XCTAssertTrue(picker.buttons["Flowing"].isSelected)
        XCTAssertFalse(app.switches["preferPavedToggle"].exists)
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: end)
        XCTAssertTrue(app.staticTexts["routeSettingsExplanation"].exists)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "route-style-settings"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        app.buttons["Done"].tap()
    }

    func testRouteStylePickerRemainsUsableAtTheLargestTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCTAssertTrue(app.buttons["rideSettingsButton"].waitForExistence(timeout: 10))
        app.buttons["rideSettingsButton"].tap()
        let picker = app.buttons["curvinessPicker"]
        for _ in 0..<12 where !picker.isHittable { app.swipeUp() }
        XCTAssertTrue(picker.isHittable)
        picker.tap()
        let twisty = app.buttons["Twisty"]
        XCTAssertTrue(twisty.waitForExistence(timeout: 5))
        twisty.tap()
        let highway = app.switches["avoidHighwaysToggle"]
        let bar = app.navigationBars["Ride settings"]
        if highway.frame.minY < bar.frame.maxY {
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.55))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(highway.isHittable && picker.isHittable)
        XCTAssertGreaterThanOrEqual(highway.frame.minY, bar.frame.maxY)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "route-style-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        XCTAssertTrue(picker.label.contains("Twisty") || (picker.value as? String ?? "").contains("Twisty"))
        app.buttons["Done"].tap()
    }
}
