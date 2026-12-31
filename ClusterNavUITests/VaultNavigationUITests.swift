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
}
