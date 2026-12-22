import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OfflineRideTests {
    let h = RideHarness()

    private func route(_ from: Coordinate) -> PlannedCandidate { FakeDirections.route(from: from) }

    @Test func laterLegsAreFetchedAheadAndUsedAtTheStop() throws {
        h.startRide(stop: h.fuel)
        #expect(h.spy.legs.count == 1 && h.spy.legs[0].from == h.fuel.coordinate && h.spy.legs[0].to == h.office)
        h.spy.legs[0].answer(route(h.fuel.coordinate))
        h.wait(10)
        #expect(h.spy.legs.count == 1, "nothing is asked for twice")
        h.emit(.arrived)
        h.wait()
        h.model.continueJourney()
        #expect(h.spy.requests.last?.reason == .nextLeg && h.spy.requests.last?.fallback != nil)
        h.model.stopNavigation()
        h.wait()
        h.startRide()
        #expect(h.spy.requests.last?.fallback == nil)
    }

    @Test func legsWaitForAConnection() {
        h.connectivity.set(false)
        h.startRide(stop: h.fuel)
        #expect(h.spy.legs.isEmpty)
        h.connectivity.set(true)
        #expect(h.spy.legs.count == 1)
    }

    @Test func offTheRouteWithoutSignalKeepsTryingByItself() {
        h.startRide()
        h.emit()
        h.wait()
        h.spy.onRerouteNeeded?()
        h.spy.approach = RouteApproach(metres: 700, bearing: 90)
        h.spy.pendingReroute?(.failure(.network))
        #expect(h.model.routeOperation == .idle)
        h.emit(.rerouting)
        #expect(h.model.routeApproach != nil && h.model.health.primary.message.hasPrefix("No connection for directions"))
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 3)
        h.spy.pendingReroute?(.failure(.timedOut))
        h.wait()
        h.connectivity.set(false)
        #expect(h.spy.requests.count == 3)
        h.connectivity.set(true)
        #expect(h.spy.requests.count == 4, "at once when signal returns")
        h.spy.pendingReroute?(.failure(.noRoute))
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 4, "Apple's own refusal is left to the rider")
    }

    @Test func anInterruptedRideHasItsRouteUntilItEnds() throws {
        let file = h.storage.appendingPathComponent("held-routes.json")
        func written() -> Bool {
            for _ in 0..<100 where !FileManager.default.fileExists(atPath: file.path) { usleep(20_000) }
            return FileManager.default.fileExists(atPath: file.path)
        }
        h.model.recovery.setEnabled(true)
        h.spy.heldRoute = route(h.office)
        h.startRide()
        #expect(written())
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.resumeRecovery()
        #expect(again.spy.requests.last?.fallback?.route == h.spy.heldRoute?.route)
        again.spy.heldRoute = route(h.office)
        again.spy.pendingRoute?(.success(again.spy.options))
        again.model.startNavigation()
        again.model.stopNavigation()
        for _ in 0..<100 where FileManager.default.fileExists(atPath: file.path) { usleep(20_000) }
        #expect(!FileManager.default.fileExists(atPath: file.path), "deleted with the ride")
    }

    @Test func nothingIsWrittenWithoutConsentToResumeRides() {
        h.spy.heldRoute = route(h.office)
        h.startRide()
        usleep(200_000)
        #expect(!FileManager.default.fileExists(atPath: h.storage.appendingPathComponent("held-routes.json").path))
    }

    @Test func aRecordedRideBecomesARouteOfferedWhenNoneCanBeFound() async throws {
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        let points = (0...60).map { i in
            RideTrackPoint(coordinate: FakeDirections.point(h.office, x: 0, y: Double(i) * 20 - 1_200),
                           timestamp: start.addingTimeInterval(Double(i) * 2), horizontalAccuracy: 5)
        }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "x", endedAt: start.addingTimeInterval(120),
                              complete: true, segments: [points])
        #expect(await h.model.saveAsRoute(track).hasPrefix("Saved."))
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.failure(.network))
        guard case .failed(let pending, _) = h.model.stage else { Issue.record("expected a failure"); return }
        let ref = try #require(h.model.savedRoutes(to: pending).first)
        #expect(!ref.reversed)
        h.wait()
        h.model.rideRoute(ref)
        #expect(h.spy.requests.last?.follow?.ref == ref)
        let home = AppModel.PendingDestination(coordinate: points[0].coordinate, label: "Home")
        #expect(h.model.savedRoutes(to: home).first?.reversed == true)
    }
}

@MainActor
struct OfflineProviderTests {
    let timers = ManualRideTimers(clock: ManualClock())
    let location = FakeLocation()
    let directions = FakeDirections()
    let provider: AppleNavigationProvider
    let origin = Coordinate(latitude: 12.97, longitude: 77.59)!

    init() {
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                           location: location, directions: directions, legDirections: FakeDirections())
    }

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(origin, x: x, y: y) }

    private func request(_ reason: RouteReason, fallback: PlannedCandidate? = nil, session: SessionID = SessionID(),
                         generation: Int = 0) -> NavigationRouteRequest {
        NavigationRouteRequest(operationID: UUID(), session: session, generation: RouteGeneration(generation), target: at(-400, 500),
                               title: "Office", preferences: RoutePreferences(), reason: reason, alternatives: false, fix: .initial,
                               fallback: fallback)
    }

    @Test func anInterruptedRouteGoesOnFromWhereTheRiderIs() throws {
        var result: Result<PreparedRoute, RouteRequestFailure>?
        provider.prepareRoute(request(.recovery, fallback: FakeDirections.route(from: origin))) { result = $0 }
        location.deliver(at(0, 300), clock: timers.clock)
        #expect(directions.isWaiting && result == nil, "a fresh route is still the first choice")
        timers.advance(by: .seconds(12))
        let route = try #require(result).get()
        #expect(route.savedEarlier && route.approach == nil && abs(route.options[0].distanceMetres - 600) < 5)
        var last: NavigationSnapshot?
        provider.onSnapshot = { last = $0 }
        #expect(provider.commitPreparedRoute(route.handle, option: 0))
        provider.startGuidance()
        location.deliver(at(0, 320), clock: timers.clock)
        #expect(last?.state == .active && last?.step?.maneuver == .turnLeft && abs((last?.step?.distanceMetres ?? 0) - 180) < 5)
    }

    @Test func aKnownLackOfConnectionIsNotWaitedFor() throws {
        provider.isOffline = { true }
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.onSamples?([])
        provider.prepareRoute(request(.nextLeg, fallback: FakeDirections.route(from: origin))) { result = $0 }
        location.deliver(at(120, 0), clock: timers.clock)
        let route = try #require(result).get()
        #expect(directions.queries.isEmpty && route.approach?.compass == "north-west", "across the car park to where it starts")
        var states: [NavigationState] = []
        provider.onSnapshot = { states.append($0.state) }
        #expect(provider.commitPreparedRoute(route.handle, option: 0))
        provider.startGuidance()
        location.deliver(at(60, 0), clock: timers.clock)
        timers.advance(by: .seconds(5))
        location.deliver(at(5, 40), clock: timers.clock)
        #expect(states.first == .rerouting && states.last == .active && provider.approach == nil)
    }

    @Test func leavingTheRouteOfflinePointsBackToItAndRejoinsAnywhereAhead() throws {
        let session = SessionID()
        var result: Result<PreparedRoute, RouteRequestFailure>?
        provider.prepareRoute(request(.initial, session: session)) { result = $0 }
        location.deliver(origin, clock: timers.clock)
        directions.answer(.success([FakeDirections.route(from: origin)]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        var last: NavigationSnapshot?
        provider.onSnapshot = { last = $0 }
        provider.onRerouteNeeded = { [provider] in
            provider.prepareRoute(request(.offRoute, session: session, generation: 1)) { _ in }
        }
        provider.startGuidance()
        provider.isOffline = { true }
        for y in [50.0, 100, 150] {
            timers.advance(by: .seconds(5))
            location.deliver(at(0, y), clock: timers.clock)
        }
        for x in [-100.0, -150, -200, -200, -200] {
            timers.advance(by: .seconds(5))
            location.deliver(at(x, 200), clock: timers.clock)
        }
        #expect(last?.state == .rerouting && provider.approach != nil && directions.queries.count == 1)
        for y in [350.0, 495] {
            timers.advance(by: .seconds(5))
            location.deliver(at(-200, y), clock: timers.clock)
        }
        #expect(last?.state == .active && provider.approach == nil)
    }
}

@MainActor
struct GroupConnectionTests {
    let h = RideHarness()

    init() {
        h.model.group.name = "Asha"
        h.model.startGroup()
    }

    @Test func signalComingBackReconnectsAtOnce() {
        h.groupTransport.reachable = false
        h.groupTransport.drop()
        h.groupTransport.onClose?(nil)
        h.wait(100)
        h.groupTransport.reachable = true
        let before = h.groupTransport.connects
        h.connectivity.set(true)
        #expect(h.model.group.connection == .online && h.groupTransport.connects == before + 1)
    }

    @Test func aConnectionThatDiedWithTheOldNetworkIsReplacedInSeconds() {
        h.wait(20)
        h.connectivity.set(true)
        h.wait(8)
        #expect(h.groupTransport.connects == 1, "it answered")
        h.groupTransport.answersPings = false
        h.connectivity.set(true)
        h.wait(8)
        #expect(h.groupTransport.connects == 2 && h.model.group.connection == .online)
    }

    @Test func aMessageWrittenWithoutSignalIsSentWhenItReturns() {
        func offline(_ seconds: Int, note: GroupMessage.Note) -> String? {
            h.groupTransport.reachable = false
            h.groupTransport.drop()
            h.groupTransport.onClose?(nil)
            h.model.group.say(note)
            h.wait(seconds)
            h.groupTransport.reachable = true
            h.connectivity.set(true)
            return h.model.group.banner?.text
        }
        #expect(offline(120, note: .fuel) == "Sent: stopping for fuel")
        h.wait(60)
        #expect(offline(400, note: .wait) == nil, "too old to be useful")
        #expect(offline(400, note: .help) == "Sent: needs help")
    }
}
