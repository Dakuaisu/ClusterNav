import XCTest

@MainActor
private func waitForSwitch(_ element: XCUIElement, on: Bool) -> Bool {
    let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", on ? "1" : "0"), object: element)
    return XCTWaiter.wait(for: [expectation], timeout: 5) == .completed
}

/// While the list still moves, a tap only stops it.
@MainActor
private func turn(_ toggle: XCUIElement, on: Bool) -> Bool {
    toggle.switches.firstMatch.tap()
    if waitForSwitch(toggle, on: on) { return true }
    toggle.switches.firstMatch.tap()
    return waitForSwitch(toggle, on: on)
}

/// Runs in simulation mode: synthetic routes, no Apple or Google route requests.
@MainActor
final class SimulationUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() async throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-savedPlaces", "{}", "-recoveryEnabled", "NO",
                                "-manualChecklistResults", "{}", "-favourites", "{}"]
        app.launch()
    }

    /// Scroll the containing list, not the map behind the ride planning panel.
    @discardableResult
    private func reveal(_ element: XCUIElement, in container: XCUIElement? = nil,
                        up: Bool = true, attempts: Int = 8) -> Bool {
        if element.waitForExistence(timeout: 3), element.isHittable { return true }
        let scrollArea = container ?? app!
        for _ in 0..<attempts {
            if element.exists && element.isHittable { return true }
            up ? scrollArea.swipeUp() : scrollArea.swipeDown()
        }
        return element.exists && element.isHittable
    }

    private func revealDestinationChip(_ chip: XCUIElement) {
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 5))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        XCTAssertEqual(resize.value as? String, "Expanded")

        XCTAssertTrue(reveal(chip, in: app.collectionViews.firstMatch),
                      "Destination actions should be reachable without sideways scrolling")
    }

    private func openCoordinates() {
        let coordinates = app.buttons["coordinatesButton"]
        revealDestinationChip(coordinates)
        XCTAssertEqual(coordinates.value as? String, "Collapsed")
        coordinates.tap()
        XCTAssertEqual(coordinates.value as? String, "Expanded")
    }

    private func paste(_ text: String) {
        openCoordinates()
        let field = app.textFields["pasteField"]
        XCTAssertTrue(reveal(field, in: app.collectionViews.firstMatch))
        field.tap()
        if !app.keyboards.firstMatch.waitForExistence(timeout: 5) { field.tap() }
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10))
        field.typeText(text)
        XCTAssertEqual(field.value as? String, text)
        let use = app.buttons["usePastedButton"]
        XCTAssertTrue(reveal(use, in: app.collectionViews.firstMatch))
        use.tap()
    }

    private func capture(_ name: String) {
        Thread.sleep(forTimeInterval: 1)
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = name
        image.lifetime = .keepAlways
        add(image)
    }

    func testNoKeyLaunchShowsSimulationBadge() {
        XCTAssertTrue(app.staticTexts["simulationBadge"].waitForExistence(timeout: 5)
                      || app.descendants(matching: .any)["simulationBadge"].exists)
    }

    func testCoordinatesAcceptAMapLink() {
        paste("https://maps.apple.com/?ll=12.9716,77.5946")
        XCTAssertTrue(app.buttons["confirmDestinationButton"].waitForExistence(timeout: 10))
    }

    func testFocusingSearchClosesCoordinates() {
        openCoordinates()
        XCTAssertTrue(app.textFields["pasteField"].exists)
        let search = app.textFields["searchField"]
        XCTAssertTrue(reveal(search, in: app.collectionViews.firstMatch, up: false))
        search.tap()
        XCTAssertTrue(app.textFields["pasteField"].waitForNonExistence(timeout: 5))
    }

    func testADroppedPinCanReplaceThePreview() {
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
        confirm.tap()
        XCTAssertTrue(app.buttons["startNavigationButton"].waitForExistence(timeout: 15))
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.55, dy: 0.22)).press(forDuration: 1)
        let replace = app.alerts.buttons["Ride here instead"]
        XCTAssertTrue(replace.waitForExistence(timeout: 10))
        replace.tap()
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
    }

    func testRejectsShortPlusCode() {
        paste("7JCJ+8J")
        XCTAssertTrue(app.staticTexts["pasteError"].waitForExistence(timeout: 2), app.debugDescription)
        XCTAssertEqual(app.textFields["pasteField"].value as? String, "7JCJ+8J")
    }

    func testDestinationMethodsNeedNoSidewaysScrolling() {
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 5))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        let list = app.collectionViews.firstMatch
        openCoordinates()
        let paste = app.buttons["pasteLinkButton"]
        XCTAssertTrue(reveal(paste, in: list))
        XCTAssertGreaterThanOrEqual(paste.frame.minX, app.frame.minX)
        XCTAssertLessThanOrEqual(paste.frame.maxX, app.frame.maxX)
        XCTAssertTrue(reveal(app.buttons["coordinatesButton"], in: list))
        XCTAssertTrue(reveal(app.buttons["mapPickButton"], in: list))
    }

    func testCancelReturnsToPicker() {
        paste("12.9716, 77.5946")
        XCTAssertTrue(app.buttons["cancelDestinationButton"].waitForExistence(timeout: 3))
        app.buttons["cancelDestinationButton"].tap()
        XCTAssertTrue(reveal(app.textFields["searchField"], in: app.collectionViews.firstMatch, up: false))
    }

    func testRehearsalRemainsAvailableInSimulationWithoutGPS() {
        paste("12.9716, 77.5946")
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm))
        confirm.tap()
        let resize = app.buttons["Resize ride planning panel"]
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        let rehearsal = app.buttons["rehearseRouteLink"]
        XCTAssertTrue(reveal(rehearsal, in: app.collectionViews.firstMatch, attempts: 24))
        rehearsal.tap()
        XCTAssertTrue(app.buttons["rehearsalHear"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["rehearsalWaitingForGPS"].exists)
        app.buttons["rehearsalNext"].tap()
        XCTAssertTrue(app.staticTexts["rehearsalCue"].exists)
    }

    func testConfirmStartAndStopSimulatedRide() {
        paste("12.9716, 77.5946")
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm))
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 3))
        start.tap()
        XCTAssertTrue(app.buttons["stopButton"].waitForExistence(timeout: 5))
        XCTAssertFalse(start.exists, "start is single-shot; repeated taps cannot restart the route")
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any)["rideHealth"].waitForExistence(timeout: 5), "ride health is shown")
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "navigating"
        shot.lifetime = .keepAlways
        add(shot)
        let stop = app.buttons["stopButton"]
        stop.tap()
        let endDialog = app.alerts["End this ride?"]
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        XCTAssertTrue(endDialog.buttons["End ride"].exists)
        XCTAssertTrue(endDialog.buttons["Cancel"].exists)
        endDialog.buttons["Cancel"].tap()
        XCTAssertTrue(endDialog.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any)["currentTurn"].exists, "Cancelling must keep the ride active")
        XCTAssertTrue(stop.isEnabled)
        XCTAssertFalse(start.exists)
        stop.tap()
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["End ride"].tap()
        XCTAssertTrue(reveal(app.textFields["searchField"], in: app.collectionViews.firstMatch, up: false))
    }

    func testARideCanBeEndedWithTheLargestText() {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        XCTAssertTrue(app.buttons["cancelDestinationButton"].waitForExistence(timeout: 20))
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm))
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 20))
        start.tap()
        let stop = app.buttons["stopButton"], cockpit = app.buttons["cockpitToggle"]
        XCTAssertTrue(stop.waitForExistence(timeout: 20))
        XCTAssertTrue(stop.isHittable && app.frame.contains(stop.frame), "in sight without scrolling")
        capture("ride-map-largest")
        app.buttons["Ride details and controls"].tap()
        let mute = app.buttons["detailsMuteButton"]
        XCTAssertTrue(reveal(mute, in: app.collectionViews.firstMatch))
        let initialMuteLabel = mute.label
        mute.tap()
        XCTAssertNotEqual(mute.label, initialMuteLabel)
        mute.tap()
        app.buttons["Done"].tap()
        cockpit.tap()
        XCTAssertEqual(cockpit.label, "Show map")
        XCTAssertTrue(stop.isHittable && app.frame.contains(stop.frame))
        capture("ride-cockpit-largest")
        stop.tap()
        let question = app.alerts["End this ride?"]
        XCTAssertTrue(question.waitForExistence(timeout: 20))
        question.buttons["End ride"].tap()
        XCTAssertTrue(app.textFields["searchField"].waitForExistence(timeout: 20))
    }

    func testJustRideCanStartAndEndWithoutRecording() {
        checkJustRide(largestText: false)
    }

    func testJustRideCanStartAndEndAtLargestText() {
        checkJustRide(largestText: true)
    }

    private func checkJustRide(largestText: Bool) {
        app.terminate()
        app.launchArguments = ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                               "-rideTracksEnabled", "NO", "-garageUITest", UUID().uuidString]
        if largestText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        }
        app.launch()
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 10))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        let justRide = app.buttons["justRideButton"]
        let list = app.collectionViews.firstMatch
        func find() -> Bool {
            reveal(justRide, in: list, attempts: 3) || reveal(justRide, in: list, up: false) || reveal(justRide, in: list)
        }
        XCTAssertTrue(find())
        justRide.tap()
        let reason = app.alerts["Location for Just ride"]
        if reason.waitForExistence(timeout: 3) { reason.buttons["Continue"].tap() }
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow While Using App"]
        let recording = app.alerts["Record this ride?"]
        if allow.waitForExistence(timeout: 3) {
            allow.tap()
            if !recording.waitForExistence(timeout: 5) {
                XCTAssertTrue(find())
                justRide.tap()
            }
        }
        XCTAssertTrue(recording.waitForExistence(timeout: 10))
        recording.buttons["Ride without recording"].tap()
        let end = app.buttons["endFreeRideButton"]
        XCTAssertTrue(end.waitForExistence(timeout: 10) && end.isHittable)
        XCTAssertTrue(app.descendants(matching: .any)["freeRideSpeed"].exists)
        capture(largestText ? "just-ride-largest" : "just-ride-normal")
        if largestText {
            app.buttons["freeRideDetailsButton"].tap()
            XCTAssertTrue(app.navigationBars["Ride details"].waitForExistence(timeout: 5))
            capture("just-ride-details-largest")
            XCTAssertTrue(app.descendants(matching: .any)["freeRideMetric-Distance"].exists)
            app.buttons["Done"].tap()
        }
        end.tap()
        let question = app.alerts["End this ride?"]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        question.buttons["End ride"].tap()
        let ended = app.alerts["Ride ended"]
        XCTAssertTrue(ended.waitForExistence(timeout: 10))
        XCTAssertTrue(ended.staticTexts["Ride ended — nothing was saved."].exists)
        ended.buttons["Done"].tap()
    }

    func testTheSpeakerButtonTurnsDirectionsOffAndOn() {
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 20))
        XCTAssertTrue(confirm.isHittable, "in sight without scrolling")
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 20))
        start.tap()
        let speaker = app.buttons["audioStatus"]
        XCTAssertTrue(speaker.waitForExistence(timeout: 20))
        XCTAssertTrue(speaker.label.hasPrefix("Audio"), speaker.label)
        speaker.tap()
        expectation(for: NSPredicate(format: "label == 'Spoken directions off'"), evaluatedWith: speaker)
        waitForExpectations(timeout: 5)
        speaker.tap()
        expectation(for: NSPredicate(format: "label BEGINSWITH 'Audio'"), evaluatedWith: speaker)
        waitForExpectations(timeout: 5)
        XCTAssertLessThan(app.buttons["repeatInstructionButton"].frame.maxX, app.buttons["cockpitToggle"].frame.minX)
        XCTAssertGreaterThan(app.buttons["stopButton"].frame.minX, app.buttons["roadBlockedButton"].frame.maxX)
    }

    func testCockpitToggleKeepsTheRideAndReturnsToMap() {
        paste("12.9716, 77.5946")
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm))
        confirm.tap()
        let start = app.buttons["startNavigationButton"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()

        let turn = app.descendants(matching: .any)["currentTurn"]
        let recenter = app.buttons["recenterMapButton"]
        let cockpit = app.buttons["cockpitToggle"]
        XCTAssertTrue(turn.waitForExistence(timeout: 5))
        XCTAssertTrue(turn.label.contains("Continue straight in"), turn.label)
        XCTAssertTrue(recenter.waitForExistence(timeout: 5))
        capture("ride-map-normal")
        for identifier in ["cockpitToggle", "repeatInstructionButton", "roadBlockedButton", "stopButton"] {
            let button = app.buttons[identifier]
            XCTAssertTrue(button.exists, identifier)
            XCTAssertGreaterThanOrEqual(button.frame.width, 60, identifier)
            XCTAssertGreaterThanOrEqual(button.frame.height, 60, identifier)
        }
        XCTAssertEqual(cockpit.label, "Show cockpit")
        cockpit.tap()
        XCTAssertEqual(cockpit.label, "Show map")
        XCTAssertTrue(turn.waitForExistence(timeout: 5))
        XCTAssertTrue(turn.isHittable, "the cue stays in view without scrolling")
        capture("ride-cockpit-normal")
        for identifier in ["cockpitToggle", "repeatInstructionButton", "roadBlockedButton", "stopButton"] {
            let button = app.buttons[identifier]
            XCTAssertGreaterThanOrEqual(button.frame.width, 60, identifier)
            XCTAssertGreaterThanOrEqual(button.frame.height, 60, identifier)
        }
        XCTAssertTrue(recenter.waitForNonExistence(timeout: 5), "Cockpit replaces the map")
        XCTAssertFalse(app.tabBars.firstMatch.isHittable, "Cockpit hides the tab bar")

        let stop = app.buttons["stopButton"]
        stop.tap()
        let endDialog = app.alerts["End this ride?"]
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["Cancel"].tap()
        XCTAssertTrue(endDialog.waitForNonExistence(timeout: 5))
        XCTAssertEqual(cockpit.label, "Show map", "Cancelling must leave cockpit mode active")
        XCTAssertTrue(turn.exists)
        XCTAssertTrue(stop.isEnabled)

        cockpit.tap()
        XCTAssertEqual(cockpit.label, "Show cockpit")
        XCTAssertTrue(recenter.waitForExistence(timeout: 5), "The map returns without ending the ride")
        XCTAssertTrue(turn.exists)
        stop.tap()
        XCTAssertTrue(endDialog.waitForExistence(timeout: 5))
        endDialog.buttons["End ride"].tap()
        XCTAssertTrue(app.textFields["searchField"].waitForExistence(timeout: 5))
    }

    func testSaveUseAndDeleteFavourite() {
        paste("12.9716, 77.5946")
        let toggle = app.switches["saveFavouriteToggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 10))
        XCTAssertTrue(reveal(toggle))
        XCTAssertTrue(turn(toggle, on: true))
        let label = app.textFields["labelField"]
        XCTAssertTrue(reveal(label, up: false))
        label.tap()
        if !app.keyboards.firstMatch.waitForExistence(timeout: 5) { label.tap() }
        let name = "Office\(Int.random(in: 1000...9999))"
        label.typeText(name)
        XCTAssertEqual(label.value as? String, name)
        label.typeText("\n")
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(reveal(confirm))
        confirm.tap()
        let cancelPreview = app.buttons["cancelPreviewButton"]
        XCTAssertTrue(cancelPreview.waitForExistence(timeout: 5))
        cancelPreview.tap()

        let favourite = app.buttons["favourite-\(name)"]
        XCTAssertTrue(reveal(favourite, in: app.collectionViews.firstMatch))
        favourite.tap()
        XCTAssertTrue(app.buttons["cancelDestinationButton"].waitForExistence(timeout: 3))
        app.buttons["cancelDestinationButton"].tap()

        XCTAssertTrue(reveal(favourite, in: app.collectionViews.firstMatch))
        app.buttons["options-\(name)"].tap()
        app.buttons["Remove from favourites"].tap()
        XCTAssertTrue(favourite.waitForNonExistence(timeout: 5))
    }

    /// Regression: one test frame used to start a hidden session that locked the panel.
    func testDiagnosticTestFramesDoNotLockThePanel() {
        openDiagnostics(in: app)
        let left = app.buttons["test-Left 250 m"]
        let right = app.buttons["test-Right 250 m"]
        XCTAssertTrue(reveal(left))
        left.tap()
        XCTAssertTrue(right.isEnabled)
        right.tap()
        let clear = app.buttons["clearDashboardButton"]
        XCTAssertTrue(reveal(clear))
        XCTAssertTrue(clear.isEnabled)
        clear.tap()
        let expired = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == 'Expired'"), object: clear)
        XCTAssertEqual(XCTWaiter.wait(for: [expired], timeout: 10), .completed)
        XCTAssertTrue(reveal(left, up: false))
        XCTAssertTrue(left.isEnabled, "panel stays usable after the frame expires")
        left.tap()
        let rows = app.descendants(matching: .any).matching(identifier: "recentFrame")
        for _ in 0..<4 where rows.count < 3 { app.swipeUp() }
        XCTAssertEqual(rows.count, 3)
    }

    /// Not with a pinch: that is as large as the map, and a finger can land on the tab bar.
    func testTheMapTakesTouches() {
        XCTAssertTrue(app.buttons["recenterMapButton"].waitForExistence(timeout: 10))
        let place = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
        for _ in 0..<2 {
            place.doubleTap()
            place.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.32)))
        }
        XCTAssertTrue(app.buttons["recenterMapButton"].waitForExistence(timeout: 10))
        XCTAssertEqual(app.state, .runningForeground)
    }

    func testMapTabOffersLongPressAndRecentre() {
        let mapPick = app.buttons["mapPickButton"]
        revealDestinationChip(mapPick)
        XCTAssertTrue(mapPick.isEnabled)
        mapPick.tap()
        XCTAssertEqual(app.buttons["Resize ride planning panel"].value as? String, "Compact")
        XCTAssertTrue(app.staticTexts["Long-press to set a destination"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["recenterMapButton"].isHittable)
    }

    func testCustomStatusControlsEnableWithToggle() {
        openDiagnostics(in: app)
        let toggle = app.switches["customStatusToggle"]
        XCTAssertTrue(reveal(toggle))
        let raw = app.textFields["customRawBytes"]
        for _ in 0..<3 where !raw.exists { app.swipeUp() }
        XCTAssertTrue(raw.waitForExistence(timeout: 5))
        XCTAssertFalse(raw.isEnabled)
        XCTAssertTrue(reveal(toggle, up: false))
        XCTAssertTrue(turn(toggle, on: true))
        XCTAssertTrue(reveal(raw))
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: raw)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 5), .completed)
    }

    func testRideSettingsAndShortcutsAreReachable() {
        let home = app.buttons["shortcut-Home"]
        XCTAssertTrue(reveal(home, in: app.collectionViews.firstMatch, up: false))
        XCTAssertTrue(home.isEnabled, "an unset Home now opens shortcut setup")
        home.tap()
        XCTAssertTrue(app.navigationBars["Set Home"].waitForExistence(timeout: 5), "the launch fixture has no saved Home")
        XCTAssertTrue(app.textFields["shortcutSearchField"].exists)
        app.buttons["cancelShortcutSetupButton"].tap()
        openRideSettings(in: app, section: .audio)
        let voice = app.switches["voiceToggle"]
        XCTAssertTrue(voice.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["testAudioButton"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        openSettingsSection(in: app, section: .routes)
        XCTAssertTrue(reveal(app.switches["avoidTollsToggle"]))
        app.navigationBars.buttons.firstMatch.tap()
        openSettingsSection(in: app, section: .advanced)
        let simulation = app.switches["settingsSimulationToggle"]
        XCTAssertTrue(reveal(simulation, attempts: 16), "Simulation is in Ride settings")
        app.buttons["Done"].tap()
    }

    func testHandlebarButtonsCanBeChangedAndPutBack() {
        openRideSettings(in: app, section: .display)
        let link = app.buttons["handlebarButtonsLink"]
        XCTAssertTrue(reveal(link))
        link.tap()
        let last = app.descendants(matching: .any)["lastHandlebarButton"].firstMatch
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        XCTAssertTrue(last.label.contains("None yet"), last.label)
        let picker = app.descendants(matching: .any)["handlebarAction-key.n-short"].firstMatch
        XCTAssertTrue(reveal(picker))
        XCTAssertEqual(picker.label, "N key, Repeat the direction")
        picker.tap()
        XCTAssertTrue(app.buttons["Nothing"].waitForExistence(timeout: 5))
        app.buttons["Nothing"].firstMatch.tap()
        let reset = app.buttons["handlebarResetButton"]
        XCTAssertTrue(reveal(reset))
        XCTAssertTrue(reset.isEnabled)
        reset.tap()
        expectation(for: NSPredicate(format: "isEnabled == false"), evaluatedWith: reset)
        waitForExpectations(timeout: 5)
        XCTAssertTrue(reveal(picker, up: false))
        XCTAssertEqual(picker.label, "N key, Repeat the direction")
    }

    func testDiagnosticLogCanBePreviewedBeforeSharing() {
        openRideSettings(in: app, section: .advanced)
        let link = app.buttons["shareLogButton"]
        XCTAssertTrue(reveal(link))
        link.tap()
        XCTAssertTrue(app.staticTexts["diagnosticLogPreview"].waitForExistence(timeout: 5))
        XCTAssertTrue(reveal(app.buttons["sharePreparedLogButton"]))
        app.buttons["Done"].tap()
    }

    func testConsolePresetRequiresConfirmation() {
        openDiagnostics(in: app)
        let link = app.buttons["bluetoothConsoleLink"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        let preset = app.buttons["Missed call from TEST"]
        for _ in 0..<4 where !preset.exists { app.swipeUp() }
        XCTAssertTrue(preset.waitForExistence(timeout: 5))
        preset.tap()
        let confirmation = app.alerts["Send this experiment?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        confirmation.buttons["Send"].tap()
        for _ in 0..<4 where !app.textViews["consoleHex"].exists && !app.textFields["consoleHex"].exists { app.swipeDown() }
        let hex = app.textViews["consoleHex"].exists ? app.textViews["consoleHex"] : app.textFields["consoleHex"]
        XCTAssertTrue((hex.value as? String ?? "").hasPrefix("01 04 54 45 53 54"))
        let attempt = app.staticTexts["Bike not connected."]
        for _ in 0..<6 where !attempt.exists { app.swipeUp() }
        XCTAssertTrue(attempt.waitForExistence(timeout: 5), "tapping sent it; the simulator has no bike")
    }

    func testManualChecklistSendsAndRecordsResults() {
        openDiagnostics(in: app)
        let link = app.buttons["manualChecklistLink"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.navigationBars["Manual checklist"].waitForExistence(timeout: 10))
        let send = app.buttons["Turn right, 300 m"].firstMatch
        XCTAssertTrue(reveal(send, attempts: 20))
        send.tap()
        let confirmation = app.alerts["Send this experiment?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        confirmation.buttons["Send"].tap()
        let outcome = app.segmentedControls["outcome.nav.turn"]
        XCTAssertTrue(reveal(outcome))
        outcome.buttons["Nothing"].tap()
        XCTAssertTrue(outcome.buttons["Nothing"].isSelected)
        let last = app.staticTexts["checklistLast"]
        XCTAssertTrue(reveal(last, up: false, attempts: 20))
        XCTAssertEqual(last.label, "Last: Bike not connected.", "tapping sent it; the simulator has no bike")
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH '1 of '")).firstMatch.exists)
    }

    func testBikeCheckWaitsForTheBikeAndTheRider() {
        app.buttons["Bike"].tap()
        let bikeScreenshot = XCTAttachment(screenshot: app.screenshot())
        bikeScreenshot.name = "bike"
        bikeScreenshot.lifetime = .keepAlways
        add(bikeScreenshot)
        let link = app.buttons["bikeSetupLink"]
        XCTAssertTrue(reveal(link, attempts: 15))
        link.tap()
        XCTAssertTrue(app.staticTexts["Step 1 of 9: Park safely"].waitForExistence(timeout: 5))
        app.buttons["setupNext"].tap()
        XCTAssertTrue(app.staticTexts["Step 2 of 9: Connect"].waitForExistence(timeout: 5))
        app.buttons["setupNext"].tap()
        XCTAssertTrue(app.staticTexts["Connect to the bike on the Bike tab first."].waitForExistence(timeout: 5),
                      "no step is skipped without a connected bike")
    }

    func testBikeAndCheckRemainReachableAtLargestTextSize() {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCTAssertTrue(app.buttons["Bike"].waitForExistence(timeout: 20))
        app.buttons["Bike"].tap()
        let phoneOnly = app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'without a connected bike'")).firstMatch
        XCTAssertTrue(phoneOnly.waitForExistence(timeout: 10))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "bike-large-text"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let link = app.buttons["bikeSetupLink"]
        XCTAssertTrue(reveal(link, attempts: 15))
        link.tap()
        let next = app.buttons["setupNext"]
        XCTAssertTrue(reveal(next))
        let check = XCTAttachment(screenshot: app.screenshot())
        check.name = "bike-check-large-text"
        check.lifetime = .keepAlways
        add(check)
        next.tap()
        XCTAssertTrue(app.staticTexts["Step 2 of 9: Connect"].waitForExistence(timeout: 5))
    }

    func testSettingsOfferVoiceHistoryAndRecoveryChoices() {
        openRideSettings(in: app, section: .audio)
        XCTAssertTrue(app.segmentedControls["voiceStylePicker"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        openSettingsSection(in: app, section: .privacy)
        let recovery = app.switches["recoveryToggle"]
        for _ in 0..<8 where !recovery.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(openDisclosure(recovery, alert: app.alerts["Keep interrupted rides?"]), "turning it on explains first")
        app.alerts.buttons["Cancel"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        openSettingsSection(in: app, section: .help)
        let support = app.descendants(matching: .any)["supportLink"]
        for _ in 0..<4 where !support.exists { app.swipeUp() }
        XCTAssertTrue(support.exists, "Apple wants a way to reach the developer in the app")
        let oldHistory = app.switches["historyToggle"]
        for _ in 0..<3 where !oldHistory.exists { app.swipeUp() }
        XCTAssertFalse(oldHistory.exists, "Ride history no longer has an inline switch in Ride settings")
        app.buttons["Done"].tap()

        let history = app.buttons["History"]
        XCTAssertTrue(history.waitForExistence(timeout: 5))
        history.tap()
        let historySettings = app.buttons["historySettingsButton"]
        XCTAssertTrue(historySettings.waitForExistence(timeout: 5))
        XCTAssertFalse(app.switches["historyTabToggle"].exists, "History settings are not inline")
        historySettings.tap()
        XCTAssertTrue(app.switches["historyTabToggle"].waitForExistence(timeout: 5))
    }

    /// The test runner is a separate process from the same developer team, like the
    /// Share extension, so this exercises the real cross-app hand-off.
    func testSharedLinkFromAnotherProcessOpensConfirmation() {
        app.terminate()
        UIPasteboard(name: UIPasteboard.Name("com.n250ride.share-inbox"), create: true)?
            .setValue("Lalbagh https://maps.apple.com/?ll=12.9498,77.5866&q=Lalbagh", forPasteboardType: "public.utf8-plain-text")
        app.launch()
        XCTAssertTrue(app.buttons["cancelDestinationButton"].waitForExistence(timeout: 15))
        XCTAssertEqual(app.textFields["labelField"].value as? String, "Lalbagh")
        app.buttons["cancelDestinationButton"].tap()
    }
}

@MainActor
final class RideTabUITests: XCTestCase {
    /// A list keeps only what is on the screen, so each favourite has to ask its own questions.
    func testAFavouriteFarDownTheListCanBeRenamedAndMadeHome() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-savedPlaces", "{}", "-favourites", favourites(10...39)]
        app.launch()
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 20))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }

        let options = app.buttons["options-Place 39"]
        for _ in 0..<15 where !options.isHittable { app.collectionViews.firstMatch.swipeUp() }
        XCTAssertFalse(app.buttons["shortcut-Home"].exists, "the top of the list is far away")
        app.buttons["options-Place 38"].tap()
        app.buttons["Set as Home"].tap()
        XCTAssertTrue(app.buttons["Set as Home"].waitForNonExistence(timeout: 20))
        options.tap()
        app.buttons["Set as Home"].tap()
        let replace = app.alerts["Replace shortcut?"]
        XCTAssertTrue(replace.waitForExistence(timeout: 20))
        replace.buttons["Replace Home"].tap()
        XCTAssertTrue(replace.waitForNonExistence(timeout: 20))

        options.tap()
        app.buttons["Rename"].tap()
        let rename = app.alerts["Rename favourite"]
        XCTAssertTrue(rename.waitForExistence(timeout: 20))
        XCTAssertEqual(rename.textFields.firstMatch.value as? String, "Place 39")
        rename.textFields.firstMatch.typeText(" by the lake")
        rename.buttons["Save"].tap()
        XCTAssertTrue(app.buttons["favourite-Place 39 by the lake"].waitForExistence(timeout: 20))
    }

    /// Taps that come while the list still moves belong to a row that may be gone.
    func testStopsCanBeRemovedWithManyQuickTaps() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-savedPlaces", "{}", "-favourites", favourites(10...12)]
        app.launch()
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        let stops = app.buttons["stopsLink"]
        XCTAssertTrue(stops.waitForExistence(timeout: 20))
        stops.tap()
        for place in 10...12 {
            let add = app.buttons["addStop-Place \(place)"]
            XCTAssertTrue(add.waitForExistence(timeout: 20))
            add.tap()
        }
        XCTAssertTrue(app.buttons["removeStop-2"].waitForExistence(timeout: 20))
        app.buttons["removeStop-0"].tap(withNumberOfTaps: 5, numberOfTouches: 1)
        XCTAssertTrue(app.buttons["removeStop-2"].waitForNonExistence(timeout: 20))
        XCTAssertEqual(app.state, .runningForeground)
    }

    func testStopsOfferBothDirectionsAndKeepTheirOrder() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-savedPlaces", "{}", "-favourites", favourites(10...11)]
        app.launch()
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9716,77.5946&name=Office")!)
        let stops = app.buttons["stopsLink"]
        XCTAssertTrue(stops.waitForExistence(timeout: 20))
        for _ in 0..<16 where !stops.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(stops.isHittable)
        stops.tap()
        for place in 10...11 {
            let add = app.buttons["addStop-Place \(place)"]
            for _ in 0..<16 where !add.isHittable { app.swipeUp(velocity: .slow) }
            XCTAssertTrue(add.isHittable)
            add.tap()
        }
        let count = app.staticTexts["stopCount"]
        for _ in 0..<16 where !count.exists { app.swipeDown(velocity: .slow) }
        XCTAssertTrue(count.exists, app.debugDescription)
        XCTAssertTrue(count.label.contains("2 of 8 stops"))
        let firstMove = app.buttons["moveStopDown-0"]
        for _ in 0..<16 where !firstMove.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(firstMove.isHittable)
        firstMove.tap()
        for _ in 0..<16 where !app.buttons["moveStopUp-1"].isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(app.staticTexts["stopName-1"].label.contains("Place 10"))
        app.buttons["moveStopUp-1"].tap()
        XCTAssertTrue(app.staticTexts["stopName-0"].label.contains("Place 10"))
    }

    private func favourites(_ numbers: ClosedRange<Int>) -> String {
        let saved = numbers.map { "{\"id\":\"\(UUID())\",\"label\":\"Place \($0)\",\"coordinate\":{\"latitude\":12.\($0),\"longitude\":77.5}}" }
        return "<" + Data("{\"items\":[\(saved.joined(separator: ","))]}".utf8).map { String(format: "%02x", $0) }.joined() + ">"
    }

    func testAnInvitationOpenedOnTheFirstLaunchWaitsForTheIntroduction() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "NO", "-favourites", "{}", "-simulationMode", "NO", "-disableLiveActivity", "YES"]
        app.launch()
        let next = app.buttons["onboardingContinue"]
        XCTAssertTrue(next.waitForExistence(timeout: 20))
        app.open(URL(string: "n250ride://group#AAECAwQFBgcICQoLDA0ODw")!)
        let join = app.buttons["joinGroupButton"]
        XCTAssertFalse(join.waitForExistence(timeout: 3))
        XCTAssertTrue(next.isHittable, "the introduction stays")
        next.tap()
        next.tap()
        XCTAssertFalse(XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch.waitForExistence(timeout: 2),
                       "finishing the introduction must not ask for location")
        XCTAssertTrue(join.waitForExistence(timeout: 20), "then the invitation")
        XCTAssertTrue(app.buttons["declineGroupButton"].exists, "joining remains an explicit choice")
        app.resetAuthorizationStatus(for: .location)
    }

    func testIntroductionCanGoBackOrBeSkipped() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "NO", "-favourites", "{}", "-simulationMode", "NO", "-disableLiveActivity", "YES"]
        app.launch()
        let next = app.buttons["onboardingContinue"]
        XCTAssertTrue(next.waitForExistence(timeout: 20))
        next.tap()
        XCTAssertTrue(app.staticTexts["What the app asks for"].waitForExistence(timeout: 5))
        app.buttons["onboardingBack"].tap()
        XCTAssertTrue(app.staticTexts["Directions made for riding"].waitForExistence(timeout: 5))
        app.buttons["onboardingSkip"].tap()
        XCTAssertTrue(app.buttons["Resize ride planning panel"].waitForExistence(timeout: 20))
        XCTAssertFalse(XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch.waitForExistence(timeout: 2))
    }

    func testJustRideExplainsLocationBeforeAsking() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES",
                                "-savedPlaces", "{}", "-favourites", "{}"]
        app.launch()
        let resize = app.buttons["Resize ride planning panel"]
        XCTAssertTrue(resize.waitForExistence(timeout: 20))
        for _ in 0..<3 where resize.value as? String != "Expanded" { resize.tap() }
        let justRide = app.buttons["justRideButton"]
        for _ in 0..<8 where !justRide.isHittable { app.collectionViews.firstMatch.swipeUp(velocity: .slow) }
        for _ in 0..<8 where !justRide.isHittable { app.collectionViews.firstMatch.swipeDown(velocity: .slow) }
        XCTAssertTrue(justRide.isHittable, app.debugDescription)
        justRide.tap()
        let explanation = app.alerts["Location for Just ride"]
        XCTAssertTrue(explanation.waitForExistence(timeout: 5))
        explanation.buttons["Not now"].tap()
        XCTAssertFalse(XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch.waitForExistence(timeout: 2))
        XCTAssertFalse(app.buttons["endFreeRideButton"].exists)
        app.resetAuthorizationStatus(for: .location)
    }

    func testADeniedLocationIsExplainedAfterAskingForRoutes() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "NO", "-disableLiveActivity", "YES"]
        app.launch()
        let accept = app.buttons["acceptTermsButton"]
        if accept.waitForExistence(timeout: 10) { accept.tap() }
        XCUIDevice.shared.system.open(URL(string: "n250ride://open?ll=12.9507,77.5848&name=Lalbagh")!)
        let confirm = app.buttons["confirmDestinationButton"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 20))
        confirm.tap()
        let deny = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons.matching(
            NSPredicate(format: "label BEGINSWITH 'Don'")).firstMatch
        XCTAssertTrue(deny.waitForExistence(timeout: 20))
        deny.tap()
        let error = app.staticTexts["routeError"]
        XCTAssertTrue(error.waitForExistence(timeout: 10), "the planner must not come back without a reason")
        app.resetAuthorizationStatus(for: .location)
    }

    func testDiagnosticsIsAParkedDestinationInAdvancedSettings() {
        continueAfterFailure = false
        let app = XCUIApplication()
        // The choice of an older version, which showed a fourth tab.
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-diagnosticsTabEnabled", "YES"]
        app.launch()
        let tabs = app.tabBars.firstMatch
        XCTAssertTrue(tabs.waitForExistence(timeout: 5))
        XCTAssertEqual(tabs.buttons.count, 3)
        XCTAssertTrue(tabs.buttons["Ride"].exists && tabs.buttons["Bike"].exists && tabs.buttons["History"].exists)
        openDiagnostics(in: app)
        XCTAssertTrue(app.buttons["bluetoothConsoleLink"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["diagnosticsLink"].waitForExistence(timeout: 5), "back in the settings")
    }

    func testUnifiedHistorySettingsKeepRecordingConsent() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-hasCompletedOnboarding", "YES", "-simulationMode", "YES", "-disableLiveActivity", "YES",
                                "-rideTracksEnabled", "NO"]
        app.launch()

        app.buttons["History"].tap()
        let settings = app.buttons["historySettingsButton"]
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["historyRecapsLink"].exists)
        XCTAssertFalse(app.switches["historyTabToggle"].exists)
        XCTAssertFalse(app.switches["trackRecordingToggle"].exists)
        XCTAssertEqual(app.switches.count, 0, "History must not show inline switches")
        settings.tap()

        XCTAssertTrue(app.switches["historyTabToggle"].waitForExistence(timeout: 5))
        let recording = app.switches["trackRecordingToggle"]
        for _ in 0..<4 where !recording.isHittable { app.swipeUp() }
        XCTAssertTrue(recording.waitForExistence(timeout: 5))
        XCTAssertEqual(recording.value as? String, "0")
        let disclosure = app.alerts["Record GPS tracks?"]
        XCTAssertTrue(openDisclosure(recording, alert: disclosure))
        disclosure.buttons["Cancel"].tap()
        XCTAssertEqual(recording.value as? String, "0", "Cancelling must not enable GPS recording")
    }
}

@MainActor
private func openDiagnostics(in app: XCUIApplication) {
    openRideSettings(in: app, section: .advanced)
    let link = app.buttons["diagnosticsLink"]
    for _ in 0..<12 where !(link.exists && link.isHittable) { app.swipeUp(velocity: .slow) }
    XCTAssertTrue(link.isHittable)
    link.tap()
    XCTAssertTrue(app.navigationBars["Diagnostics"].waitForExistence(timeout: 5))
}
