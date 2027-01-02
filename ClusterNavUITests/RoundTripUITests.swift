import XCTest

@MainActor
final class RoundTripUITests: XCTestCase {
    func testRoundTripSheetOffersDistanceDirectionAndCancel() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                                "-packCatalogueURL", "http://127.0.0.1/v1/catalog.json"]
        app.launch()
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 20))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        let roundTrip = app.buttons["roundTripButton"]
        for _ in 0..<8 where !roundTrip.isHittable { app.collectionViews.firstMatch.swipeUp(velocity: .slow) }
        XCTAssertTrue(roundTrip.isHittable)
        roundTrip.tap()
        XCTAssertTrue(app.navigationBars["Round trip"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.descendants(matching: .any)["roundTripDistance"].exists)
        XCTAssertTrue(app.descendants(matching: .any)["roundTripDirection"].exists)
        let explanation = app.staticTexts["roundTripExplanation"]
        XCTAssertTrue(explanation.exists)
        XCTAssertTrue(explanation.label.contains("not clockwise"))
        let increase = app.buttons["roundTripDistance-Increment"]
        XCTAssertTrue(increase.exists, app.debugDescription)
        increase.tap()
        XCTAssertTrue(app.staticTexts["Distance: 70 km"].exists)
        let find = app.buttons["roundTripFind"]
        for _ in 0..<16 where !find.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(find.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "round-trip-sheet"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        app.buttons["roundTripCancel"].tap()
        XCTAssertTrue(app.navigationBars["Round trip"].waitForNonExistence(timeout: 10))
        roundTrip.tap()
        XCTAssertTrue(app.navigationBars["Round trip"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Distance: 70 km"].exists, "cancelling keeps the entered distance")
    }
}
