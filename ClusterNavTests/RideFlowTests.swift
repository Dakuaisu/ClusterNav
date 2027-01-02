import CoreBluetooth
import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

/// The production AppModel on virtual time with a spy provider and temporary storage.
@MainActor
final class RideHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let spy = SpyProvider()
    let storage: URL
    let defaults: UserDefaults
    let calls = FakeCalls()
    let speech = FakeSpeech()
    let audio = FakeAudio()
    let parking = FakeParkingLocator()
    let connectivity = FakeConnectivity()
    final class Widgets {
        var published: [WidgetSnapshot] = []
        var succeeds = true
    }
    let widgets = Widgets()
    let groupTransport: FakeGroupTransport
    let model: AppModel
    let office = Coordinate(latitude: 12.9716, longitude: 77.5946)!
    let fuel = Favourite(label: "Fuel", coordinate: Coordinate(latitude: 12.95, longitude: 77.60)!)

    init(storage: URL = TestStorage.directory(), defaults: UserDefaults? = nil, activities: FakeActivitySink? = nil,
         relay: FakeRelay = FakeRelay(), onDeviceRouter: OnDeviceRouter? = nil, mapPacks: (any MapPackSource)? = nil,
         makeMapSurface: OfflineMapController.MakeSurface? = nil, roadAlertQuery: RoadAlerts.Query? = nil) {
        groupTransport = FakeGroupTransport(relay: relay)
        relay.clock = relay.clock ?? timers.clock
        self.storage = storage
        self.defaults = defaults ?? UserDefaults(suiteName: "RideHarness-\(UUID())")!
        model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                         liveNavigationAuthorized: false, provenStatusProfile: nil,
                                                         groupRelayHost: "relay.test"),
                         defaults: self.defaults, provider: spy,
                         dependencies: .virtual(timers, storage: storage, calls: calls, speech: speech, audio: audio,
                                                activities: activities, parking: parking, groupTransport: groupTransport,
                                                connectivity: connectivity,
                                                publishWidgets: { [widgets] in widgets.published.append($0); return widgets.succeeds },
                                                onDeviceRouter: onDeviceRouter, mapPacks: mapPacks,
                                                 makeMapSurface: makeMapSurface, roadAlertQuery: roadAlertQuery))
        model.locationAuthorization = { .authorizedWhenInUse }
        model.locationServicesEnabled = true
    }

    var clock: ManualClock { timers.clock }

    func attachBike(_ transport: RecordingTransport) -> ClusterWritePump {
        model.bike.installValidatedLink(transport, info: .init(navigationWriteMode: .withResponse,
                                                              statusWriteMode: nil, maximumWriteLength: 244))
    }

    /// Past the route gate's two-second debounce.
    func wait(_ seconds: Int = 3) { timers.advance(by: .seconds(seconds)) }

    func startRide(stop: Favourite? = nil) {
        model.propose(office, label: "Office")
        model.confirmDestination(label: "Office", saveAsFavourite: false, stops: [stop].compactMap { $0 }.map {
            RideDestination(coordinate: $0.coordinate, label: $0.label, provenance: .saved)
        })
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
    }

    /// The session the coordinator committed for the latest started route.
    var session: SessionID { spy.requests.last { !$0.reason.keepsSession }!.session }

    /// A genuine measurement now, on the given route generation.
    func emit(_ state: NavigationState = .active, metres: Int = 300, generation: Int = 0, session: SessionID? = nil) {
        spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: office, horizontalAccuracy: 5, timestamp: clock.wallNow),
                                  measuredAt: clock.now, expiresAt: clock.now + .seconds(5))
        spy.onSnapshot?(NavigationSnapshot(
            session: session ?? self.session, generation: RouteGeneration(generation), observedAt: clock.now, state: state,
            step: state == .active ? GuidanceStep(maneuver: .turnLeft, distanceMetres: metres, sequence: 1) : nil,
            remainingMetres: state == .active ? 4_000 : 0, remainingSeconds: state == .active ? 600 : 0,
            measurementAt: clock.now))
    }
}

@MainActor
struct RouteTransactionTests {
    let h = RideHarness()

    @Test func previewCommitsNothingAndStartCommitsOnce() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.selectRoute(2)
        #expect(h.spy.committed.isEmpty && h.spy.selected == [2], "choosing between routes activates nothing")
        #expect(h.model.navigationState == .idle, "no coordinator session during preview")
        h.model.startNavigation()
        h.model.startNavigation()
        #expect(h.spy.committed.count == 1 && h.spy.started == 1)
        #expect(h.model.isRiding)
    }

    @Test func movedRiderMustRecalculate() {
        h.spy.startCheck = .movedFromOrigin(metres: 240)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        #expect(h.model.startStatus == .blocked("You've moved 240 m from where this route starts. Recalculate before starting."))
        #expect(h.spy.committed.isEmpty)
        h.wait()
        h.model.recalculatePreview()
        #expect(h.spy.routeRequests == 2 && h.spy.discarded.count == 1)
    }

    @Test func changedLocationPermissionBlocksStartBeforeAndAfterItsPositionCheck() {
        h.model.locationAccuracyAuthorization = { .fullAccuracy }
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.locationAccuracyAuthorization = { .reducedAccuracy }
        h.model.startNavigation()
        guard case .blocked(let approximate) = h.model.startStatus else { Issue.record("expected precise location warning"); return }
        #expect(approximate.contains("Precise Location") && h.spy.committed.isEmpty)

        h.model.locationAccuracyAuthorization = { .fullAccuracy }
        h.spy.holdStartChecks = true
        h.model.startNavigation()
        #expect(h.model.startStatus == .checking)
        h.model.locationAuthorization = { .restricted }
        h.spy.heldStartCheck?(.ready)
        guard case .blocked(let restricted) = h.model.startStatus else { Issue.record("expected restricted location warning"); return }
        #expect(restricted.contains("restricted") && h.spy.committed.isEmpty)
    }

    @Test func startWaitsForTheRouteWithTheNewChoices() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.routePreferences.avoidTolls = true
        #expect(h.model.recalculation != nil)
        h.model.startNavigation()
        #expect(!h.model.isRiding && h.spy.committed.isEmpty, "the route on screen may still have tolls")
        h.wait()
        #expect(h.model.recalculation == nil && h.spy.requests.last?.preferences.avoidTolls == true)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        #expect(h.model.isRiding)
    }

    /// Start waits for a position, which can take a while indoors.
    @Test func aStartStillWaitingForAPositionEndsWithNewChoices() {
        h.spy.holdStartChecks = true
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        h.model.startNavigation()
        let answer = h.spy.heldStartCheck
        #expect(h.model.startStatus == .checking && answer != nil)
        h.model.routePreferences.avoidTolls = true
        #expect(h.model.startStatus == .idle && h.spy.cancelledStartChecks.count == 1)
        answer?(.ready)
        #expect(!h.model.isRiding && h.spy.committed.isEmpty, "that route may have tolls")
        h.wait()
        #expect(h.spy.requests.last?.preferences.avoidTolls == true)
    }

    @Test func newStopsTakeTheNewChoicesAlong() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        h.model.routePreferences.avoidTolls = true
        h.model.changeStops([RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved)])
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        guard case .preview = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        #expect(h.spy.requests.count == 2 && h.spy.requests.last?.preferences.avoidTolls == true)
    }

    @Test func startWithoutACurrentFixKeepsTheRouteInPreview() {
        h.spy.startCheck = .noCurrentFix
        h.startRide()
        guard case .preview = h.model.stage else { Issue.record("expected preview"); return }
        #expect(h.model.startStatus == .blocked("No current GPS fix. Move to open sky and tap Start again."))
        #expect(h.spy.committed.isEmpty && h.spy.started == 0)
        h.spy.startCheck = .ready
        h.model.startNavigation()
        #expect(h.model.isRiding && h.spy.started == 1 && h.spy.requests.count == 1)
    }

    @Test func bluetoothLifecycleNeverRequestsRoutesInPreviewOrNavigation() {
        h.model.propose(h.office)
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        func cycleLink() {
            let transport = RecordingTransport()
            let pump = h.attachBike(transport)
            #expect(h.model.bike.state.isReady)
            pump.didCompleteWrite(on: .navigation, success: true)
            h.model.bike.disconnect()
            while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
            #expect(h.model.bike.state == .idle && transport.writes.last == TbtFrame.stop())
        }
        cycleLink()
        #expect(h.spy.requests.count == 1)
        h.model.startNavigation()
        h.emit()
        cycleLink()
        #expect(h.spy.requests.map(\.reason) == [.initial] && h.model.isRiding)
    }

    @Test func previewExpiresAfterTwoMinutes() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.timers.advance(by: .seconds(121))
        #expect(h.model.previewExpired)
        h.model.startNavigation()
        #expect(h.spy.committed.isEmpty, "an expired preview never starts")
    }

    @Test func manualAndAutomaticRerouteShareOneRequest() {
        h.startRide()
        h.wait()
        h.model.requestReroute(.manual)
        h.spy.onRerouteNeeded?()
        h.model.requestReroute(.manual)
        #expect(h.spy.rerouteRequests == [RouteGeneration(1)])
        h.spy.pendingReroute?(.success(()))
        #expect(h.model.routeOperation == .idle && h.spy.committed.count == 2)
        h.emit(generation: 0)
        #expect(h.model.guidance == nil, "the old generation is no longer admitted")
        h.emit(generation: 1)
        #expect(h.model.guidance?.generation == RouteGeneration(1))
    }

    @Test func failedRerouteKeepsTheRouteAndOffersRetry() {
        h.startRide()
        h.emit()
        h.wait()
        h.model.requestReroute(.manual)
        h.spy.pendingReroute?(.failure(.network))
        #expect(h.model.routeOperation == .failed(.manual, RouteRequestFailure.network.message))
        #expect(h.spy.committed.count == 1, "nothing replaced")
        h.emit(generation: 0)
        #expect(h.model.guidance?.generation == RouteGeneration(0) && h.model.health.directionEligible)
        #expect(h.model.health.primary.action == .retryRoute)
    }

    @Test func rerouteTimesOutAndReleasesItsTicket() {
        h.startRide()
        h.wait()
        h.model.requestReroute(.manual)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.routeOperation == .failed(.manual, RouteRequestFailure.timedOut.message))
        #expect(h.spy.cancelled.count == 1)
        h.spy.pendingReroute?(.success(()))
        #expect(h.spy.committed.count == 1, "the late answer changes nothing")
        h.wait()
        h.model.requestReroute(.manual)
        #expect(h.spy.rerouteRequests.count == 2, "the gate was released")
    }

    @Test func positionExpiryPausesDirectionsWithoutANewSnapshot() {
        h.startRide()
        h.emit()
        #expect(h.model.health.directionEligible)
        h.timers.advance(by: .milliseconds(4_999))
        #expect(h.model.health.directionEligible)
        h.timers.advance(by: .milliseconds(1))
        #expect(!h.model.health.directionEligible, "five seconds after the measurement, with no new fix")
        #expect(h.model.intent == .clear(.stale))
    }

    @Test func staleMeasurementClearsTheLockScreenDirection() async throws {
        let sink = FakeActivitySink()
        let h = RideHarness(activities: sink)
        h.startRide()
        let measuredAt = h.clock.wallNow
        h.emit()
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.symbol == TurnCard.symbol(for: .turnLeft))
        #expect(sink.staleDates.last == measuredAt.addingTimeInterval(5))
        h.timers.advance(by: .seconds(5))
        await h.model.liveActivity.settle()
        let warning = try #require(sink.updatedStates.last)
        #expect(warning.warning && warning.symbol == "exclamationmark.triangle")
        let expiry = try #require(sink.staleDates.last)
        #expect(expiry == nil, "iOS would put its own notice over this one")
    }

    @Test func idleAppSchedulesNoWakes() {
        #expect(h.timers.pending == 0, "nothing to do means no periodic wake")
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.model.startNavigation()
        h.timers.advance(by: .seconds(2))
        #expect(h.model.counters.wakes >= 9 && h.model.counters.wakes <= 11, "the synthetic ride ticks every 200 ms")
        h.model.stopNavigation()
        let wakes = h.model.counters.wakes
        h.timers.advance(by: .seconds(60))
        #expect(h.model.counters.wakes == wakes, "and stops after the ride")
    }

    @Test func aSimulatedRideRestsOnceItHasArrived() {
        h.model.setSimulationMode(true)
        h.startRide()
        h.timers.advance(by: .seconds(300))
        #expect(h.model.guidance?.state == .arrived)
        let wakes = h.model.counters.wakes
        h.timers.advance(by: .seconds(60))
        #expect(h.model.counters.wakes - wakes <= 2)
        #expect(h.model.health.directionEligible && h.model.health.items.isEmpty, "\(h.model.health.primary.message)")
    }
}

@MainActor
struct StopFlowTests {
    let h = RideHarness()

    @Test func stopArrivalEndsTheLegAndWaitsForContinue() {
        h.startRide(stop: h.fuel)
        #expect(h.spy.requests[0].target == h.fuel.coordinate)
        let legOne = h.session
        h.emit(.arrived)
        guard case .atStop = h.model.stage else {
            Issue.record("expected the stop, got \(h.model.stage)")
            return
        }
        #expect(h.model.navigationState == .idle, "leg one's session is over")
        h.emit(.arrived, session: legOne)
        h.emit(session: legOne)
        #expect(h.model.guidance == nil, "nothing from the old leg is admitted")
        h.wait()
        h.model.continueJourney()
        let legTwo = h.spy.requests.last!
        #expect(legTwo.reason == .nextLeg && legTwo.target == h.office && legTwo.session != legOne)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.cancelPreview()
        guard case .atStop = h.model.stage else {
            Issue.record("cancel returns to the stop")
            return
        }
        h.wait()
        h.model.continueJourney()
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        #expect(h.model.isRiding && h.model.ride?.phase == .toFinal)
        #expect(h.spy.committed.count == 2)
    }

    @Test func skippingTheStopIsANewRouteOnlyWhenItSucceeds() {
        h.startRide(stop: h.fuel)
        let legOne = h.session
        h.wait()
        h.model.skipStop()
        h.spy.pendingRoute?(.failure(.network))
        #expect(h.model.ride?.phase == .toStop, "failure keeps the stop")
        h.wait()
        h.model.skipStop()
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.ride?.phase == .toFinal && h.spy.committed.count == 2)
        h.emit(session: legOne)
        #expect(h.model.guidance == nil, "the old session is gone")
    }

    @Test func tappingTwiceDuringARideIsNoMistake() throws {
        h.startRide(stop: h.fuel)
        h.wait()
        for _ in 0..<2 { h.model.skipStop() }
        #expect(h.spy.requests.count == 2 && h.model.routeOperation == .preparing(.replacement))
        h.model.addStop(RideDestination(coordinate: Coordinate(latitude: 12.96, longitude: 77.61)!, label: "ATM", provenance: .manual))
        guard case .failed(.replacement, let message) = h.model.routeOperation else { Issue.record("another change has to wait"); return }
        #expect(message.contains("in progress"))
    }

    @Test func aStopAddedWhileRidingComesNextAndTheRestFollow() {
        h.startRide(stop: h.fuel)
        let atm = Coordinate(latitude: 12.96, longitude: 77.61)!
        h.wait()
        h.model.addStop(RideDestination(coordinate: atm, label: "ATM", provenance: .manual))
        #expect(h.spy.requests.last?.target == atm)
        h.spy.pendingRoute?(.success(h.spy.options))
        for next in [h.fuel.coordinate, h.office] {
            h.emit(.arrived)
            guard case .atStop = h.model.stage else { Issue.record("expected a stop, got \(h.model.stage)"); return }
            h.wait()
            h.model.continueJourney()
            #expect(h.spy.requests.last?.target == next)
            h.spy.pendingRoute?(.success(h.spy.options))
            h.model.startNavigation()
        }
        #expect(h.model.isRiding && h.model.ride?.phase == .toFinal)
    }

    @Test func tooManyStopsAreRefused() {
        let stops = (0..<Itinerary.maxStops).map {
            RideDestination(coordinate: h.fuel.coordinate, label: "\($0)", provenance: .manual)
        }
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil, stops: stops)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        h.model.addStop(RideDestination(coordinate: h.office, label: "ATM", provenance: .manual))
        #expect(h.model.routeOperation == .failed(.replacement, "This ride already has 8 stops. Skip one first."))
    }

    @Test func editingStopsInThePreviewPlansAgain() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        h.model.changeStops([])
        #expect(h.spy.routeRequests == 1, "no change, no request")
        h.model.changeStops([RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved)])
        #expect(h.spy.routeRequests == 2 && h.spy.requests.last?.target == h.fuel.coordinate && h.spy.started == 0)
    }

    @Test func continuingAtOnceWaitsForItsTurnAndKeepsTheSameRide() {
        h.startRide(stop: h.fuel)
        let ride = h.model.ride?.id
        h.emit(.arrived)
        h.model.continueJourney()
        guard case .requesting = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        #expect(h.spy.requests.count == 1 && h.model.ride?.id == ride)
        h.model.cancelRouteOperation()
        guard case .atStop = h.model.stage else { Issue.record("expected the stop"); return }
        h.wait()
        #expect(h.spy.requests.count == 1, "cancelled before it was made")
        h.model.continueJourney()
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        #expect(h.model.isRiding && h.model.ride?.id == ride && h.model.ride?.phase == .toFinal)
    }

    @Test func stopArrivalEndsTheLiveActivityEvenIfTheProviderPublishesStopped() async {
        let sink = FakeActivitySink()
        let h = RideHarness(activities: sink)
        h.startRide(stop: h.fuel)
        h.emit()
        h.spy.onStop = { [weak h] in
            guard let h else { return }
            h.spy.onSnapshot?(NavigationSnapshot(session: h.session, generation: RouteGeneration(0),
                                                 observedAt: h.clock.now, state: .stopped))
        }
        h.emit(.arrived)
        await h.model.liveActivity.settle()
        #expect(sink.calls.last == .end)
        #expect(!sink.updatedStates.contains { $0.headline == "Paused" })
    }

    enum BusyChange: CaseIterable, Sendable { case skip, add, replace }

    /// The way back to the old route is of no use to a rider who wants to go somewhere else.
    @Test(arguments: BusyChange.allCases)
    func aChangeOfPlanTakesThePlaceOfARerouteStillRunning(_ action: BusyChange) throws {
        let h = RideHarness()
        h.startRide(stop: action == .skip ? h.fuel : nil)
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        let coordinate = try #require(item.coordinate)
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.model.routeOperation == .preparing(.offRoute))
        switch action {
        case .skip: h.model.skipStop()
        case .add: h.model.addStop(RideDestination(coordinate: coordinate, label: "Stop", provenance: .shared), inboxItem: item.id)
        case .replace: h.model.replaceDestination(with: item.id)
        }
        #expect(h.model.routeOperation == .preparing(.replacement) && h.spy.cancelled.count == 1)
        #expect(h.spy.requests.map(\.reason) == [.initial, .offRoute], "two seconds apart")
        #expect(h.model.inbox.item(item.id)?.status == .pending)
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.success(()))
        #expect(h.spy.committed.count == 1 && h.spy.discarded.count == 1, "the late way back changes nothing")
        h.wait()
        #expect(h.spy.requests.map(\.reason) == [.initial, .offRoute, .replacement])
        #expect(h.model.inbox.item(item.id)?.status == (action == .skip ? .pending : .accepted))
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.spy.committed.count == 2 && h.model.routeOperation == .idle)
    }

    @Test func aSecondChangeOfPlanIsRefusedWhileTheFirstOneRuns() {
        h.startRide(stop: h.fuel)
        h.model.skipStop()
        h.model.addStop(RideDestination(coordinate: h.office, label: "ATM", provenance: .manual))
        guard case .failed(.replacement, let message) = h.model.routeOperation else { Issue.record("\(h.model.routeOperation)"); return }
        #expect(message.contains("route calculation is in progress"))
        h.wait()
        #expect(h.spy.requests.map(\.target) == [h.fuel.coordinate, h.office], "the first one goes on")
    }

    @Test func stopsChangedAtOnceDoNotLoseThePreview() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.changeStops([RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved)])
        guard case .requesting(let pending) = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        #expect(pending.stops.count == 1 && h.spy.routeRequests == 1)
        h.wait(2)
        #expect(h.spy.routeRequests == 2 && h.spy.requests.last?.target == h.fuel.coordinate)
    }

    @Test(arguments: [true, false]) func aRequestStillWaitingEndsWithTheLeg(_ arrives: Bool) {
        let h = RideHarness()
        h.startRide(stop: h.fuel)
        h.model.requestReroute()
        #expect(h.model.routeOperation == .preparing(.manual) && h.spy.requests.count == 1)
        if arrives { h.emit(.arrived) } else { h.model.stopNavigation() }
        #expect(h.model.routeOperation == .idle)
        h.wait(10)
        #expect(h.spy.requests.count == 1)
    }
}

@MainActor
struct InboxFlowTests {
    let h = RideHarness()

    @Test func shareDuringARideIsQueuedNotOpened() {
        h.startRide()
        h.model.handleIncoming("Fuel https://maps.apple.com/?ll=12.95,77.58&q=Fuel")
        #expect(h.model.isRiding && h.model.inbox.waiting.count == 1)
        #expect(h.model.linkMessage?.hasPrefix("Destination saved") == true)
        h.model.stopNavigation()
        h.model.openInboxItem(h.model.inbox.waiting[0].id)
        guard case .confirming(let pending) = h.model.stage else {
            Issue.record("expected confirmation")
            return
        }
        #expect(pending.label == "Fuel" && pending.provenance == .shared)
    }

    @Test func newsOfASharedPlaceGoesAwayDuringARide() {
        h.model.handleIncoming("nothing in here")
        h.wait(60)
        #expect(h.model.linkMessage == "No location found in what was shared.", "the list of destinations keeps it")
        h.startRide()
        #expect(h.model.linkMessage == nil, "it had nothing to do with this ride")
        h.model.handleIncoming("geo:13.01,77.58")
        #expect(h.model.linkMessage == "Destination saved. It's waiting in the ride details.")
        h.wait(9)
        #expect(h.model.linkMessage != nil)
        h.wait(1)
        #expect(h.model.linkMessage == nil)
        h.model.handleIncoming("nothing in here")
        h.model.stopNavigation()
        h.wait(10)
        #expect(h.model.linkMessage == nil, "nor is it left over for the next ride")
    }

    @Test func aSimulatedRideUsesUpWhatItWasStartedWith() {
        h.model.setSimulationMode(true)
        h.model.handleIncoming("geo:12.95,77.58")
        h.model.confirmDestination(label: "Fuel", saveAsFavourite: nil)
        #expect(h.model.inbox.items.count == 1)
        h.model.startNavigation()
        #expect(h.model.isRiding && h.model.inbox.items.isEmpty)
        h.model.handleIncoming("geo:13.01,77.58")
        let item = h.model.inbox.items[0]
        h.model.addStop(RideDestination(coordinate: item.coordinate!, label: "Tea", provenance: .shared), inboxItem: item.id)
        #expect(h.model.ride?.itinerary.stop?.label == "Tea" && h.model.inbox.items.isEmpty)
    }

    /// Without the folder, as when the app was signed again by a tool that left the App Group out.
    @Test(arguments: [true, false]) func bothSharesAreCopiedBeforeTheHandOffIsCleared(_ hasFolder: Bool) {
        let name = "ClusterNavTests.share.\(UUID())", folder = hasFolder ? TestStorage.directory() : nil
        let handoff = ShareInbox(folder: folder, board: name)
        defer {
            UIPasteboard.remove(withName: UIPasteboard.Name(name))
            if let folder { try? FileManager.default.removeItem(at: folder) }
        }
        h.startRide()
        let delivery: ShareInbox.Delivery = hasFolder ? .kept : .onlyForNow
        #expect(handoff.put("geo:13.01,77.58") == delivery && handoff.put("geo:13.02,77.61") == delivery)
        #expect(handoff.put("geo:13.01,77.58") == delivery && handoff.peek().count == 2, "once is enough")
        #expect((UIPasteboard(name: UIPasteboard.Name(name), create: false)?.items.isEmpty ?? true) == hasFolder)
        h.model.checkShareInbox(ShareInbox(folder: folder, board: name))
        #expect(h.model.inbox.items.compactMap { $0.coordinate?.latitude }.sorted() == [13.01, 13.02])
        #expect(handoff.peek().isEmpty)
    }

    @Test func whatTheAppCannotTakeYetStaysForNextTime() throws {
        var now = Date(timeIntervalSince1970: 1_800_000_000)
        let folder = TestStorage.directory(), name = "ClusterNavTests.share.\(UUID())"
        defer { try? FileManager.default.removeItem(at: folder) }
        let handoff = ShareInbox(folder: folder, board: name, now: { now })
        h.startRide()
        for place in 0..<10 {
            #expect(handoff.put("geo:13.0\(place),77.58") == .kept)
            now += 1
        }
        #expect(handoff.put("geo:12.5,77.58") == nil, "ten are enough")
        #expect(handoff.peek().first == "geo:13.00,77.58" && handoff.peek().last == "geo:13.09,77.58", "in the order they came")
        h.model.handleIncoming("geo:12.1,77.58")
        h.model.checkShareInbox(handoff)
        #expect(h.model.inbox.items.count == 10 && handoff.peek() == ["geo:13.09,77.58"])
        try Data("half".utf8).write(to: folder.appendingPathComponent("shared/.something-else"))
        #expect(handoff.peek().count == 1)
        now += 7 * 24 * 3_600
        #expect(handoff.peek().isEmpty)
        #expect(try FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent("shared").path) == [".something-else"])
    }

    @Test func failedReplacementKeepsTheCurrentRide() {
        h.startRide()
        let ride = h.model.ride?.id
        h.model.handleIncoming("Fuel https://maps.apple.com/?ll=12.95,77.58&q=Fuel")
        h.wait()
        h.model.replaceDestination(with: h.model.inbox.items[0].id)
        h.spy.pendingRoute?(.failure(.network))
        #expect(h.model.ride?.id == ride && h.spy.committed.count == 1)
        guard case .navigating(let pending) = h.model.stage else {
            Issue.record("still riding")
            return
        }
        #expect(pending.label == "Office")
    }

    @Test func inboxIsBoundedAndSurvivesARestart() {
        let inbox = IncomingInbox(directory: h.storage, now: h.clock.wallNow)
        for i in 0..<10 {
            #expect(inbox.add(coordinate: Coordinate(latitude: 12 + Double(i) / 100, longitude: 77)!, label: "P\(i)",
                              link: nil, now: h.clock.wallNow) != .full)
        }
        #expect(inbox.add(coordinate: h.office, label: "Too many", link: nil, now: h.clock.wallNow) == .full)
        let first = inbox.items[0]
        #expect(inbox.add(coordinate: first.coordinate, label: first.label, link: nil, now: h.clock.wallNow) == .duplicate(first.id))
        inbox.setStatus(first.id, .reserved)
        let reopened = IncomingInbox(directory: h.storage, now: h.clock.wallNow)
        #expect(reopened.items.count == 10 && reopened.items[0].status == .pending)
        let week = IncomingInbox(directory: h.storage, now: h.clock.wallNow.addingTimeInterval(IncomingInbox.lifetime))
        #expect(week.items.isEmpty, "seven days after receipt")
    }

    @Test func aPlaceSharedAgainAndAgainWaitsOnlyOnce() {
        let day: TimeInterval = 24 * 3_600
        for share in 0..<12 {
            h.model.handleIncoming("Fuel https://maps.apple.com/?ll=12.95,77.58&q=Fuel")
            guard case .confirming = h.model.stage else { Issue.record("share \(share): \(h.model.stage)"); return }
            h.model.cancelDestination()
            h.wait(60 * 60)
        }
        #expect(h.model.inbox.items.count == 1)
        let inbox = h.model.inbox, first = h.clock.wallNow
        let again = inbox.add(coordinate: inbox.items[0].coordinate, label: "Fuel", link: nil, now: first + 6 * day)
        #expect(again == .duplicate(inbox.items[0].id))
        inbox.prune(now: first + 8 * day)
        #expect(inbox.items.count == 1, "kept for seven days after the last time")
    }

    @Test func aPlaceSharedByAnotherShortLinkReplacesTheEarlierOne() throws {
        let inbox = IncomingInbox(directory: h.storage, now: h.clock.wallNow)
        for share in 0..<3 {
            _ = inbox.add(coordinate: nil, label: "", link: "https://maps.app.goo.gl/\(share)", now: h.clock.wallNow)
            #expect(inbox.resolve(try #require(inbox.items.last?.id), coordinate: h.office, label: "Office"))
        }
        #expect(inbox.items.map(\.label) == ["Office"])
        #expect(IncomingInbox(directory: h.storage, now: h.clock.wallNow).items.count == 1)
    }

    @Test func aLinkThatOpensTheSecondTimeIsNoLongerCalledUnreadable() throws {
        let inbox = IncomingInbox(directory: h.storage, now: h.clock.wallNow)
        _ = inbox.add(coordinate: nil, label: "", link: "https://maps.app.goo.gl/abc", now: h.clock.wallNow)
        let id = try #require(inbox.items.first?.id)
        inbox.setStatus(id, .failed("Couldn't read a location from that link."))
        #expect(inbox.resolve(id, coordinate: h.office, label: "Office") && inbox.item(id)?.status == .pending)
    }

    @Test func theAppsOwnLinksWorkInCapitalsToo() throws {
        h.model.handleOpenURL(try #require(URL(string: "N250RIDE://open?ll=12.97,77.59&name=Office")))
        guard case .confirming(let pending) = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        #expect(pending.label == "Office")
    }

    @Test func linksFollowOnlyMapHosts() {
        #expect(LinkExpander.mayFollow(URL(string: "https://maps.app.goo.gl/abc")!))
        #expect(!LinkExpander.mayFollow(URL(string: "http://maps.app.goo.gl/abc")!), "HTTPS only")
        #expect(!LinkExpander.mayFollow(URL(string: "https://user:pw@maps.app.goo.gl/abc")!))
        #expect(!LinkExpander.mayFollow(URL(string: "https://192.168.1.1/maps")!))
        #expect(!LinkExpander.mayFollow(URL(string: "https://google.evil.com/maps")!))
        #expect(LinkExpander.mayFollow(URL(string: "https://www.google.co.in/maps/@12.9,77.5,15z")!))
    }
}

@MainActor
struct RecoveryFlowTests {
    @Test func interruptedRideIsOfferedAndResumesFresh() {
        let storage = TestStorage.directory()
        let defaults = UserDefaults(suiteName: "Recovery-\(UUID())")!
        let first = RideHarness(storage: storage, defaults: defaults)
        first.model.recovery.setEnabled(true)
        first.startRide(stop: first.fuel)

        let restarted = RideHarness(storage: storage, defaults: defaults)
        guard case .resume(let intent) = restarted.model.recoveryOffer else {
            Issue.record("expected an offer")
            return
        }
        #expect(intent.context.itinerary.stop?.label == "Fuel")
        #expect(restarted.spy.routeRequests == 0 && !restarted.model.isRiding, "offering requests nothing")
        restarted.model.resumeRecovery()
        let request = restarted.spy.requests.last
        #expect(request?.reason == .recovery && request?.fix.measuredAfter != nil)
        #expect(request?.target == restarted.fuel.coordinate, "resumes the leg it was on")
        restarted.spy.pendingRoute?(.success(restarted.spy.options))
        restarted.model.startNavigation()
        #expect(restarted.model.ride?.id == intent.context.id && restarted.model.recoveryOffer == nil)
    }

    @Test(arguments: [false, true]) func tryingAgainGoesOnWithTheSameRide(_ discarded: Bool) {
        let first = RideHarness()
        first.model.recovery.setEnabled(true)
        first.startRide(stop: first.fuel)
        let restarted = RideHarness(storage: first.storage, defaults: first.defaults)
        restarted.model.resumeRecovery()
        restarted.spy.pendingRoute?(.failure(.network))
        guard case .failed = restarted.model.stage else { Issue.record("\(restarted.model.stage)"); return }
        restarted.wait()
        if discarded { restarted.model.discardRecovery() }
        restarted.model.retry()
        guard !discarded else {
            #expect(restarted.model.stage == .choosing && restarted.spy.requests.count == 1)
            return
        }
        #expect(restarted.spy.requests.map(\.reason) == [.recovery, .recovery] && restarted.spy.requests.last?.target == first.fuel.coordinate)
        restarted.spy.pendingRoute?(.success(restarted.spy.options))
        restarted.model.startNavigation()
        #expect(restarted.model.ride?.id == first.model.ride?.id && restarted.model.ride?.itinerary.final.label == "Office")
    }

    @Test(arguments: [true, false]) func anOfferEndsAfterADayOrWithTheSetting(_ waits: Bool) async {
        let storage = TestStorage.directory()
        let defaults = UserDefaults(suiteName: "Recovery-\(UUID())")!
        let first = RideHarness(storage: storage, defaults: defaults)
        first.model.setRecoveryEnabled(true)
        first.model.tracks.setEnabled(true)
        first.startRide()
        first.model.reportBlockedRoad(metres: 500)
        first.model.heldRoutes.settle()
        let restarted = RideHarness(storage: storage, defaults: defaults)
        restarted.model.foregroundSafetyCheck()
        #expect(restarted.model.recoveryOffer != nil && restarted.model.tracks.tracks.first?.endedAt == nil)
        if waits {
            restarted.timers.advance(by: .seconds(25 * 3_600))
            restarted.model.foregroundSafetyCheck()
        } else {
            restarted.model.setRecoveryEnabled(false)
            await restarted.model.tracks.settle()
            #expect(restarted.model.tracks.tracks.first?.endedAt != nil)
        }
        #expect(restarted.model.recoveryOffer == nil && restarted.model.health.primary.kind != .confirmation)
        restarted.model.heldRoutes.settle()
        for name in ["recovery.json", "held-routes.json"] {
            #expect(!FileManager.default.fileExists(atPath: storage.appendingPathComponent(name).path), "\(name)")
        }
    }

    @Test func endedRidesAndDamagedRecordsAreNotOffered() throws {
        let storage = TestStorage.directory()
        let defaults = UserDefaults(suiteName: "Recovery-\(UUID())")!
        let first = RideHarness(storage: storage, defaults: defaults)
        first.model.recovery.setEnabled(true)
        first.startRide()
        first.model.stopNavigation()
        #expect(RideHarness(storage: storage, defaults: defaults).model.recoveryOffer == nil)

        try Data("{not json".utf8).write(to: storage.appendingPathComponent("recovery.json"))
        let damaged = RideHarness(storage: storage, defaults: defaults)
        #expect(damaged.model.recoveryOffer == nil && damaged.model.recovery.problem != nil)
        #expect(damaged.spy.routeRequests == 0)
    }

    @Test func recoveryOffStoresNothing() {
        let h = RideHarness()
        h.startRide()
        h.model.stopNavigation()
        #expect(!FileManager.default.fileExists(atPath: h.storage.appendingPathComponent("recovery.json").path))
        #expect(h.defaults.object(forKey: "recoveryFinishedRides") == nil)
        h.wait()
        h.model.recovery.setEnabled(true)
        h.startRide()
        h.model.stopNavigation()
        #expect(h.defaults.data(forKey: "recoveryFinishedRides") != nil)
        h.model.recovery.setEnabled(false)
        #expect(h.defaults.object(forKey: "recoveryFinishedRides") == nil)
    }

    @Test func expiredRecoveryIsRemovedAndNeverCopiedIntoANewPendingStart() throws {
        let h = RideHarness()
        let context = try #require(RideContext(itinerary: Itinerary(final: RideDestination(
            coordinate: h.office, label: "Office", provenance: .manual)), preferences: RoutePreferences()))
        let now = h.clock.wallNow
        let yesterday = now.addingTimeInterval(-25 * 3_600)
        h.model.recovery.setEnabled(true)
        h.model.recovery.commit(context, startedAt: yesterday, now: yesterday)
        let file = RecordFile<RecoveryJournal>(directory: h.storage, name: "recovery.json", schemaVersion: 1, maxBytes: 65_536)
        #expect(FileManager.default.fileExists(atPath: file.url.path))
        let reopened = RecoveryStore(directory: h.storage, defaults: h.defaults)
        #expect(reopened.offer(now: now) == nil)
        #expect(!FileManager.default.fileExists(atPath: file.url.path))
        reopened.recordPendingStart(context, reason: "initial", now: now)
        let loaded = try file.load()
        let saved = try #require(loaded)
        #expect(saved.lastCommitted == nil && saved.pendingStart?.recordedAt == now)
    }
}

@MainActor
struct HistoryFlowTests {
    @Test(arguments: [(59, false), (61, true)]) func aRideUnderAMinuteIsNotKept(_ seconds: Int, _ kept: Bool) {
        for free in [true, false] {
            let h = RideHarness()
            h.model.history.setEnabled(true)
            h.model.tracks.setEnabled(true)
            if free { h.model.startFreeRide() } else { h.startRide() }
            #expect(h.model.isRecording)
            h.wait(seconds)
            h.model.stopNavigation()
            #expect(h.model.history.rides.isEmpty != kept && h.model.tracks.tracks.isEmpty != kept)
            #expect(!h.model.isRecording)
            let reopened = RideHarness(storage: h.storage, defaults: h.defaults)
            #expect(reopened.model.history.rides.isEmpty != kept && reopened.model.tracks.tracks.isEmpty != kept)
        }
    }

    @Test func historyIsOptInAndOneRowPerRide() {
        let h = RideHarness()
        h.startRide()
        h.emit(.arrived)
        h.model.stopNavigation()
        #expect(!FileManager.default.fileExists(atPath: h.storage.appendingPathComponent("history.json").path),
                "nothing written while history is off")

        h.model.history.setEnabled(true)
        h.model.keepsDestinations = false
        h.wait()
        h.startRide()
        h.wait(60)
        h.emit()
        h.emit(.arrived)
        h.model.stopNavigation()
        #expect(h.model.history.rides.count == 1 && h.model.history.rides[0].outcome == .completed)
        let file = try? String(contentsOf: h.storage.appendingPathComponent("history.json"), encoding: .utf8)
        #expect(file?.contains("77.59") == false && file?.contains("Office") == false, "no positions or place names")
        h.model.history.delete(h.model.history.rides[0].id)
        #expect(h.model.history.rides.isEmpty)
    }

    @Test func disablingMidRideDiscardsTheRecording() {
        let h = RideHarness()
        h.model.history.setEnabled(true)
        h.startRide()
        h.model.history.setEnabled(false)
        h.model.stopNavigation()
        #expect(h.model.history.rides.isEmpty)
    }

    @Test func aStoppedAppLeavesAnInterruptedRide() {
        let storage = TestStorage.directory()
        let store = RideHistoryStore(directory: storage, now: Date(timeIntervalSince1970: 1_800_000_000))
        store.setEnabled(true)
        let id = RideID()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        store.begin(id, startedAt: start, now: start)
        store.add(LocationFix(coordinate: Coordinate(latitude: 12.97, longitude: 77.59)!, horizontalAccuracy: 5,
                              observedAt: MonotonicInstant(offset: .seconds(1))), now: start.addingTimeInterval(61))
        let reopened = RideHistoryStore(directory: storage, now: start.addingTimeInterval(3_600))
        #expect(reopened.rides.map(\.outcome) == [.interrupted] && !reopened.isFinished(id))
    }
}

@MainActor
struct VoiceAdapterTests {
    let clock = ManualClock()
    let speech = FakeSpeech()
    let audio = FakeAudio()
    let session = SessionID()

    func snapshot(_ metres: Int, generation: Int = 0, state: NavigationState = .active) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(generation), observedAt: clock.now, state: state,
                           step: GuidanceStep(maneuver: .turnLeft, distanceMetres: metres, sequence: 1),
                           remainingMetres: 1_000, remainingSeconds: 100)
    }

    @Test func overlappingHoldsResumeNothingUntilAllClear() {
        let voice = VoiceGuide(speech: speech, audio: audio)
        audio.onInterruption?(true)
        voice.callChanged(true)
        audio.headsetRemoved()
        audio.onInterruption?(false)
        voice.callChanged(false)
        voice.handle(snapshot(250), eligible: true)
        #expect(speech.texts.isEmpty, "the headset hold remains")
        #expect(voice.holdReason?.contains("Headset") == true)
        #expect(!voice.isExternalOutput)
        voice.allowSpeaker()
        #expect(speech.texts.isEmpty, "clearing the holds replays nothing")
        voice.handle(snapshot(240), eligible: true)
        #expect(speech.texts == ["In 250 metres, turn left."], "only the current, never-spoken stage")
    }

    @Test func staleOrObsoletePromptsAreNotSpoken() {
        let voice = VoiceGuide(speech: speech, audio: audio)
        voice.handle(snapshot(250), eligible: false)
        #expect(speech.texts.isEmpty, "no turn on stale guidance")
        voice.handle(snapshot(240), eligible: true)
        voice.handle(snapshot(50), eligible: true)
        #expect(speech.texts == ["In 250 metres, turn left."], "one prompt speaking, the next waits")
        voice.handle(snapshot(250, generation: 1), eligible: true)
        speech.finish(1)
        #expect(speech.texts == ["In 250 metres, turn left.", "In 250 metres, turn left."],
                "the old route's pending 'Now' was dropped; the new route speaks")
        speech.finish(1)
        #expect(speech.texts.count == 2, "a stale completion is ignored")
    }

    @Test func voiceOffAndFailedActivationLeaveNothingActive() {
        let voice = VoiceGuide(speech: speech, audio: audio)
        voice.handle(snapshot(250), eligible: true)
        voice.setEnabled(false)
        #expect(audio.log.last == "deactivate" && speech.stops == 1)
        voice.setEnabled(true)
        audio.activationSucceeds = false
        voice.handle(snapshot(50), eligible: true)
        #expect(voice.holdReason == "Audio unavailable - voice can't play.")
    }
}

@MainActor
struct BikeSetupTests {
    @Test func bluetoothFailuresExplainTheSpecificRecovery() {
        let restricted = BikeView.connectionStatus(.unavailable(.unauthorized), authorization: .restricted)
        let denied = BikeView.connectionStatus(.unavailable(.unauthorized), authorization: .denied)
        let off = BikeView.connectionStatus(.unavailable(.poweredOff), authorization: .allowedAlways)
        let timeout = BikeView.connectionStatus(.failed(.connectTimeout), authorization: .allowedAlways)
        let refusal = BikeView.connectionStatus(.failed(.refused("Try another dashboard")), authorization: .allowedAlways)
        #expect(restricted.contains("restricted") && denied.contains("denied"))
        #expect(off.contains("off") && timeout.contains("timed out"))
        #expect(refusal.contains("refused") && refusal.contains("Try another dashboard"))
    }

    @Test func wizardAndConsoleSendAFreshStopEvenAfterTheTestArrowExpired() {
        let h = RideHarness()
        let transport = RecordingTransport()
        let pump = h.attachBike(transport)
        func answerWrites() {
            while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
        }
        answerWrites()
        let setup = h.model.setup
        setup.appeared()
        setup.next() // parked -> connect
        setup.next() // connect -> link
        #expect(setup.step == .link && setup.report.gatt == .pass)
        let report = setup.report
        setup.disappeared()
        setup.appeared()
        #expect(setup.step == .link && setup.report == report)
        setup.next()
        setup.sendClear()
        answerWrites()
        setup.next()
        for sample in BikeSetupModel.samples { setup.observe(sample, .pass) }
        setup.next()
        #expect(setup.step == .stopFrame)
        setup.showArrow()
        answerWrites()
        setup.observeArrow(.pass)
        // The bike keeps answering; silence would stall the link.
        func wait(seconds: Int) {
            for _ in 0..<seconds * 2 {
                h.timers.advance(by: .milliseconds(500))
                answerWrites()
            }
        }
        wait(seconds: 50)
        #expect(transport.writes.last != TbtFrame.stop(), "the rider is still looking at the arrow")
        wait(seconds: 12)
        let cleared = transport.writes.count
        #expect(transport.writes.last == TbtFrame.stop())
        setup.turnNavigationOff()
        #expect(setup.stopFrameRequested && transport.writes.count == cleared + 1 && transport.writes.last == TbtFrame.stop())
        answerWrites()
        h.model.console.clearDashboard()
        #expect(transport.writes.count == cleared + 2 && transport.writes.last == TbtFrame.stop())
    }

    /// GitHub issues are public, so nothing in it may lead back to the rider.
    @Test func aSharedCheckSaysWhatWasCheckedAndNotWhoseBikeItIs() throws {
        let h = RideHarness(), id = UUID(), name = "SBM219876543", transport = RecordingTransport()
        h.model.bike.select(DiscoveredBike(id: id, name: name, rssi: -50))
        let driver = try #require(ClusterProfile.suzuki.driver(name: name))
        _ = h.model.bike.installValidatedLink(transport, info: ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 62),
                                              driver: driver)
        let setup = h.model.setup
        setup.appeared()
        setup.next()
        setup.next()
        #expect(setup.report.dashboard == "suzuki_connect" && setup.report.model == "Gixxer 250 (BM21)")
        #expect(setup.report.phone != nil && setup.report.osVersion != nil)
        let text = setup.report.shareText
        for line in [#""dashboard" : "suzuki_connect""#, #""writes" : "acknowledged""#, #""model" : "Gixxer 250 (BM21)""#] { #expect(text.contains(line), "\(line)") }
        for secret in ["9876543", "SBM21", id.uuidString] { #expect(!text.contains(secret), "\(secret)") }
    }

    @Test func checksSavedBeforeTheNewFieldsStillOpen() throws {
        let old = #"{"appVersion":"1.0 (1)","calibration":"n250-roundabout-2026-11-12","date":0,"gatt":"pass","writeMode":"acknowledged","maximumWrite":244,"clearTransport":"pass","samples":{},"stopFrameVisual":"notRun","statusVisual":"notRun","reconnect":"notRun"}"#
        let report = try JSONDecoder().decode(BikeCapabilityReport.self, from: Data(old.utf8))
        #expect(report.dashboard == nil && report.model == nil && report.osVersion == nil && report.phone == nil)
        #expect(!report.shareText.contains(#""dashboard""#) && report.shareText.contains(#""largestWrite" : 244"#))
    }

    /// A bike with a parked check that passed, saved by app version 9.
    private func checkedBike(_ id: UUID, dashboard: String? = nil, model: String? = nil) throws -> RideHarness {
        let h = RideHarness()
        var report = BikeCapabilityReport(appVersion: "9 (9)", calibration: BikeCapabilityReport.calibration, date: Date())
        (report.gatt, report.clearTransport, report.arrowAppeared, report.stopFrameVisual) = (.pass, .pass, .pass, .pass)
        report.samples = Dictionary(uniqueKeysWithValues: BikeSetupModel.samples.map { ($0.id, .pass) })
        (report.dashboard, report.model) = (dashboard, model)
        try RecordFile<[String: BikeCapabilityReport]>(directory: h.storage, name: "bike-reports.json", schemaVersion: 1, maxBytes: 64 * 1_024)
            .save([id.uuidString: report])
        return h
    }

    /// A parked check can't show whether the arrows go on with the phone locked, or match the road.
    @Test func whatOnlyARideShowsIsKeptWithTheCheckAndLeavesItsVerdictAlone() throws {
        let id = UUID(), h = try checkedBike(id)
        let setup = BikeSetupModel(directory: h.storage, appVersion: "9 (9)", osVersion: "os", phone: "iPhone0,0")
        let verdict = try #require(setup.savedReport(for: id)).verdict
        setup.observeRoad(for: id, lockedPhone: .pass)
        let kept = try #require(BikeSetupModel(directory: h.storage, appVersion: "9 (9)").savedReport(for: id))
        #expect(kept.lockedPhone == .pass && kept.moving == .notRun && setup.message == nil)
        #expect(kept.verdict == verdict && verdict == "Works as tested (parked)")
        #expect(kept.shareText.contains(#""lockedPhone" : "pass""#) && kept.shareText.contains(#""moving" : "notRun""#))
    }

    @Test func aCheckFromAnotherVersionTakesNoRoadAnswers() throws {
        let id = UUID(), h = try checkedBike(id)
        let setup = BikeSetupModel(directory: h.storage, appVersion: "10 (1)")
        let before = setup.savedReport(for: id)
        setup.observeRoad(for: id, moving: .pass)
        #expect(setup.savedReport(for: id) == before)
        #expect(setup.message == "This check was made with another version of the app. Check the bike again first.")
    }

    /// The rider can choose another TVS model after the parked check.
    @Test func aCheckOfAnotherModelTakesNoRoadAnswers() throws {
        let id = UUID(), h = try checkedBike(id, dashboard: "tvs_ntorq", model: "ntorq")
        h.model.bike.select(DiscoveredBike(id: id, name: "TVS12345", rssi: -50))
        h.model.bike.chooseTVSModel(.apache160)
        #expect(h.model.bike.profile.id.rawValue == "tvs_ntorq" && h.model.bike.checkedModel == "apache160")
        let setup = BikeSetupModel(directory: h.storage, appVersion: "9 (9)")
        setup.host = h.model
        let before = setup.savedReport(for: id)
        setup.observeRoad(for: id, moving: .pass)
        #expect(setup.savedReport(for: id) == before)
        #expect(setup.message == "This check was made for another dashboard or model. Check the bike again first.")
    }

    @Test func aTestArrowIsSentWithADestinationOpenToo() {
        let h = RideHarness()
        let transport = RecordingTransport()
        let pump = h.attachBike(transport)
        pump.didCompleteWrite(on: .navigation, success: true)
        h.model.propose(h.office, label: "Office")
        #expect(h.model.diagnosticsLockReason == nil)
        h.model.sendTestFrame(.turnLeft, stepMetres: 250)
        #expect(transport.writes.count == 2 && transport.writes.last != TbtFrame.stop())
    }

    @Test func aTestArrivalLooksLikeARealOne() throws {
        let h = RideHarness(), transport = RecordingTransport()
        let pump = h.attachBike(transport)
        pump.didCompleteWrite(on: .navigation, success: true)
        h.model.sendTestFrame(.arrival, stepMetres: 40)
        let now = Calendar.current.dateComponents([.hour, .minute], from: h.clock.wallNow), hour = try #require(now.hour)
        #expect(transport.writes.last == (try TbtFrame.encode(TbtFields(
            frameType: .navigation, icon: ClusterIcon.destinationReached, isAM: hour < 12, stepMetres: 0, totalMetres: 0,
            etaHour: hour % 12 == 0 ? 12 : hour % 12, etaMinute: try #require(now.minute)))))
    }

    @Test func visualStepsNeedTheRidersAnswer() {
        let h = RideHarness()
        let setup = h.model.setup
        setup.begin()
        setup.next()
        #expect(setup.step == .connect)
        setup.next()
        #expect(setup.step == .connect && setup.message == "Connect to the bike on the Bike tab first.")
        var report = BikeCapabilityReport(appVersion: "1", calibration: BikeCapabilityReport.calibration, date: Date())
        report.gatt = .pass
        report.clearTransport = .pass
        #expect(report.verdict.hasPrefix("Inconclusive"), "a transport acknowledgement is not a visual check")
        for sample in BikeSetupModel.samples { report.samples[sample.id] = .pass }
        report.arrowAppeared = .pass
        report.stopFrameVisual = .pass
        #expect(report.verdict == "Works as tested (parked)")
        report.clearTransport = .fail
        #expect(report.verdict == "Not compatible as tested", "an arrow could stay on")
        report.clearTransport = .pass
        report.samples["left"] = .fail
        #expect(report.verdict == "Not compatible as tested")
        #expect(!report.isCurrent(statusProfile: .legacy55), "evidence is tied to the status profile it used")
    }
}

@MainActor
struct CallFlowTests {
    @Test func navigationContinuesThroughACall() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 250)
        h.calls.set(true)
        #expect(h.model.statusPaused, "status packets stop so the dashboard keeps the call")
        h.timers.advance(by: .seconds(1))
        h.emit(metres: 50)
        #expect(h.model.health.directionEligible, "guidance continues during the call")
        if case .guidance = h.model.intent {} else { Issue.record("dashboard arrows continue: \(h.model.intent)") }
        #expect(h.model.isRiding)
        h.speech.finish()
        #expect(h.speech.texts.last == "Now, turn left.", "voice keeps speaking during the call")
    }

    @Test func callStaysOnTheDashboardAtLeast15Seconds() {
        let h = RideHarness()
        h.startRide()
        h.calls.set(true)
        h.timers.advance(by: .seconds(3))
        h.calls.set(false)
        #expect(h.model.statusPaused, "a call that stopped ringing after 3 s still holds until 15 s")
        h.timers.advance(by: .milliseconds(11_999))
        #expect(h.model.statusPaused)
        h.timers.advance(by: .milliseconds(1))
        #expect(!h.model.statusPaused, "released 15 s after it started")
    }

    @Test func aSecondCallStaysOnTheDashboardToo() {
        let h = RideHarness()
        h.calls.set(true)
        h.timers.advance(by: .seconds(20))
        h.calls.set(true, another: true)
        h.timers.advance(by: .seconds(3))
        h.calls.set(false)
        #expect(h.model.statusPaused, "it began to ring only three seconds ago")
        h.timers.advance(by: .seconds(12))
        #expect(!h.model.statusPaused)
    }

    @Test func longCallHoldsUntilItEnds() {
        let h = RideHarness()
        h.calls.set(true)
        h.timers.advance(by: .seconds(60))
        #expect(h.model.statusPaused)
        h.calls.set(false)
        #expect(!h.model.statusPaused)
    }

    @Test func callAudioInterruptionDoesNotSilenceDirections() {
        let clock = ManualClock()
        let speech = FakeSpeech(), audio = FakeAudio()
        let voice = VoiceGuide(speech: speech, audio: audio)
        audio.onInterruption?(true)
        voice.callChanged(true)
        audio.onInterruption?(true)
        #expect(voice.holds.isEmpty && voice.holdReason == nil)
        voice.handle(NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0), observedAt: clock.now,
                                        state: .active, step: GuidanceStep(maneuver: .turnRight, distanceMetres: 50, sequence: 1),
                                        remainingMetres: 500, remainingSeconds: 60, measurementAt: clock.now), eligible: true)
        #expect(speech.texts == ["Now, turn right."])
        voice.callChanged(false)
        audio.onInterruption?(true)
        #expect(voice.holds == [.interruption], "other interruptions still pause voice")
    }
}
