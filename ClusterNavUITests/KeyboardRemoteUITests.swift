import XCTest

/// Keys typed by the test runner stand in for a Bluetooth remote. A real one has not been tried.
@MainActor
final class KeyboardRemoteUITests: XCTestCase {
    func testTheSettingsNameTheKeyARemoteSends() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        let settings = app.buttons["rideSettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        let link = app.buttons["handlebarButtonsLink"]
        for _ in 0..<8 where !(link.exists && link.isHittable) { app.swipeUp() }
        link.tap()
        let last = app.descendants(matching: .any)["lastHandlebarButton"].firstMatch
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        XCTAssertTrue(last.label.contains("None yet"), last.label)
        // XCUIKeyboardKey.return and .escape never arrive; the runner sends Return only as a line break.
        for (key, name) in [("c", "C key"), ("=", "= key"), ("\n", "Return key")] {
            app.typeKey(key, modifierFlags: [])
            expectation(for: NSPredicate(format: "label CONTAINS %@", "\(name) · short press"), evaluatedWith: last)
            waitForExpectations(timeout: 5)
        }
    }
}
