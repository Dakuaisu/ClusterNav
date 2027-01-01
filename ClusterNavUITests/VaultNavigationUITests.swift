import XCTest

@MainActor
final class VaultNavigationUITests: XCTestCase {
    func testDocumentsCanBeUnlockedAndDeletionRequiresConfirmation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-vaultExpiryReminders", "NO", "-vaultUITest", UUID().uuidString]
        app.launch()
        let bike = app.buttons["Bike"]
        XCTAssertTrue(bike.waitForExistence(timeout: 20))
        bike.tap()
        let garage = app.buttons["garageLink"]
        for _ in 0..<5 where !garage.isHittable { app.swipeUp() }
        XCTAssertTrue(garage.waitForExistence(timeout: 10))
        garage.tap()
        let documents = app.buttons["garageDocumentsLink"]
        for _ in 0..<5 where !documents.isHittable { app.swipeUp() }
        XCTAssertTrue(documents.waitForExistence(timeout: 10))
        documents.tap()
        let unlock = app.buttons["vaultUnlockButton"]
        XCTAssertTrue(unlock.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS '2 minutes' AND label CONTAINS 'inactive'")).firstMatch.exists)
        let lockedScreenshot = XCTAttachment(screenshot: app.screenshot())
        lockedScreenshot.name = "vault-locked"
        lockedScreenshot.lifetime = .keepAlways
        add(lockedScreenshot)
        unlock.tap()
        let empty = app.staticTexts["vaultEmptyState"]
        XCTAssertTrue(empty.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS '15 MiB' AND label CONTAINS '20'")).firstMatch.exists)
        let lock = app.buttons["vaultLockButton"]
        XCTAssertTrue(lock.waitForExistence(timeout: 10))
        lock.tap()
        XCTAssertTrue(unlock.waitForExistence(timeout: 10))
        unlock.tap()
        XCTAssertTrue(empty.waitForExistence(timeout: 10))

        let deleteAll = app.buttons["deleteAllVaultDocumentsButton"]
        for _ in 0..<5 where !deleteAll.isHittable { app.swipeUp() }
        XCTAssertTrue(deleteAll.isHittable)
        deleteAll.tap()
        let confirmation = app.alerts["Delete all documents?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        confirmation.buttons["Cancel"].tap()
        XCTAssertTrue(confirmation.waitForNonExistence(timeout: 10))
        XCTAssertTrue(deleteAll.isHittable)
        deleteAll.tap()
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        confirmation.buttons["Delete all"].tap()
        XCTAssertTrue(unlock.waitForExistence(timeout: 10))
        unlock.tap()
        XCTAssertTrue(empty.waitForExistence(timeout: 10))

        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "vault-empty"
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }

    func testVaultLockAndLimitsRemainReachableAtLargestTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-vaultUITest", UUID().uuidString, "-UIPreferredContentSizeCategoryName",
                                "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCTAssertTrue(app.buttons["Bike"].waitForExistence(timeout: 20))
        app.buttons["Bike"].tap()
        let garage = app.buttons["garageLink"]
        for _ in 0..<10 where !garage.isHittable { app.swipeUp() }
        XCTAssertTrue(garage.isHittable)
        garage.tap()
        let documents = app.buttons["garageDocumentsLink"]
        for _ in 0..<10 where !documents.isHittable { app.swipeUp() }
        XCTAssertTrue(documents.isHittable)
        documents.tap()
        let unlock = app.buttons["vaultUnlockButton"]
        for _ in 0..<5 where !unlock.isHittable { app.swipeUp() }
        XCTAssertTrue(unlock.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "vault-locked-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        unlock.tap()
        XCTAssertTrue(app.staticTexts["vaultEmptyState"].waitForExistence(timeout: 10))
        let lock = app.buttons["vaultLockButton"]
        for _ in 0..<5 where !lock.isHittable { app.swipeUp() }
        XCTAssertTrue(lock.isHittable)
        let unlockedScreenshot = XCTAttachment(screenshot: app.screenshot())
        unlockedScreenshot.name = "vault-unlocked-large-text"
        unlockedScreenshot.lifetime = .keepAlways
        add(unlockedScreenshot)
        lock.tap()
    }
}
