import XCTest

@MainActor
final class AutoRideUITests: XCTestCase {
    func testAutoStartIsOffUntilTheRiderTurnsItOn() {
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES"]
        app.launch()
        openRideSettings(in: app, section: .autoRide)
        let toggle = app.switches["autoRideToggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        XCTAssertEqual(toggle.value as? String, "0")
        toggle.switches.firstMatch.tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for _ in 0..<3 where springboard.alerts.firstMatch.waitForExistence(timeout: 4) {
            springboard.alerts.buttons.element(boundBy: springboard.alerts.buttons.count - 1).tap()
        }
        XCTAssertEqual(toggle.value as? String, "1")
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "auto-ride"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        toggle.switches.firstMatch.tap()
        XCTAssertEqual(toggle.value as? String, "0")
        app.resetAuthorizationStatus(for: .location)
    }
}
