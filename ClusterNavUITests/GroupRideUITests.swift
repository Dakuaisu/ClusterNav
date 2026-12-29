import XCTest

@MainActor
final class GroupRideUITests: XCTestCase {
    func testAGroupCanSendANoteAndBeLeftWithoutARelay() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                                "-groupRiderName", "", "-groupLoopback"]
        app.launch()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons
            .matching(NSPredicate(format: "label CONTAINS 'While Using' ")).firstMatch
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        let group = app.buttons["groupButton"]
        XCTAssertTrue(group.waitForExistence(timeout: 20))
        group.tap()
        let name = app.textFields["groupNameField"]
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        name.tap()
        name.typeText("Asha")
        app.buttons["startGroupButton"].tap()
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        let invite = app.buttons["shareGroupButton"]
        for _ in 0..<6 where !invite.exists { app.swipeUp() }
        XCTAssertTrue(invite.waitForExistence(timeout: 10))
        let fuel = app.buttons["groupNote-fuel"]
        for _ in 0..<6 where !fuel.isHittable { app.swipeDown() }
        XCTAssertTrue(fuel.isHittable)
        fuel.tap()
        XCTAssertTrue(app.staticTexts["Sent: stopping for fuel"].waitForExistence(timeout: 15))
        XCTAssertTrue(group.waitForExistence(timeout: 10))
        group.tap()
        let leave = app.buttons["leaveGroupButton"]
        for _ in 0..<6 where !leave.isHittable { app.swipeUp() }
        XCTAssertTrue(leave.isHittable)
        leave.tap()
        let start = app.buttons["startGroupButton"]
        for _ in 0..<6 where !start.exists { app.swipeDown() }
        XCTAssertTrue(start.waitForExistence(timeout: 10))
    }
}
