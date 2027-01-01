import XCTest

@MainActor
final class RouteStyleUITests: XCTestCase {
    func testEverySettingsGroupOpensAndReturns() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        openRideSettings(in: app)
        let overview = XCTAttachment(screenshot: app.screenshot())
        overview.name = "ride-settings-groups"
        overview.lifetime = .keepAlways
        add(overview)
        let groups: [(SettingsSection, String)] = [
            (.audio, "Audio and voice"), (.routes, "Routes"), (.maps, "Maps and road alerts"),
            (.safety, "Safety and emergency"), (.display, "Display and controls"), (.power, "Power"),
            (.privacy, "Privacy and ride recovery"), (.places, "Places"),
            (.advanced, "Advanced and diagnostics"), (.help, "Help, privacy and licences")
        ]
        for (section, title) in groups {
            openSettingsSection(in: app, section: section)
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            app.navigationBars.buttons.firstMatch.tap()
        }
        app.buttons["Done"].tap()
    }

    func testRouteStylePickerIsReachableAndAppleHidesPavedPreference() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        openRideSettings(in: app, section: .routes)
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
        let details = app.buttons["How routes work"]
        for _ in 0..<8 where !details.isHittable { app.swipeUp() }
        XCTAssertTrue(details.isHittable)
        details.tap()
        XCTAssertTrue(app.staticTexts["routeSettingsExplanation"].waitForExistence(timeout: 5))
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
        openRideSettings(in: app)
        let overview = XCTAttachment(screenshot: app.screenshot())
        overview.name = "ride-settings-groups-large-text"
        overview.lifetime = .keepAlways
        add(overview)
        openSettingsSection(in: app, section: .routes)
        let picker = app.buttons["curvinessPicker"]
        for _ in 0..<12 where !picker.isHittable { app.swipeUp() }
        XCTAssertTrue(picker.isHittable)
        picker.tap()
        let twisty = app.buttons["Twisty"]
        XCTAssertTrue(twisty.waitForExistence(timeout: 5))
        twisty.tap()
        let highway = app.switches["avoidHighwaysToggle"]
        let bar = app.navigationBars["Routes"]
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
