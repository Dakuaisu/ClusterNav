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

    @Test func changingRouteChoicesOnTheWayFetchesTheLaterLegsAgain() {
        h.startRide(stop: h.fuel)
        h.spy.legs[0].answer(route(h.fuel.coordinate))
        h.wait(5)
        h.model.routePreferences.avoidTolls = true
        #expect(h.spy.legs.count == 2)
        h.spy.legs.last?.answer(route(h.fuel.coordinate))
        h.emit(.arrived)
        h.wait()
        h.model.continueJourney()
        #expect(h.spy.requests.last?.fallback != nil && h.spy.requests.last?.preferences.avoidTolls == true)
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
        #expect(h.model.routeApproach != nil && h.model.health.primary.message.hasPrefix("No directions from here"))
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

    @Test func offTheRouteWhereNoMapReachesKeepsTryingAndAsksAppleWhenSignalReturns() {
        h.connectivity.set(false)
        h.startRide()
        h.emit()
        h.wait()
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.failure(.noOfflineMap))
        #expect(h.model.routeOperation == .idle, "quietly")
        h.emit(.rerouting)
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 3, "a few hundred metres on there may be a map")
        h.spy.pendingReroute?(.failure(.noOfflineMap))
        h.wait()
        h.connectivity.set(true)
        #expect(h.spy.requests.count == 4, "at once when signal returns")
    }

    @Test func aNewDestinationWhereNoMapReachesSaysWhatIsMissing() {
        h.connectivity.set(false)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.spy.pendingRoute?(.failure(.noOfflineMap))
        guard case .failed(_, let message) = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        #expect(message == RouteRequestFailure.noOfflineMap.message)
    }

    /// Apple's time counts the traffic and the phone's can't, so the difference would be taken for a delay.
    @Test func anOnDeviceRouteIsNotComparedWithApplesTraffic() {
        for (source, checks) in [(RouteSource.apple, 1), (.onDevice, 0)] {
            let h = RideHarness()
            var held = route(h.spy.origin)
            held.option.source = source
            h.spy.heldRoute = held
            h.startRide()
            h.wait(299)
            h.emit()
            h.wait(1)
            #expect(h.spy.checks.count == checks, "\(source)")
        }
    }

    // MARK: Without signal the phone's own map can't show Apple's route

    /// On a route from `source`, a few seconds after the last position, with a phone that can find routes everywhere.
    private func riding(on source: RouteSource?, mapShows: Bool = true) -> RideHarness {
        let h = RideHarness(onDeviceRouter: OnDeviceRouter(engine: FakeRouteEngine(), packs: FakePacks(), executor: .immediate))
        h.model.showsOfflineMap = { mapShows }
        if let source {
            var held = route(h.spy.origin)
            held.option.source = source
            h.spy.heldRoute = held
        }
        h.startRide()
        h.emit()
        h.wait()
        h.emit()
        h.speech.finish()
        return h
    }

    private static let ownRoute = "No signal. Following a route found on this phone."

    @Test func losingSignalOnAnAppleRouteWithTheOfflineMapShowingPlansAgainOnThePhone() throws {
        let h = riding(on: .apple), before = h.spy.requests.count, session = h.session
        h.spy.options[0].source = .onDevice
        h.connectivity.set(false)
        let request = try #require(h.spy.requests.last)
        #expect(h.spy.requests.count == before + 1 && request.reason == .manual && request.session == session && request.target == h.office)
        h.spy.pendingReroute?(.success(()))
        #expect(h.model.routeOperation == .idle && h.spy.committed.count == 2 && h.speech.texts.filter { $0 == Self.ownRoute }.count == 1, "\(h.speech.texts)")
        h.connectivity.set(false)
        h.wait()
        #expect(h.speech.texts.filter { $0 == Self.ownRoute }.count == 1)
    }

    @Test func aQuietPlanThatFailsSaysNothingAndKeepsTheRoute() {
        let h = riding(on: .apple), said = h.speech.texts
        h.connectivity.set(false)
        #expect(h.spy.pendingReroute != nil)
        h.spy.pendingReroute?(.failure(.noRoute))
        #expect(h.model.routeOperation == .idle && h.speech.texts == said && h.spy.committed.count == 1)
        h.emit(metres: 200)
        #expect(h.model.health.directionEligible, "Apple's route goes on guiding")
    }

    @Test func losingSignalWithoutTheOfflineMapShowingChangesNothing() {
        let h = riding(on: .apple, mapShows: false), before = h.spy.requests.count
        h.connectivity.set(false)
        #expect(h.spy.requests.count == before)
    }

    @Test func losingSignalOnARouteFoundOnThePhoneChangesNothing() {
        let h = riding(on: .onDevice), before = h.spy.requests.count
        h.connectivity.set(false)
        #expect(h.spy.requests.count == before)
    }

    /// The provider holds no calculated route then.
    @Test func losingSignalOnASavedLineChangesNothing() {
        let h = riding(on: nil), before = h.spy.requests.count
        h.connectivity.set(false)
        #expect(h.spy.requests.count == before)
    }

    @Test func whereAppleKnowsNoWayBackItIsAskedAgainFurtherOn() {
        h.startRide()
        h.emit()
        h.wait()
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.failure(.unreachable("Directions are not available from this location.")))
        #expect(h.model.routeOperation == .idle)
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 3)
    }

    /// iOS ends requests by itself, for instance when it pauses the app. The rider cancelled nothing.
    @Test func aRequestIOSBrokeOffIsMadeAgain() {
        h.startRide()
        h.emit()
        h.wait()
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.failure(.cancelled))
        #expect(h.model.routeOperation == .idle)
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 3)
    }

    @Test func afterAFailedRerouteTheNextTimeOffTheRouteCounts() {
        h.startRide()
        h.emit()
        h.wait()
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.failure(.noRoute))
        #expect(h.model.routeOperation != .idle)
        h.emit()
        #expect(h.model.routeOperation == .idle, "back on the route by themselves")
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 3)
        h.spy.pendingReroute?(.failure(.throttled))
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.count == 4, "Apple's limit is over in a minute")
    }

    @Test func aRefusedChangeOfPlanDoesNotEndRerouting() {
        h.startRide()
        h.emit()
        h.wait()
        h.model.addStop(RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved))
        h.spy.pendingRoute?(.failure(.noRoute))
        #expect(h.model.routeOperation != .idle)
        h.wait()
        h.spy.onRerouteNeeded?()
        #expect(h.spy.requests.last?.reason == .offRoute)
    }

    /// The ride was stopped at the first of two stops; `heldRoutes` says whether its routes were written in time.
    private func interruptedAtAStop(heldRoutes: Bool = true) -> RideHarness {
        h.model.recovery.setEnabled(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false, stops: [
            RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved),
            RideDestination(coordinate: Coordinate(latitude: 12.99, longitude: 77.61)!, label: "Tea", provenance: .saved)])
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        h.emit(.arrived)
        h.model.heldRoutes.settle()
        if !heldRoutes { try? FileManager.default.removeItem(at: h.storage.appendingPathComponent("held-routes.json")) }
        return RideHarness(storage: h.storage, defaults: h.defaults)
    }

    @Test func eachLaterLegIsAskedForOnceAfterAnInterruption() {
        let again = interruptedAtAStop(heldRoutes: false)
        again.model.resumeRecovery()
        guard case .atStop = again.model.stage else { Issue.record("\(again.model.stage)"); return }
        #expect(again.spy.legs.map(\.from) == [h.fuel.coordinate])
        for leg in 0..<2 {
            again.spy.legs[leg].answer(route(h.fuel.coordinate))
            again.wait(10)
        }
        #expect(again.spy.legs.map(\.to) == [Coordinate(latitude: 12.99, longitude: 77.61)!, h.office])
    }

    @Test(arguments: [false, true]) func aRideResumedWhileInAGroupIsAGroupRide(_ atStop: Bool) {
        h.model.history.setEnabled(true)
        let again: RideHarness
        if atStop {
            again = interruptedAtAStop()
        } else {
            h.model.recovery.setEnabled(true)
            h.startRide()
            again = RideHarness(storage: h.storage, defaults: h.defaults)
        }
        #expect(again.model.history.rides.first?.about == RideAbout(title: "Office"))
        again.model.group.name = "Asha"
        again.model.startGroup()
        again.model.resumeRecovery()
        if !atStop {
            again.spy.pendingRoute?(.success(again.spy.options))
            again.model.startNavigation()
        }
        #expect(again.model.history.rides.first?.about == RideAbout(title: "Office", inGroup: true))
    }

    @Test func aGroupRideStaysOneWhenItIsResumedAlone() {
        h.model.history.setEnabled(true)
        h.model.recovery.setEnabled(true)
        h.startRide()
        h.model.group.name = "Asha"
        h.model.startGroup()
        h.model.group.leave()
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.resumeRecovery()
        again.spy.pendingRoute?(.success(again.spy.options))
        again.model.startNavigation()
        #expect(again.model.history.rides.first?.about == RideAbout(title: "Office", inGroup: true))
    }

    @Test func anInterruptedRideIsNotResumedAsASimulation() {
        let again = interruptedAtAStop()
        again.model.setSimulationMode(true)
        again.model.resumeRecovery()
        #expect(again.model.stage == .choosing && again.model.recoveryOffer != nil && again.model.ride == nil)
    }

    @Test func aSimulatedRideLeavesAnInterruptedOneAlone() {
        h.model.recovery.setEnabled(true)
        h.spy.heldRoute = route(h.office)
        h.startRide()
        h.model.heldRoutes.settle()
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        let before = again.model.recovery.journal
        again.model.setSimulationMode(true)
        for stops in [[RideDestination(coordinate: again.office, label: "Tea", provenance: .saved)], []] {
            again.model.propose(again.fuel.coordinate, label: "Fuel")
            again.model.confirmDestination(label: "Fuel", saveAsFavourite: false, stops: stops)
            again.model.startNavigation()
            again.wait(300)
            if stops.isEmpty {
                #expect(again.model.guidance?.state == .arrived)
            } else {
                guard case .atStop = again.model.stage else { Issue.record("\(again.model.stage)"); return }
            }
            again.model.stopNavigation()
        }
        #expect(again.model.recovery.journal == before && before.lastCommitted != nil)
        again.model.setSimulationMode(false)
        again.model.resumeRecovery()
        #expect(again.spy.requests.last?.fallback?.route == h.spy.heldRoute?.route)
    }

    /// What can't be read is left over from an earlier ride, not from the one going on.
    @Test func discardingAnUnreadableRecordLeavesTheCurrentRideAlone() throws {
        try FileManager.default.createDirectory(at: h.storage, withIntermediateDirectories: true)
        try Data(#"{"schemaVersion":99}"#.utf8).write(to: h.storage.appendingPathComponent("recovery.json"))
        h.defaults.set(true, forKey: "recoveryEnabled")
        let h = RideHarness(storage: h.storage, defaults: h.defaults)
        #expect(h.model.recovery.isBlocked)
        h.startRide(stop: h.fuel)
        h.spy.legs[0].answer(route(h.fuel.coordinate))
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit()
        h.wait()
        h.model.reportBlockedRoad(metres: 500)
        h.spy.pendingReroute?(.success(()))
        h.model.discardRecovery()
        #expect(h.model.blocked.count == 1 && !h.model.recovery.isBlocked)
        h.model.heldRoutes.settle()
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        #expect(again.model.recoveryOffer?.rideID == h.model.ride?.id, "and it can be resumed from now on")
        again.model.resumeRecovery()
        #expect(again.spy.requests.last?.avoiding.count == 1)
        h.emit(.arrived, generation: 1)
        h.wait()
        h.model.continueJourney()
        #expect(h.spy.requests.last?.reason == .nextLeg && h.spy.requests.last?.fallback != nil)
    }

    @Test func aBlockedRoadOfAnInterruptedRideIsNotPartOfASimulation() {
        h.model.recovery.setEnabled(true)
        h.startRide()
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit()
        h.wait()
        h.model.reportBlockedRoad(metres: 500)
        h.spy.pendingReroute?(.success(()))
        h.model.heldRoutes.settle()
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.resumeRecovery()
        again.spy.pendingRoute?(.success(again.spy.options))
        again.model.cancelPreview()
        again.model.setSimulationMode(true)
        again.startRide()
        #expect(again.model.isRiding && again.model.blocked.isEmpty)
    }

    @Test func aBlockedRoadOutlivesAnInterruptionButNotTheRide() {
        h.model.recovery.setEnabled(true)
        h.startRide()
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit()
        h.wait()
        h.model.reportBlockedRoad(metres: 500)
        h.spy.pendingReroute?(.success(()))
        h.model.heldRoutes.settle()
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.resumeRecovery()
        #expect(again.spy.requests.last?.avoiding.count == 1)
        again.spy.pendingRoute?(.failure(.network))
        again.wait()
        again.model.propose(again.fuel.coordinate, label: "Fuel")
        again.model.confirmDestination(label: "Fuel", saveAsFavourite: false)
        #expect(again.spy.requests.last?.reason == .initial && again.spy.requests.last?.avoiding.isEmpty == true)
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
        h.model.heldRoutes.settle()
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
        #expect(await h.model.saveAsRoute(track).isSaved)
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

    // MARK: A phone that can find routes itself

    /// Without a connection. Apple is `directions`, and nobody ought to ask it.
    private func offline(covers: @escaping @MainActor () -> Bool = { true }) -> (provider: AppleNavigationProvider, phone: FakeDirections) {
        let phone = FakeDirections()
        let client = FallbackDirectionsClient(online: directions, onDevice: phone, mode: .onFailure, timers: timers, isOnline: { false }, canAnswer: { true },
                                              covers: { _ in covers() })
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: client, legDirections: FakeDirections())
        provider.isOffline = { false }
        return (provider, phone)
    }

    private func ask(_ provider: AppleNavigationProvider, _ request: NavigationRouteRequest, at place: Coordinate? = nil) -> () -> Result<PreparedRoute, RouteRequestFailure>? {
        final class Box { var result: Result<PreparedRoute, RouteRequestFailure>? }
        let box = Box()
        provider.prepareRoute(request) { box.result = $0 }
        location.deliver(place ?? at(0, 20), clock: timers.clock)
        return { box.result }
    }

    private func found(_ source: RouteSource = .onDevice) -> Result<[PlannedCandidate], RouteRequestFailure> {
        var route = FakeDirections.route(from: origin)
        route.option.source = source
        return .success([route])
    }

    @Test func offTheRouteWithoutSignalThePhoneFindsTheWay() throws {
        let (provider, phone) = offline(), result = ask(provider, request(.offRoute))
        phone.answer(found())
        let route = try #require(result()).get()
        #expect(route.options.first?.source == .onDevice && !route.savedEarlier && directions.queries.isEmpty)
    }

    @Test func aRouteThePhoneCannotFindIsNotBlamedOnTheSignal() {
        let (provider, phone) = offline(), result = ask(provider, request(.initial))
        phone.answer(.failure(.noRoute))
        guard case .failure(.noRoute)? = result() else { Issue.record("\(String(describing: result()))"); return }
    }

    @Test func whereNoOfflineMapReachesTheRiderIsStillShownTheWayBack() throws {
        final class Reach { var covers = true }
        let reach = Reach(), session = SessionID()
        let (provider, phone) = offline(covers: { reach.covers }), first = ask(provider, request(.initial, session: session), at: origin)
        phone.answer(found())
        #expect(provider.commitPreparedRoute(try #require(first()).get().handle, option: 0))
        var last: NavigationSnapshot?
        provider.onSnapshot = { last = $0 }
        provider.onRerouteNeeded = { [provider] in provider.prepareRoute(request(.offRoute, session: session, generation: 1)) { _ in } }
        provider.startGuidance()
        reach.covers = false
        for place in [at(0, 100), at(0, 150), at(-100, 200), at(-150, 200), at(-200, 200), at(-200, 200), at(-200, 200)] {
            timers.advance(by: .seconds(5))
            location.deliver(place, clock: timers.clock)
        }
        #expect(last?.state == .rerouting && provider.approach != nil && phone.queries.count == 1 && directions.queries.isEmpty)
        withExtendedLifetime(provider) {}
    }

    @Test func aSavedRouteIsStillRiddenToWhereNoOfflineMapReaches() throws {
        let (provider, _) = offline(covers: { false })
        let line = try #require(RouteLine(points: (0...100).map { at(3_000, Double($0) * 20) }))
        var wanted = request(.initial)
        wanted.follow = FollowedRoute(ref: SavedRouteRef(id: UUID()), name: "Trail", line: line)
        let route = try #require(ask(provider, wanted, at: origin)()).get()
        #expect(route.approach?.compass == "east" && route.options.first?.name == "Trail")
    }

    @Test func anInterruptedRideIsRoutedAfreshOnThePhone() throws {
        let (provider, phone) = offline()
        let result = ask(provider, request(.recovery, fallback: FakeDirections.route(from: origin)))
        phone.answer(found())
        let route = try #require(result()).get()
        #expect(!route.savedEarlier && route.options.first?.source == .onDevice, "and not the route from before the interruption")
        let (uncovered, _) = offline(covers: { false })
        let earlier = try #require(ask(uncovered, request(.recovery, fallback: FakeDirections.route(from: origin)))()).get()
        #expect(earlier.savedEarlier, "where no map reaches it still is that one")
    }

    /// Leaves a route going north at 15 m/s and asks for another.
    private func reroute(speed: Double, avoiding: [BlockedRoad] = []) {
        var wanted = request(.offRoute)
        wanted.avoiding = avoiding
        location.deliver(origin, speed: speed, course: 42, clock: timers.clock)
        provider.prepareRoute(wanted) { _ in }
        if directions.queries.isEmpty { location.deliver(at(0, 5), speed: speed, course: 42, clock: timers.clock) }
    }

    @Test func aRerouteOnTheMoveCarriesTheCourse() {
        reroute(speed: 15)
        #expect(directions.queries.last?.heading == 42)
    }

    @Test func aRerouteAtAStandstillHasNoCourse() {
        reroute(speed: 0.5)
        #expect(directions.queries.count == 1 && directions.queries[0].heading == nil)
    }

    @Test func blockedRoadsTravelWithTheQuery() throws {
        let road = try #require(BlockedRoad([at(0, 300), at(0, 800)]))
        reroute(speed: 15, avoiding: [road])
        #expect(directions.queries.last?.avoiding == [road])
    }

    @Test func theSecondHalfOfAWayRoundHasNoHeading() throws {
        let road = try #require(BlockedRoad([at(0, 100), at(0, 450)]))
        reroute(speed: 15, avoiding: [road])
        directions.answer(.success([FakeDirections.route(from: origin)]))
        #expect(directions.queries.count == 2 && directions.queries[1].heading == 42, "to a place beside it")
        let aside = directions.queries[1].destination
        var way = FakeDirections.route(from: origin)
        way.line = [origin, aside]
        way.route = PlannedRoute(steps: [PlannedStep(points: way.line, instructions: "")], expectedTravelSeconds: 60)
        directions.answer(.success([way]))
        #expect(directions.queries.count == 3 && directions.queries[2].origin == aside && directions.queries[2].heading == nil && directions.queries[2].avoiding == [road])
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

    @Test func aSavedRouteBeyondTheLastRoadCanStillBeRiddenTo() throws {
        let line = try #require(RouteLine(points: (0...100).map { at(3_000, Double($0) * 20) }))
        var wanted = request(.initial), result: Result<PreparedRoute, RouteRequestFailure>?
        wanted.follow = FollowedRoute(ref: SavedRouteRef(id: UUID()), name: "Trail", line: line)
        let refusal = RouteRequestFailure.unreachable("Directions are not available to this destination.")
        location.deliver(origin, clock: timers.clock)
        provider.prepareRoute(wanted) { result = $0 }
        directions.answer(.failure(refusal))
        #expect(try #require(result).get().approach?.compass == "east")
        provider.prepareRoute(request(.recovery, fallback: FakeDirections.route(from: origin))) { result = $0 }
        directions.answer(.failure(refusal))
        #expect((try? result?.get()) == nil, "Apple's reason is shown instead of an older route through a closed road")
    }

    // MARK: Taking a saved route up again after the app was closed

    /// 10 km north, 1 km east of the origin. The rider stands 500 m beside it, half way along.
    private func halfWay(_ reason: RouteReason, session: SessionID = SessionID(), generation: Int = 0) throws -> NavigationRouteRequest {
        var wanted = request(reason, session: session, generation: generation)
        let line = try #require(RouteLine(points: (0...200).map { at(1_000, Double($0) * 50 - 4_000) }))
        wanted.follow = FollowedRoute(ref: SavedRouteRef(id: Self.loop), name: "Loop", line: line)
        return wanted
    }

    private static let loop = UUID()

    @Test(arguments: [RouteReason.recovery, .nextLeg]) func aSavedRouteTakenUpHalfWayIsNotBegunAgainWithoutAConnection(_ reason: RouteReason) throws {
        provider.isOffline = { true }
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(at(500, 1_000), clock: timers.clock)
        provider.prepareRoute(try halfWay(reason)) { result = $0 }
        if result == nil {
            timers.advance(by: .seconds(1))
            location.deliver(at(500, 1_000), clock: timers.clock)
        }
        let route = try #require(result).get()
        #expect(abs((route.approach?.metres ?? 0) - 522) < 10)
        #expect(provider.commitPreparedRoute(route.handle, option: 0))
        var last: NavigationSnapshot?
        provider.onSnapshot = { last = $0 }
        provider.startGuidance()
        timers.advance(by: .seconds(5))
        location.deliver(at(600, 1_000), clock: timers.clock)
        #expect(last?.state == .rerouting && (provider.approach?.metres ?? .infinity) < 500, "\(String(describing: provider.approach))")
        timers.advance(by: .seconds(5))
        location.deliver(at(1_000, 600), clock: timers.clock)
        #expect(last?.state == .active && provider.approach == nil, "met a little before the place they were sent to")
        #expect(abs((last?.remainingMetres ?? 0) - 5_400) < 10)
    }

    /// A stop before the line should not send the rider back to its beginning.
    @Test func aSavedRouteNotYetReachedIsTakenUpNearTheStop() throws {
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(at(500, 1_000), clock: timers.clock)
        provider.prepareRoute(try halfWay(.initial)) { result = $0 }
        directions.answer(.success([FakeDirections.route(from: at(500, 1_000))]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        result = nil
        provider.prepareRoute(request(.replacement)) { result = $0 }
        directions.answer(.success([FakeDirections.route(from: at(500, 1_000))]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.stop()
        timers.advance(by: .seconds(60))
        location.deliver(at(500, 1_000), clock: timers.clock)
        provider.prepareRoute(try halfWay(.nextLeg)) { _ in }
        if !directions.isWaiting {
            timers.advance(by: .seconds(1))
            location.deliver(at(500, 1_000), clock: timers.clock)
        }
        #expect((directions.queries.last?.destination.distance(to: at(1_000, 1_150)) ?? .infinity) < 5)
    }

    @Test func aSavedRouteRiddenBeforeIsTakenUpAnewAfterAStop() throws {
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(at(1_000, 5_000), clock: timers.clock)
        var earlier = try halfWay(.initial)
        earlier.follow?.joinsNearest = true
        provider.prepareRoute(earlier) { result = $0 }
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.startGuidance()
        for y in [5_000.0, 5_050] {
            timers.advance(by: .seconds(5))
            location.deliver(at(1_000, y), clock: timers.clock)
        }
        provider.stop()
        result = nil
        timers.advance(by: .seconds(60))
        location.deliver(origin, clock: timers.clock)
        provider.prepareRoute(request(.initial)) { result = $0 }
        directions.answer(.success([FakeDirections.route(from: origin)]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.stop()
        timers.advance(by: .seconds(60))
        location.deliver(at(500, 1_000), clock: timers.clock)
        provider.prepareRoute(try halfWay(.nextLeg)) { _ in }
        if !directions.isWaiting {
            timers.advance(by: .seconds(1))
            location.deliver(at(500, 1_000), clock: timers.clock)
        }
        #expect((directions.queries.last?.destination.distance(to: at(1_000, 1_150)) ?? .infinity) < 5)
    }

    @Test(arguments: [RouteReason.recovery, .nextLeg]) func aWrongTurnOnTheWayToItDoesNotLeadToItsBeginning(_ reason: RouteReason) throws {
        let session = SessionID()
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(at(500, 1_000), clock: timers.clock)
        provider.prepareRoute(try halfWay(reason, session: session)) { result = $0 }
        if !directions.isWaiting {
            timers.advance(by: .seconds(1))
            location.deliver(at(500, 1_000), clock: timers.clock)
        }
        let join = try #require(directions.queries.last?.destination)
        #expect(join.distance(to: at(1_000, 1_150)) < 5)
        directions.answer(.success([PlannedCandidate(
            route: PlannedRoute(steps: [PlannedStep(points: [at(500, 1_000), join], instructions: "Arrive")], expectedTravelSeconds: 60),
            line: [at(500, 1_000), join],
            option: RouteOption(id: 0, name: "", distanceMetres: 520, expectedSeconds: 60, hasTolls: false, hasHighways: false))]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.startGuidance()
        timers.advance(by: .seconds(5))
        location.deliver(at(500, 800), clock: timers.clock)
        provider.prepareRoute(try halfWay(.offRoute, session: session, generation: 1)) { _ in }
        #expect((directions.queries.last?.destination.distance(to: at(1_000, 950)) ?? .infinity) < 5)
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
        h.groupTransport.answers = false
        h.connectivity.set(true)
        h.wait(8)
        #expect(h.groupTransport.connects == 2 && h.model.group.connection == .online)
    }

    @Test func aFriendsLateMessageDoesNotProveTheConnection() throws {
        let invite = try #require(h.model.group.membership?.invite)
        h.groupTransport.answers = false
        h.connectivity.set(true)
        h.wait(1)
        h.groupTransport.onText?("0 " + (try GroupMessage(rider: UUID(), sent: 1, name: "Ravi").sealed(for: invite)))
        h.wait(8)
        #expect(h.groupTransport.connects == 2)
    }

    @Test func aMessageIsCalledSentOnlyOnceTheRelayHasIt() {
        let group = h.model.group
        h.groupTransport.answers = false
        group.say(.help)
        #expect(group.noteIsWaiting && group.banner?.text == "Sending: needs help")
        group.say(.fuel)
        #expect(group.banner?.text == "Still sending: needs help", "nothing takes its place until it is out")
        h.wait(26)
        #expect(group.noteIsWaiting && group.banner?.text == "Will send when you're back online: needs help")
        h.groupTransport.answers = true
        h.wait(4)
        #expect(!group.noteIsWaiting && group.banner?.text == "Sent: needs help" && h.groupTransport.connects == 2)
        group.say(.allGood)
        #expect(group.banner?.text == "Sent: all good")
    }

    /// Cloudflare answers pings by itself, also while the relay drops what comes too fast.
    @Test func aMessageTheRelayDroppedIsSentAgainAndNotCalledSent() {
        let group = h.model.group
        h.groupTransport.isFlooding = true
        group.say(.help)
        group.meet(at: h.office)
        #expect(group.noteIsWaiting && group.meetIsWaiting && group.banner?.text == "Sending: needs help")
        h.wait(4)
        #expect(group.noteIsWaiting)
        h.groupTransport.isFlooding = false
        h.wait(2)
        #expect(!group.noteIsWaiting && !group.meetIsWaiting && group.banner?.text == "Sent: needs help")
    }

    @Test func anOlderRelayIsAskedWithAPing() {
        let relay = FakeRelay()
        relay.version = 1
        let h = RideHarness(relay: relay), group = h.model.group
        group.name = "Asha"
        h.model.startGroup()
        h.groupTransport.answers = false
        group.say(.fuel)
        #expect(group.noteIsWaiting)
        h.groupTransport.answers = true
        h.wait(2)
        #expect(!group.noteIsWaiting && group.banner?.text == "Sent: stopping for fuel" && h.groupTransport.connects == 1)
    }

    @Test func oneUnansweredPingDoesNotEndTheConnectionLater() {
        h.groupTransport.answers = false
        h.wait(12)
        h.groupTransport.answers = true
        h.wait(12)
        h.connectivity.set(true)
        h.wait(8)
        #expect(h.groupTransport.connects == 1)
    }

    /// iOS paused the app on a connection that looked fine but carried nothing any more.
    @Test(arguments: [900, 7_200]) func aCallForHelpThatNeverGotOutIsNotForgotten(_ seconds: Int) {
        let group = h.model.group
        (h.groupTransport.answers, h.groupTransport.isFlooding) = (false, true)
        group.say(.help)
        h.wait(2)
        h.clock.advance(by: .seconds(seconds))
        h.model.foregroundSafetyCheck()
        #expect(group.noteIsWaiting)
        (h.groupTransport.answers, h.groupTransport.isFlooding) = (true, false)
        h.wait(4)
        #expect(!group.noteIsWaiting && group.banner?.text == "Sent: needs help")
    }

    @Test func aGroupThatRanOutWhileTheAppWasPausedIsNotJoinedAgain() {
        h.clock.advance(by: .seconds(13 * 3_600))
        h.model.foregroundSafetyCheck()
        #expect(!h.model.group.isActive && h.groupTransport.connects == 1)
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

@MainActor
struct EstimateTests {
    let h = RideHarness()

    private func guess(_ metres: Int, near: Bool = false) -> GuidanceEstimate {
        GuidanceEstimate(step: GuidanceStep(maneuver: .turnLeft, distanceMetres: metres, sequence: 3), isNear: near)
    }

    @Test func aGapInGPSIsEstimatedOnThePhoneOnly() {
        let transport = RecordingTransport()
        let pump = h.attachBike(transport)
        func answer() { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }
        h.startRide()
        h.emit()
        answer()
        h.spy.guess = guess(800)
        for _ in 0..<3 { h.wait(1); answer() }
        #expect(h.model.estimate == nil, "the last position is still good")
        for _ in 0..<4 { h.wait(1); answer() }
        #expect(h.model.estimate?.step.distanceMetres == 800 && h.model.health.estimating)
        #expect(!h.model.health.directionEligible && transport.writes.last == TbtFrame.stop(), "the dashboard is cleared as before")
        #expect(h.speech.texts.filter { $0.contains("No GPS") }.isEmpty)
        h.spy.guess = guess(400)
        h.wait(3)
        h.spy.guess = guess(100, near: true)
        h.wait(3)
        #expect(h.speech.texts.filter { $0.hasPrefix("No GPS. In about 400 metres, turn left") }.count == 1)
        #expect(!h.speech.texts.contains { $0.hasPrefix("Now") })
        h.speech.finish()
        h.spy.guess = nil
        h.wait(2)
        #expect(h.model.estimate == nil && h.speech.texts.last == "Directions are paused until GPS is back.")
        h.emit()
        #expect(h.model.health.directionEligible && !h.model.health.estimating)
    }

    @Test func gpsComingBackEndsTheEstimateQuietly() {
        h.startRide()
        h.emit()
        h.spy.guess = guess(900)
        h.wait(8)
        #expect(h.model.estimate != nil)
        h.emit()
        #expect(h.model.estimate == nil && h.model.health.directionEligible)
        #expect(!h.speech.texts.contains { $0.contains("paused") })
        h.model.stopNavigation()
        #expect(h.model.estimate == nil)
    }

    @Test func theProviderGuessesFromTheLastSpeedOnTheRoute() throws {
        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation(), directions = FakeDirections()
        let origin = Coordinate(latitude: 12.97, longitude: 77.59)!
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: directions, legDirections: FakeDirections())
        var result: Result<PreparedRoute, RouteRequestFailure>?
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0),
                                                     target: origin, title: "", preferences: RoutePreferences(), reason: .initial,
                                                     alternatives: false, fix: .initial)) { result = $0 }
        location.deliver(origin, clock: timers.clock)
        directions.answer(.success([FakeDirections.route(from: origin)]))
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.startGuidance()
        timers.advance(by: .seconds(5))
        location.onSamples?([LocationSample(coordinate: FakeDirections.point(origin, x: 0, y: 50), horizontalAccuracy: 5,
                                            timestamp: timers.clock.wallNow, speed: 10)])
        #expect(provider.estimate(at: timers.clock.now) == nil)
        timers.advance(by: .seconds(1))
        location.onSamples?([LocationSample(coordinate: FakeDirections.point(origin, x: 0, y: 60), horizontalAccuracy: 40,
                                            timestamp: timers.clock.wallNow)])
        timers.advance(by: .seconds(14))
        #expect(provider.estimate(at: timers.clock.now)?.step.distanceMetres == 300, "a fix without a speed doesn't stop it")
        location.onSamples?([LocationSample(coordinate: FakeDirections.point(origin, x: 0, y: 200), horizontalAccuracy: 5,
                                            timestamp: timers.clock.wallNow)])
        timers.advance(by: .seconds(6))
        #expect(provider.estimate(at: timers.clock.now) == nil, "an old speed is no speed")
        provider.stop()
        #expect(provider.estimate(at: timers.clock.now) == nil)
    }
}
