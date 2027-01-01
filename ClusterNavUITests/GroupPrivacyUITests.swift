import XCTest

@MainActor
final class GroupPrivacyUITests: XCTestCase {
    func testPastedTextIsClearedAndLastGroupCanBeForgotten() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                                "-groupRiderName", "Asha", "-groupLoopback"]
        app.launch()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons
            .matching(NSPredicate(format: "label CONTAINS 'While Using' ")).firstMatch
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        let group = app.buttons["groupButton"]
        XCTAssertTrue(group.waitForExistence(timeout: 20))
        group.tap()
        let field = app.textFields["groupLinkField"]
        for _ in 0..<5 where !field.isHittable { app.swipeUp() }
        XCTAssertTrue(field.isHittable)
        field.tap()
        field.typeText("private invitation text")
        app.navigationBars["Group ride"].buttons["Done"].tap()
        group.tap()
        for _ in 0..<5 where !field.isHittable { app.swipeUp() }
        XCTAssertTrue(field.isHittable)
        XCTAssertNotEqual(field.value as? String, "private invitation text")
        let start = app.buttons["startGroupButton"]
        for _ in 0..<5 where !start.isHittable { app.swipeUp() }
        XCTAssertTrue(start.isHittable)
        start.tap()
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        let leave = app.buttons["leaveGroupButton"]
        for _ in 0..<6 where !leave.isHittable { app.swipeUp() }
        XCTAssertTrue(leave.isHittable)
        leave.tap()
        app.alerts["Leave the group?"].buttons["Leave"].firstMatch.tap()
        let options = app.buttons["options-Rejoin your last group"]
        for _ in 0..<6 where !options.isHittable { app.swipeDown() }
        XCTAssertTrue(options.waitForExistence(timeout: 10))
        options.tap()
        let forget = app.buttons["Forget it"]
        XCTAssertTrue(forget.waitForExistence(timeout: 5))
        forget.tap()
        XCTAssertTrue(app.buttons["rejoinGroupButton"].waitForNonExistence(timeout: 10))
    }
}
