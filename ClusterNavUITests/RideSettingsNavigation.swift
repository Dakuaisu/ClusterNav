import XCTest

enum SettingsSection: String {
    case audio, routes, autoRide, maps, safety, display, power, privacy, places, advanced, help
}

@MainActor
func openRideSettings(in app: XCUIApplication, section: SettingsSection? = nil) {
    let settings = app.buttons["rideSettingsButton"]
    XCTAssertTrue(settings.waitForExistence(timeout: 20))
    guard settings.exists else { return }
    settings.tap()
    if let section { openSettingsSection(in: app, section: section) }
}

@MainActor
func openSettingsSection(in app: XCUIApplication, section: SettingsSection) {
    let link = app.buttons["settings-\(section.rawValue)"]
    let list = app.collectionViews.firstMatch
    for _ in 0..<4 where !link.isHittable { list.swipeDown(velocity: .slow) }
    for _ in 0..<15 where !link.isHittable { list.swipeUp(velocity: .slow) }
    XCTAssertTrue(link.isHittable, "Settings section \(section.rawValue) should be reachable")
    guard link.isHittable else { return }
    link.tap()
}
