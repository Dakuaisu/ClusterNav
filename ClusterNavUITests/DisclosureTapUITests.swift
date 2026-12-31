import XCTest

@MainActor
func openDisclosure(_ toggle: XCUIElement, alert: XCUIElement) -> Bool {
    openDisclosure(tap: { toggle.switches.firstMatch.tap() }, appeared: { alert.waitForExistence(timeout: 5) })
}

@MainActor
private func openDisclosure(tap: () -> Void, appeared: () -> Bool) -> Bool {
    tap()
    if appeared() { return true }
    tap()
    return appeared()
}

@MainActor
final class DisclosureTapUITests: XCTestCase {
    /// A tap may stop a moving list without opening the disclosure.
    func testAMissedTapIsRetriedOnce() {
        var taps = 0, checks = 0
        let opened = openDisclosure(tap: { taps += 1 }, appeared: { checks += 1; return checks == 2 })
        XCTAssertTrue(opened)
        XCTAssertEqual(taps, 2)
    }

    /// A second tap must not land on a disclosure that already opened.
    func testAnOpenAlertIsNotTappedAgain() {
        var taps = 0
        XCTAssertTrue(openDisclosure(tap: { taps += 1 }, appeared: { true }))
        XCTAssertEqual(taps, 1)
    }

    /// A missing alert must still fail after the single retry.
    func testTwoMissedTapsAreReported() {
        var taps = 0
        XCTAssertFalse(openDisclosure(tap: { taps += 1 }, appeared: { false }))
        XCTAssertEqual(taps, 2)
    }
}
