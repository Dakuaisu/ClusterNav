import XCTest

@MainActor
final class CrashSafetyUITests: XCTestCase {
    private func launch(largeText: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-crashDetectionEnabled", "NO"]
        if largeText { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] }
        app.launch()
        return app
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        for _ in 0..<20 {
            if element.exists && element.isHittable { return true }
            app.swipeUp()
        }
        return element.exists && element.isHittable
    }

    func testDecliningTheDisclosureLeavesDetectionOff() {
        continueAfterFailure = false
        let app = launch()
        XCTAssertTrue(app.buttons["rideSettingsButton"].waitForExistence(timeout: 10))
        app.buttons["rideSettingsButton"].tap()
        let toggle = app.switches["crashDetectionToggle"]
        XCTAssertTrue(reveal(toggle, in: app))
        XCTAssertEqual(toggle.value as? String, "0")
        let switchControl = toggle.switches.firstMatch
        XCTAssertTrue(switchControl.exists)
        switchControl.tap()
        let disclosure = app.alerts["Turn on crash detection?"]
        XCTAssertTrue(disclosure.waitForExistence(timeout: 5))
        XCTAssertTrue(disclosure.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Never tried on a ride'")).firstMatch.exists)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "crash-consent"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let cancel = disclosure.buttons.matching(identifier: "crashEnableCancel").firstMatch
        XCTAssertTrue(cancel.exists)
        cancel.tap()
        XCTAssertEqual(toggle.value as? String, "0")
    }

    func testRehearsalShowsTheFullScreenCancelAction() {
        continueAfterFailure = false
        let app = launch()
        XCTAssertTrue(app.buttons["rideSettingsButton"].waitForExistence(timeout: 10))
        app.buttons["rideSettingsButton"].tap()
        let rehearsal = app.buttons["crashRehearsalButton"]
        XCTAssertTrue(reveal(rehearsal, in: app))
        rehearsal.tap()
        let okay = app.buttons["crashOkayButton"]
        XCTAssertTrue(okay.waitForExistence(timeout: 8) && okay.isHittable)
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Nothing will be sent'")).firstMatch.exists)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "crash-rehearsal"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        okay.tap()
        XCTAssertFalse(okay.waitForExistence(timeout: 2))
    }

    func testRehearsalKeepsTheCancelActionReachableAtLargestTextSize() {
        continueAfterFailure = false
        let app = launch(largeText: true)
        XCTAssertTrue(app.buttons["rideSettingsButton"].waitForExistence(timeout: 10))
        app.buttons["rideSettingsButton"].tap()
        let rehearsal = app.buttons["crashRehearsalButton"]
        XCTAssertTrue(reveal(rehearsal, in: app))
        rehearsal.tap()
        let okay = app.buttons["crashOkayButton"]
        XCTAssertTrue(okay.waitForExistence(timeout: 8) && okay.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "crash-rehearsal-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let disclosure = app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Never tried on a ride'")).firstMatch
        XCTAssertTrue(disclosure.exists)
        for _ in 0..<4 where disclosure.frame.maxY > okay.frame.minY { app.swipeUp() }
        XCTAssertLessThanOrEqual(disclosure.frame.maxY, okay.frame.minY)
        XCTAssertTrue(okay.isHittable)
        let scrolled = XCTAttachment(screenshot: app.screenshot())
        scrolled.name = "crash-rehearsal-large-text-scrolled"
        scrolled.lifetime = .keepAlways
        add(scrolled)
        okay.tap()
    }
}
