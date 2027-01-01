import XCTest

/// The offline map on screen, with a small pack from this Mac. A map that never came to rest would hold up every tap for a minute.
@MainActor
final class OfflineMapUITests: XCTestCase {
    func testTheOfflineMapTakesTouchesAndComesToRest() throws {
        continueAfterFailure = false
        let pack = try XCTUnwrap(Bundle(for: Self.self).path(forResource: "fixture", ofType: "pmtiles"))
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES", "-offlineMapFixture", pack]
        app.launch()
        let began = Date()
        let map = app.descendants(matching: .any)["offlineMapView"].firstMatch
        XCTAssertTrue(map.waitForExistence(timeout: 10), "the offline map is not on screen")
        let credit = app.buttons["mapCreditButton"]
        XCTAssertTrue(credit.waitForExistence(timeout: 5) && credit.label.contains("OpenStreetMap"))
        XCTAssertGreaterThanOrEqual(credit.frame.width, 44)
        XCTAssertGreaterThanOrEqual(credit.frame.height, 44)
        credit.tap()
        XCTAssertTrue(app.navigationBars["Map credits"].waitForExistence(timeout: 5))
        app.buttons["Done"].tap()

        XCTAssertTrue(credit.waitForExistence(timeout: 5))
        map.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).press(forDuration: 1.2)
        XCTAssertTrue(app.staticTexts["destinationCoordinate"].waitForExistence(timeout: 10), "a long press proposed nothing")
        let confirm = app.buttons["confirmDestinationButton"]
        for _ in 0..<6 where !(confirm.exists && confirm.isHittable) { app.swipeUp() }
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].waitForExistence(timeout: 10), "no turn over the offline map")
        XCTAssertTrue(credit.waitForExistence(timeout: 5))
        XCTAssertGreaterThanOrEqual(credit.frame.width, 60)
        XCTAssertGreaterThanOrEqual(credit.frame.height, 60)
        let stop = app.buttons["stopButton"]
        XCTAssertTrue(stop.waitForExistence(timeout: 5))
        stop.tap()
        let alert = app.alerts["End this ride?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["End ride"].tap()
        XCTAssertTrue(app.buttons["recenterMapButton"].waitForExistence(timeout: 10))
        XCTAssertEqual(app.state, .runningForeground)
        XCTAssertLessThan(Date().timeIntervalSince(began), 90, "the map kept the test waiting")
    }
}
