import XCTest

@MainActor
final class GarageUITests: XCTestCase {
    func testABikeAndTwoFullFillsShowConsumption() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-garageUITest", UUID().uuidString]
        app.launch()
        let bikeTab = app.buttons["Bike"]
        XCTAssertTrue(bikeTab.waitForExistence(timeout: 20))
        bikeTab.tap()
        let garage = app.buttons["garageLink"]
        for _ in 0..<5 where !garage.isHittable { app.swipeUp() }
        XCTAssertTrue(garage.waitForExistence(timeout: 10))
        garage.tap()
        let addBike = app.buttons["addGarageBikeButton"]
        XCTAssertTrue(addBike.waitForExistence(timeout: 10))
        addBike.tap()
        let name = app.textFields["garageBikeNameField"]
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        name.tap()
        name.typeText("Tourer")
        enter("1000", in: app.textFields["garageBikeOdometerField"])
        app.buttons["saveGarageBikeButton"].tap()
        let unknown = app.staticTexts["Last service unknown"].firstMatch
        for _ in 0..<5 where !unknown.exists { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(unknown.waitForExistence(timeout: 10))
        let record = app.buttons["Record service"].firstMatch
        XCTAssertTrue(record.waitForExistence(timeout: 10))
        record.tap()
        XCTAssertTrue(app.datePickers["garageServiceDate"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.textFields["garageServiceOdometer"].exists)
        app.navigationBars["Record service"].buttons["Cancel"].tap()
        let serviceOptions = app.buttons["options-Chain lube"]
        XCTAssertTrue(serviceOptions.waitForExistence(timeout: 10))
        serviceOptions.tap()
        app.buttons["Delete"].firstMatch.tap()
        let confirmation = app.alerts["Delete Chain lube?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        confirmation.buttons["Cancel"].tap()
        XCTAssertTrue(app.staticTexts["Last service unknown"].firstMatch.exists)
        let addFuelButton = app.buttons["addGarageFuelButton"]
        for _ in 0..<5 where !addFuelButton.isHittable { app.swipeDown(velocity: .slow) }
        XCTAssertTrue(addFuelButton.waitForExistence(timeout: 10))
        addFuel(app, odometer: "1000")
        addFuel(app, odometer: "1300")
        let consumption = app.staticTexts["garageConsumption"]
        for _ in 0..<5 where !consumption.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(consumption.waitForExistence(timeout: 10))
        XCTAssertTrue(consumption.label.contains("30") && consumption.label.contains("km/L"))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "garage-consumption"
        screenshot.lifetime = .keepAlways
        add(screenshot)

        let options = app.buttons["options-fuel at \(1_300.0.formatted()) km"]
        for _ in 0..<5 where !options.isHittable { app.swipeUp(velocity: .slow) }
        options.tap()
        app.buttons["Edit"].firstMatch.tap()
        enter("1200", in: app.textFields["garageFuelOdometerField"])
        app.buttons["saveGarageFuelButton"].tap()
        let corrected = NSPredicate(format: "label CONTAINS '20'")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: corrected, object: consumption)], timeout: 10), .completed)

        let delete = app.buttons["deleteGarageBikeButton"]
        for _ in 0..<8 where !delete.isHittable { app.swipeUp(velocity: .slow) }
        delete.tap()
        let alert = app.alerts["Delete Tourer?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        alert.buttons["Delete"].tap()
        XCTAssertTrue(app.staticTexts["No bikes in your garage yet."].waitForExistence(timeout: 10))
    }

    func testServiceRecordingRemainsReachableAtLargestTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-garageUITest", UUID().uuidString, "-UIPreferredContentSizeCategoryName",
                                "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCTAssertTrue(app.buttons["Bike"].waitForExistence(timeout: 20))
        app.buttons["Bike"].tap()
        let garage = app.buttons["garageLink"]
        for _ in 0..<10 where !garage.isHittable { app.swipeUp() }
        XCTAssertTrue(garage.isHittable)
        garage.tap()
        let addBike = app.buttons["addGarageBikeButton"]
        for _ in 0..<5 where !addBike.isHittable { app.swipeUp() }
        XCTAssertTrue(addBike.isHittable)
        addBike.tap()
        let name = app.textFields["garageBikeNameField"]
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        name.tap()
        name.typeText("Tourer")
        app.buttons["saveGarageBikeButton"].tap()
        let record = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'garageServiceDone-'")).firstMatch
        for _ in 0..<8 where !record.isHittable { app.swipeUp() }
        XCTAssertTrue(record.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "garage-service-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        record.tap()
        XCTAssertTrue(app.textFields["garageServiceOdometer"].waitForExistence(timeout: 10))
    }

    private func addFuel(_ app: XCUIApplication, odometer: String) {
        let add = app.buttons["addGarageFuelButton"]
        for _ in 0..<5 where !add.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        add.tap()
        let reading = app.textFields["garageFuelOdometerField"]
        XCTAssertTrue(reading.waitForExistence(timeout: 10))
        enter(odometer, in: reading)
        enter("10", in: app.textFields["garageFuelLitresField"])
        enter("100", in: app.textFields["garageFuelCostField"])
        app.buttons["saveGarageFuelButton"].tap()
        XCTAssertTrue(add.waitForExistence(timeout: 10))
    }

    private func enter(_ text: String, in field: XCUIElement) {
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        let existing = field.value as? String ?? ""
        if !existing.isEmpty { field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: existing.count)) }
        field.typeText(text)
    }
}
