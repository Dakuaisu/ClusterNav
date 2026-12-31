import XCTest

final class RideRecapUITests: XCTestCase {
    @MainActor
    func testHistorySettingsIsVisibleAndSearchCanBeCleared() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        app.buttons["History"].tap()
        let settings = app.buttons["historySettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        XCTAssertEqual(settings.label, "History settings")
        attachScreenshot(of: app, named: "history-overview")
        let search = app.searchFields.firstMatch
        if !search.isHittable { app.swipeDown() }
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.tap()
        search.typeText(UUID().uuidString)
        let clear = app.buttons["clearHistorySearchAndFilters"]
        XCTAssertTrue(clear.waitForExistence(timeout: 10))
        if !clear.isHittable { app.keyboards.buttons["Search"].tap() }
        XCTAssertTrue(clear.isHittable)
        clear.tap()
        XCTAssertTrue(clear.waitForNonExistence(timeout: 5))
    }

    @MainActor
    func testHistorySettingsRemainsReachableAtLargestTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        app.buttons["History"].tap()
        let settings = app.buttons["historySettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10) && settings.isHittable)
        attachScreenshot(of: app, named: "history-large-text")
        app.swipeUp()
        attachScreenshot(of: app, named: "history-large-text-scrolled")
        settings.tap()
        XCTAssertTrue(app.switches["historyTabToggle"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testHistorySettingsRecordingDisclosureCanBeCancelled() {
        continueAfterFailure = false
        let app = XCUIApplication()
        // The argument domain overrides the initial state without changing stored consent.
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-rideTracksEnabled", "NO"]
        app.launch()

        XCTAssertTrue(app.staticTexts["simulationBadge"].waitForExistence(timeout: 10))
        let history = app.buttons["History"]
        XCTAssertTrue(history.waitForExistence(timeout: 10))
        history.tap()

        let settings = app.buttons["historySettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        settings.tap()

        XCTAssertTrue(app.switches["historyTabToggle"].waitForExistence(timeout: 5))
        let recording = app.switches["trackRecordingToggle"]
        for _ in 0..<4 where !recording.isHittable { app.swipeUp() }
        XCTAssertTrue(recording.waitForExistence(timeout: 5))
        XCTAssertEqual(recording.value as? String, "0")
        attachScreenshot(of: app, named: "recaps-recording-off")

        let disclosure = app.alerts["Record GPS tracks?"]
        XCTAssertTrue(openDisclosure(recording, alert: disclosure))
        let message = "Future rides can save precise GPS locations, timestamps and accuracy on this phone, "
            + "along with available speed, altitude, course and navigation and dashboard data, including turn distances, "
            + "states and reasons for clearing the dashboard. Recording starts with your next new ride. "
            + "Turning it off stops recording but does not delete saved tracks."
        XCTAssertTrue(disclosure.staticTexts.matching(NSPredicate(format: "label == %@", message)).firstMatch.exists)
        XCTAssertTrue(disclosure.buttons["Turn on recording"].exists)
        XCTAssertTrue(disclosure.buttons["Cancel"].exists)
        attachScreenshot(of: app, named: "recaps-recording-disclosure")

        disclosure.buttons["Cancel"].tap()
        XCTAssertTrue(disclosure.waitForNonExistence(timeout: 5))
        XCTAssertEqual(recording.value as? String, "0", "Cancellation must not turn recording on")
        attachScreenshot(of: app, named: "recaps-after-cancellation")

        recording.switches.firstMatch.tap()
        XCTAssertTrue(disclosure.waitForExistence(timeout: 5), "Cancellation must leave the disclosure required")
        disclosure.buttons["Cancel"].tap()
        XCTAssertTrue(disclosure.waitForNonExistence(timeout: 5))
        XCTAssertEqual(recording.value as? String, "0")
    }

    @MainActor
    private func attachScreenshot(of app: XCUIApplication, named name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
