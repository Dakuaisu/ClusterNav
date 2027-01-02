import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct SavedPlaceShortcutTests {
    @Test func queuedRequestWaitsForForegroundAndRunsOnce() {
        let h = RideHarness()
        let handoff = SavedPlaceShortcutHandoff()
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        h.model.selectedTab = .bike
        handoff.enqueue(.home)

        #expect(handoff.consumeIfActive(false, model: h.model).isEmpty)
        #expect(handoff.pending == [.home] && h.spy.routeRequests == 0)
        #expect(handoff.consumeIfActive(true, model: h.model).isEmpty)
        #expect(handoff.pending.isEmpty && h.model.selectedTab == .ride)
        #expect(h.spy.routeRequests == 1 && h.spy.started == 0 && h.spy.committed.isEmpty)
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview(let destination) = h.model.stage else {
            Issue.record("Expected a route preview")
            return
        }
        #expect(destination.label == "Home" && !h.model.isRiding)
        #expect(handoff.consumeIfActive(true, model: h.model).isEmpty)
        #expect(h.spy.routeRequests == 1 && h.spy.started == 0)
    }

    @Test func aFavouriteOpensItsPreview() throws {
        let h = RideHarness()
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: true)
        h.model.cancelRouteOperation()
        h.wait()
        let handoff = SavedPlaceShortcutHandoff()
        handoff.enqueue(favourite: try #require(h.model.favourites.items.first?.id))
        #expect(handoff.consumeIfActive(false, model: h.model).isEmpty && h.spy.routeRequests == 1)
        #expect(handoff.consumeIfActive(true, model: h.model).isEmpty && h.spy.routeRequests == 2 && h.spy.started == 0)
        handoff.enqueue(favourite: UUID())
        #expect(handoff.consumeIfActive(true, model: h.model).count == 1)
    }

    /// A shortcut the rider made remembers which place it opens by this number.
    @Test func movingHomeKeepsShortcutsToIt() throws {
        let h = RideHarness()
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        let before = h.model.places.home?.id
        h.model.setShortcut(.home, label: "Home", coordinate: h.fuel.coordinate)
        #expect(h.model.places.home?.id == before && h.model.places.home?.coordinate == h.fuel.coordinate)
        h.model.setShortcut(.work, label: "Work", coordinate: h.office)
        #expect(h.model.places.work?.id != before)
        h.model.propose(h.fuel.coordinate, label: "Gym")
        h.model.confirmDestination(label: "Gym", saveAsFavourite: true)
        let gym = try #require(h.model.favourites.items.first)
        h.model.setShortcut(.work, label: "Gym", coordinate: h.office)
        #expect(!h.model.spokenPlaces.contains { $0.id == gym.id } && h.model.savedPlace(gym.id) == gym)
    }

    @Test func missingPlacesGiveGuidanceWithoutRequests() {
        let h = RideHarness()
        let handoff = SavedPlaceShortcutHandoff()
        handoff.enqueue(.home)
        handoff.enqueue(.work)
        let messages = handoff.consumeIfActive(true, model: h.model)
        #expect(messages.count == 2)
        #expect(messages[0].contains("Set Home") && messages[1].contains("Set Work"))
        #expect(handoff.pending.isEmpty && h.spy.routeRequests == 0)
        #expect(h.model.stage == .choosing)
    }

    @Test func workOpensPreviewWithoutStarting() {
        let h = RideHarness()
        h.model.setShortcut(.work, label: "Office", coordinate: h.office)
        #expect(h.model.previewSavedPlace(.work) == nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview(let destination) = h.model.stage else {
            Issue.record("Expected a route preview")
            return
        }
        #expect(destination.label == "Office" && h.spy.started == 0 && h.spy.committed.isEmpty)
    }

    @Test func busyStagesDoNotReplaceTheCurrentRoute() {
        let h = RideHarness()
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        h.model.propose(h.office, label: "Other")
        let confirming = h.model.stage
        #expect(h.model.previewSavedPlace(.home)?.contains("current route") == true)
        #expect(h.model.stage == confirming && h.spy.routeRequests == 0)
        h.model.confirmDestination(label: "Other", saveAsFavourite: false)
        let requesting = h.model.stage
        #expect(h.model.previewSavedPlace(.home) != nil && h.model.stage == requesting)
        h.spy.pendingRoute?(.success(h.spy.options))
        let preview = h.model.stage
        #expect(h.model.previewSavedPlace(.home) != nil && h.model.stage == preview)
        h.model.startNavigation()
        let riding = h.model.stage
        #expect(h.model.previewSavedPlace(.home) != nil && h.model.stage == riding)
        #expect(h.spy.routeRequests == 1 && h.spy.started == 1)
    }

    @Test func failedRouteMayBeReplaced() {
        let h = RideHarness()
        h.model.setShortcut(.work, label: "Work", coordinate: h.office)
        h.model.propose(h.office, label: "Other")
        h.model.confirmDestination(label: "Other", saveAsFavourite: false)
        h.spy.pendingRoute?(.failure(.network))
        guard case .failed = h.model.stage else {
            Issue.record("Expected route failure")
            return
        }
        h.wait()
        #expect(h.model.previewSavedPlace(.work) == nil)
        #expect(h.spy.routeRequests == 2 && h.spy.started == 0)
    }

    @Test func unfinishedRecoveryIsNotOverwritten() {
        let first = RideHarness()
        first.model.recovery.setEnabled(true)
        first.model.setShortcut(.home, label: "Home", coordinate: first.office)
        first.startRide()
        let restarted = RideHarness(storage: first.storage, defaults: first.defaults)
        #expect(restarted.model.recoveryOffer != nil)
        #expect(restarted.model.previewSavedPlace(.home)?.contains("unfinished ride") == true)
        #expect(restarted.model.recoveryOffer != nil && restarted.model.stage == .choosing)
        #expect(restarted.spy.routeRequests == 0 && restarted.spy.started == 0)
    }

    // MARK: Riding by voice

    private func ask(_ ride: SavedPlaceShortcutHandoff.Ride, _ h: RideHarness) -> [String] {
        let handoff = SavedPlaceShortcutHandoff()
        handoff.enqueue(ride: ride)
        #expect(handoff.consumeIfActive(false, model: h.model).isEmpty && handoff.ride == ride, "waits for the app to be in front")
        return handoff.consumeIfActive(true, model: h.model)
    }

    @Test func ridingHomeStartsByItself() {
        let h = RideHarness()
        #expect(ask(.home, h).count == 1 && !h.model.startsWhenReady, "no Home yet")
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        #expect(ask(.home, h).isEmpty && h.spy.requests.last?.target == h.office)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.isRiding && h.spy.started == 1)
        #expect(ask(.home, h).count == 1, "already riding")
    }

    @Test func aRouteThatFailsOrIsCancelledDoesNotStartLater() {
        let h = RideHarness()
        h.model.setShortcut(.work, label: "Work", coordinate: h.office)
        #expect(h.model.spokenPlaces.map(\.label) == ["Work"])
        #expect(ask(.favourite(h.model.places.work!.id), h).isEmpty)
        h.spy.pendingRoute?(.failure(.network))
        h.model.cancelDestination()
        h.wait()
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview = h.model.stage else { Issue.record("Start is a tap again"); return }
    }

    @Test func aPlaceSiriLookedUpIsOnlyShown() async throws {
        let h = RideHarness()
        h.model.lookUpPlace = { Favourite(label: $0, coordinate: h.fuel.coordinate) }
        let place = try #require(await h.model.placeByName("Nandi Hills"))
        #expect(ask(.place(place), h).isEmpty)
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview = h.model.stage else { Issue.record("expected the preview"); return }
        #expect(h.spy.started == 0)
    }

    @Test func siriPromisesARouteOnlyWhenItCanBeShown() async {
        let h = RideHarness(), handoff = SavedPlaceShortcutHandoff()
        var searches = 0
        h.model.lookUpPlace = { name in
            searches += 1
            return name == "Nandi Hills" ? Favourite(label: name, coordinate: h.fuel.coordinate) : nil
        }
        #expect(await h.model.showRouteByVoice(to: "Nowhere", handoff: handoff) == "I couldn't find Nowhere." && handoff.ride == nil)
        #expect(await h.model.showRouteByVoice(to: "Nandi Hills", handoff: handoff) == "Here's the route to Nandi Hills.")
        #expect(handoff.consumeIfActive(true, model: h.model).isEmpty && searches == 2)
        #expect(await h.model.showRouteByVoice(to: "Nandi Hills", handoff: handoff).hasPrefix("Finish or cancel the current route"))
        #expect(handoff.ride == nil && searches == 2)
    }

    @Test func anotherSearchIsNotReadOutAsFuel() async {
        let h = RideHarness(), finder = FakeStopFinder()
        h.startRide()
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.model.stopSearcher.finder = finder
        h.emit()
        finder.holdPlaces = true
        async let answer = h.model.findFuelByVoice()
        while finder.heldPlaces == nil { await Task.yield() }
        finder.holdPlaces = false
        finder.found = []
        h.model.findStops(.rest)
        #expect(await answer == "The search for fuel was stopped.")
    }

    /// iOS may have paused the app meanwhile, and nothing that was due has run.
    @Test func theStatusIsWorkedOutWhenSiriAsks() {
        let h = RideHarness()
        h.startRide()
        h.emit()
        let arrival = h.clock.wallNow.addingTimeInterval(600).formatted(date: .omitted, time: .shortened)
        #expect(h.model.spokenRideStatus() == "4.0 km to Office, arriving at \(arrival). In 300 metres, turn left.")
        h.clock.advance(by: .seconds(60))
        #expect(h.model.spokenRideStatus() == h.model.health.primary.message && !h.model.health.directionEligible)
        h.model.stopNavigation()
        h.model.startFreeRide()
        h.clock.advance(by: .seconds(600))
        #expect(h.model.spokenRideStatus() == "You've ridden 0 m in 10 min.")
    }

    @Test func siriSaysSentOnlyWhenTheGroupHasIt() async throws {
        let h = RideHarness(), group = h.model.group
        group.name = "Asha"
        h.groupTransport.reachable = false
        h.model.startGroup()
        #expect(group.connection == .connecting)
        async let answer = h.model.tellGroupByVoice(.fuel)
        while !group.noteIsWaiting { await Task.yield() }
        h.groupTransport.reachable = true
        h.groupTransport.onOpen?()
        #expect(await answer == "Sent to your group.", "it was only a moment away")

        h.groupTransport.answers = false
        group.say(.help)
        #expect(await h.model.tellGroupByVoice(.wait) == "Your call for help hasn't got out yet, so I didn't send that.")
        h.groupTransport.answers = true
        h.wait(12)
        #expect(!group.noteIsWaiting)

        h.groupTransport.reachable = false
        h.groupTransport.onClose?(nil)
        let asked = ContinuousClock.now
        #expect(await h.model.tellGroupByVoice(.wait) == "No connection. It will be sent if you're back online soon.")
        #expect(ContinuousClock.now - asked < .milliseconds(500), "nothing to wait for")
    }

    @Test func siriSaysThatTheBikeMayHaveBeenMoved() {
        let h = RideHarness()
        h.model.parked.save(LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow), manual: true)
        #expect(!h.model.showParkedBike().contains("moved"))
        h.spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: h.fuel.coordinate, horizontalAccuracy: 5, timestamp: h.clock.wallNow),
                                    measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        #expect(h.model.showParkedBike().hasPrefix("Your bike is 2.5 km to the north"))
        h.model.parked.bikeConnected()
        #expect(h.model.showParkedBike().hasSuffix("The bike has connected since then, so it may have moved."))
    }

    @Test func justRideAsksForLocationWithoutARoutePreviewError() {
        let h = RideHarness()
        h.model.locationAuthorization = { .notDetermined }
        #expect(h.model.rideByVoice(.free) == nil)
        #expect(h.model.asksForFreeRideLocation)
    }

    @Test func justRidingAndEndingByVoice() {
        let h = RideHarness()
        #expect(h.model.endRideByVoice() == AppModel.notRiding && h.model.blockRoadByVoice().english == AppModel.notRiding)
        #expect(ask(.free, h).isEmpty && h.model.freeRide != nil)
        #expect(h.model.blockRoadByVoice().english == AppModel.notRiding)
        #expect(h.model.endRideByVoice() == "Ride ended." && h.model.freeRide == nil)
    }

    @Test func aBlockedRoadAndFuelByVoice() async {
        let h = RideHarness()
        h.startRide()
        #expect(h.model.blockRoadByVoice().english.hasPrefix("I can't"))
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        let finder = FakeStopFinder()
        h.model.stopSearcher.finder = finder
        h.emit()
        finder.found = [StopCandidate(name: "Indian Oil", coordinate: FakeDirections.point(h.office, x: 0, y: 3_000))]
        finder.seconds = finder.found!.reduce(into: [:]) { $0["\($1.coordinate.latitude),\($1.coordinate.longitude)"] = 700 }
        finder.direct = 600
        let answer = await h.model.findFuelByVoice()
        #expect(answer.contains("Indian Oil"), "\(answer)")
        h.wait()
        #expect(h.model.blockRoadByVoice().english.hasPrefix("Looking") && h.model.blocked.count == 1)
        #expect(h.spy.rerouteRequests.count == 1)
    }
}
