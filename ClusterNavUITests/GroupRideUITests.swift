import XCTest

@MainActor
final class GroupRideUITests: XCTestCase {
    func testTappingTheInviteFieldDoesNotOpenItsLink() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-groupRiderName", "", "-groupLoopback"]
        app.launch()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow While Using App"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        let group = app.buttons["groupButton"]
        XCTAssertTrue(group.waitForExistence(timeout: 10))
        group.tap()
        let field = app.textFields["groupLinkField"]
        for _ in 0..<8 where !field.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(field.isHittable)
        field.tap()
        field.typeText("not an invite")
        let open = app.buttons["Open"]
        XCTAssertTrue(open.isEnabled)
        let cell = app.cells.containing(.textField, identifier: "groupLinkField").firstMatch
        XCTAssertTrue(cell.exists)
        cell.coordinate(withNormalizedOffset: CGVector(dx: 0.03, dy: 0.5)).tap()
        let failure = app.staticTexts["That isn't a group ride link."]
        XCTAssertFalse(failure.waitForExistence(timeout: 2), "Tapping the row margin must not run Open")
        open.tap()
        XCTAssertTrue(failure.waitForExistence(timeout: 5))
    }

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
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "group-consent"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        name.tap()
        name.typeText("Asha")
        let start = app.buttons["startGroupButton"]
        for _ in 0..<6 where !start.isHittable { app.swipeUp() }
        XCTAssertTrue(start.isHittable)
        start.tap()
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        let invite = app.buttons["shareGroupButton"]
        for _ in 0..<6 where !invite.exists { app.swipeUp() }
        XCTAssertTrue(invite.waitForExistence(timeout: 10))
        let fuel = app.buttons["groupNote-fuel"]
        for _ in 0..<6 where !fuel.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(fuel.isHittable)
        fuel.tap()
        XCTAssertTrue(app.staticTexts["Sent: stopping for fuel"].waitForExistence(timeout: 15))
        XCTAssertTrue(group.waitForExistence(timeout: 10))
        group.tap()
        let leave = app.buttons["leaveGroupButton"]
        for _ in 0..<6 where !leave.isHittable { app.swipeUp() }
        XCTAssertTrue(leave.isHittable)
        leave.tap()
        app.alerts["Leave the group?"].buttons["Leave"].firstMatch.tap()
        let startAgain = app.buttons["startGroupButton"]
        for _ in 0..<6 where !startAgain.exists { app.swipeDown() }
        XCTAssertTrue(startAgain.waitForExistence(timeout: 10))
    }

    func testGroupConsentRemainsReachableAtLargestTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                                "-groupRiderName", "", "-groupLoopback", "-UIPreferredContentSizeCategoryName",
                                "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let group = app.buttons["groupButton"]
        XCTAssertTrue(group.waitForExistence(timeout: 20))
        group.tap()
        let name = app.textFields["groupNameField"]
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        let disclosure = app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'name, position, speed, direction'")).firstMatch
        for _ in 0..<5 where !disclosure.isHittable { app.swipeUp() }
        XCTAssertTrue(disclosure.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "group-consent-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let start = app.buttons["startGroupButton"]
        for _ in 0..<5 where !start.exists { app.swipeUp() }
        XCTAssertTrue(start.exists)
    }
}
