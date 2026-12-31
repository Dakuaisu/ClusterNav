import XCTest

/// Offline maps with a list and packs from this Mac: Testland, a made-up region.
@MainActor
final class OfflineMapsUITests: XCTestCase {
    func testALocalCatalogueIsListedDownloadedAndRemoved() throws {
        continueAfterFailure = false
        let list = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "packs", withExtension: nil)).appending(path: "v1/catalog.json")
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES", "-packCatalogueURL", list.absoluteString]
        app.launch()
        openRideSettings(in: app, section: .maps)
        let link = app.buttons["offlineMapsLink"], settings = app.collectionViews.firstMatch
        XCTAssertTrue(reveal(link, in: app, scrollArea: settings), "no Offline maps in Ride settings")
        // An earlier run may have been stopped half way.
        let wasEmpty = link.label.contains("None")
        link.tap()
        if !wasEmpty { remove(in: app) }

        let download = app.buttons["packDownload-zz"]
        XCTAssertTrue(download.waitForExistence(timeout: 10), "the list was not read")
        XCTAssertTrue(app.descendants(matching: .any)["pack-zz"].exists && app.staticTexts["Test"].exists)
        XCTAssertTrue(reveal(app.descendants(matching: .any)["packsFreeLabel"], in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(app.descendants(matching: .any)["packsUsedLabel"].label.contains("0 MB"))
        XCTAssertTrue(reveal(download, in: app, scrollArea: app.collectionViews.firstMatch, up: false))
        download.tap()
        XCTAssertTrue(app.buttons["options-Testland"].waitForExistence(timeout: 20), "the region was not installed")
        XCTAssertTrue(reveal(app.descendants(matching: .any)["packsUsedLabel"], in: app, scrollArea: app.collectionViews.firstMatch))
        XCTAssertTrue(app.descendants(matching: .any)["packsUsedLabel"].label.contains("4 kB"), app.descendants(matching: .any)["packsUsedLabel"].label)
        XCTAssertTrue(reveal(app.buttons["options-Testland"], in: app, scrollArea: app.collectionViews.firstMatch, up: false))
        remove(in: app)
        XCTAssertTrue(download.waitForExistence(timeout: 10), "it can't be downloaded again")
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication, scrollArea: XCUIElement, up: Bool = true) -> Bool {
        if element.waitForExistence(timeout: 3), element.isHittable { return true }
        for _ in 0..<10 {
            if element.exists && element.isHittable { return true }
            up ? scrollArea.swipeUp(velocity: .slow) : scrollArea.swipeDown(velocity: .slow)
        }
        return element.exists && element.isHittable
    }

    private func remove(in app: XCUIApplication) {
        let options = app.buttons["options-Testland"]
        XCTAssertTrue(options.waitForExistence(timeout: 10))
        options.tap()
        app.buttons["Remove"].firstMatch.tap()
        let alert = app.alerts["Remove Testland?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["Remove"].tap()
    }
}
