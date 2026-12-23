import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct FasterRouteTests {
    let h = RideHarness()

    private func offer(_ handle: UUID = UUID(), forkAlong: Double = 5_000) -> FasterRouteOffer {
        FasterRouteOffer(handle: PreparedRouteHandle(id: handle), option: h.spy.options[1], savedSeconds: 400, forkAlong: forkAlong)
    }

    /// Rides until the first check is due, with a current position at that moment.
    private func rideToCheck(_ seconds: Int = 300) {
        h.wait(seconds - 1)
        h.emit(generation: h.model.guidance?.generation.value ?? 0)
        h.wait(1)
    }

    private func offered() throws -> FasterRouteOffer {
        h.startRide()
        rideToCheck()
        let search = try #require(h.spy.fasterSearches.last)
        #expect(search.request.target == h.office && search.request.generation == RouteGeneration(1))
        let offer = offer()
        search.answer(offer)
        #expect(h.model.fasterRoute == offer && offer.minutes == 6)
        return offer
    }

    @Test func aFasterRouteIsAskedAboutAndOnlyTakenOnATap() throws {
        h.model.switchesToFasterRoutes = false
        let offer = try offered()
        h.speech.finish()
        #expect(h.speech.texts.contains { $0.contains("faster route") && $0.contains("6 minutes") })
        #expect(h.spy.fasterCommitted.isEmpty, "nothing changes by itself")
        h.model.takeFasterRoute()
        #expect(h.spy.fasterCommitted == [offer.handle] && h.model.fasterRoute == nil)
        h.emit(generation: 0)
        h.emit(metres: 250, generation: 1)
        #expect(h.model.guidance?.generation == RouteGeneration(1) && h.model.isRiding)
        rideToCheck()
        #expect(h.spy.fasterSearches.count == 2, "and it keeps looking")
    }

    @Test(arguments: [true, false]) func anOfferNotTakenGoesAwayForAWhile(_ tapped: Bool) throws {
        h.model.switchesToFasterRoutes = tapped
        let offer = try offered()
        if tapped { h.model.declineFasterRoute() } else { h.wait(60) }
        #expect(h.model.fasterRoute == nil && h.spy.discarded == [offer.handle] && h.spy.fasterCommitted.isEmpty)
        rideToCheck(600)
        #expect(h.spy.fasterSearches.count == 1)
        rideToCheck(300)
        #expect(h.spy.fasterSearches.count == 2)
    }

    @Test func theOfferEndsBeforeTheWaysPart() throws {
        h.model.switchesToFasterRoutes = false
        _ = try offered()
        let line = try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)]))
        h.spy.riddenLine = (line, 4_800)
        h.emit()
        #expect(h.model.fasterRoute != nil)
        h.spy.riddenLine = (line, 4_950)
        h.emit()
        #expect(h.model.fasterRoute == nil)
    }

    @Test func anUnansweredOfferIsTaken() throws {
        #expect(h.model.switchesToFasterRoutes, "unless turned off")
        let offer = try offered()
        h.wait(28)
        h.emit()
        #expect(h.spy.fasterCommitted.isEmpty)
        h.wait(2)
        #expect(h.spy.fasterCommitted == [offer.handle] && h.model.fasterRoute == nil)
        h.speech.finish()
        h.speech.finish()
        #expect(h.speech.texts.contains("Switched to the faster route."))
        h.emit(generation: 1)
        #expect(h.model.guidance?.generation == RouteGeneration(1))
    }

    @Test func cancellingKeepsTheRoute() throws {
        _ = try offered()
        h.model.declineFasterRoute()
        h.wait(29)
        h.emit()
        h.wait(120)
        #expect(h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == nil)
    }

    @Test func itSwitchesEarlyForANearTurnOffButNotTooLate() throws {
        for (along, taken) in [(4_700.0, false), (4_850, true), (4_950, false)] {
            let test = FasterRouteTests()
            _ = try test.offered()
            test.h.spy.riddenLine = (try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])), along)
            test.h.emit()
            #expect(test.h.spy.fasterCommitted.isEmpty != taken, "\(along)")
            #expect((test.h.model.fasterRoute != nil) == (along == 4_700))
        }
    }

    @Test func itNeverSwitchesWhileThePositionIsLost() throws {
        _ = try offered()
        h.wait(30)
        #expect(h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == nil)
    }

    @Test func aTurnOnTheOldRouteIsNotSpokenOverTheSwitch() throws {
        _ = try offered()
        h.speech.finish()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])), 4_850)
        h.emit(metres: 40)
        #expect(h.spy.fasterCommitted.count == 1)
        #expect(h.speech.texts.last == "Switched to the faster route.", "\(h.speech.texts)")
        let stops = h.speech.stops
        h.wait(1)
        h.emit(metres: 5_000, generation: 1)
        #expect(h.speech.stops == stops, "the first position on the new route doesn't cut it off")
    }

    /// The real provider: into a tunnel right after the switch.
    @Test func theTunnelEstimateCarriesOverToTheNewRoute() async throws {
        let r = AppReplayRunner()
        func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(r.origin, x: x, y: y) }
        func planned(_ points: [Coordinate], _ seconds: Double) -> PlannedCandidate {
            PlannedCandidate(route: PlannedRoute(steps: zip(points, points.dropFirst()).map { PlannedStep(points: [$0, $1], instructions: "Turn right") },
                                                 expectedTravelSeconds: seconds), line: points,
                             option: RouteOption(id: 0, name: "Bypass", distanceMetres: 9_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false))
        }
        _ = r.run([.fix(x: 0, y: 0, speed: 10), .confirm])
        r.directions.answer(.success([planned([at(0, 0), at(0, 9_000)], 900)]))
        _ = r.run([.start, .advance(milliseconds: 298_000), .fix(x: 0, y: 600, speed: 10), .advance(milliseconds: 2_000)])
        #expect(r.faster.queries.count == 1)
        r.faster.answer(.success([planned([at(0, 600), at(0, 3_000), at(800, 3_000), at(800, 9_000), at(0, 9_000)], 500),
                                  planned([at(0, 600), at(0, 9_000)], 1_300)]))
        for _ in 0..<500 where r.model.fasterRoute == nil { try await Task.sleep(for: .milliseconds(5)) }
        _ = r.run([.advance(milliseconds: 28_000), .fix(x: 0, y: 900, speed: 10), .advance(milliseconds: 2_500)])
        #expect(r.model.fasterRoute == nil && r.model.isRiding && r.provider.riddenLine?.line.length ?? 0 > 8_500)
        _ = r.run([.advance(milliseconds: 6_000)])
        let guess = try #require(r.model.estimate)
        #expect(abs(guess.step.distanceMetres - 2_000) <= 100 && guess.step.maneuver == .turnRight)
    }

    @Test func aRerouteOrTheEndOfTheRideDropsIt() throws {
        _ = try offered()
        h.model.requestReroute(.manual)
        #expect(h.model.fasterRoute == nil)
        h.spy.pendingReroute?(.success(()))
        h.wait(299)
        h.emit(generation: 1)
        h.wait(1)
        let late = try #require(h.spy.fasterSearches.last)
        #expect(h.spy.fasterSearches.count == 2)
        h.model.stopNavigation()
        late.answer(offer())
        #expect(h.model.fasterRoute == nil)
        h.wait(2_000)
        #expect(h.spy.fasterSearches.count == 2)
    }

    @Test func nothingIsAskedOfflineOrWhenTurnedOff() {
        h.startRide()
        h.connectivity.set(false)
        rideToCheck()
        #expect(h.spy.fasterSearches.isEmpty)
        h.connectivity.set(true)
        h.model.looksForFasterRoutes = false
        rideToCheck()
        #expect(h.spy.fasterSearches.isEmpty)
    }

    /// The real provider, from the search to guiding along the other road.
    @Test func theOtherRoadIsRiddenFromWhereTheRiderIs() async throws {
        let timers = ManualRideTimers(clock: ManualClock()), location = FakeLocation(), directions = FakeDirections(), faster = FakeDirections()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: directions, legDirections: FakeDirections(),
                                               fasterDirections: faster)
        func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(h.office, x: x, y: y) }
        func planned(_ points: [Coordinate], _ seconds: Double) -> PlannedCandidate {
            PlannedCandidate(route: PlannedRoute(steps: zip(points, points.dropFirst()).map { PlannedStep(points: [$0, $1], instructions: "Turn right") },
                                                 expectedTravelSeconds: seconds), line: points,
                             option: RouteOption(id: 0, name: "Bypass", distanceMetres: 9_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false))
        }
        func request(_ generation: Int) -> NavigationRouteRequest {
            NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(generation), target: at(0, 9_000),
                                   title: "", preferences: RoutePreferences(), reason: .initial, alternatives: true, fix: .initial)
        }
        location.deliver(at(0, 0), speed: 10, clock: timers.clock)
        var handle: PreparedRouteHandle?
        provider.prepareRoute(request(0)) { handle = try? $0.get().handle }
        directions.answer(.success([planned([at(0, 0), at(0, 9_000)], 900)]))
        #expect(provider.commitPreparedRoute(try #require(handle), option: 0))
        provider.startGuidance()
        var offer: FasterRouteOffer??
        provider.findFasterRoute(request(1), secondsLeft: 900) { offer = .some($0) }
        #expect(faster.queries.last?.alternatives == true)
        faster.answer(.success([planned([at(0, 0), at(0, 2_000), at(800, 2_000), at(800, 9_000), at(0, 9_000)], 700), planned([at(0, 0), at(0, 9_000)], 1_300)]))
        for _ in 0..<500 where offer == nil { try await Task.sleep(for: .milliseconds(5)) }
        let found = try #require(offer ?? nil)
        #expect(found.savedSeconds == 600 && abs(found.forkAlong - 2_000) <= 100)
        #expect(provider.riddenLine?.line.length ?? 0 < 9_100, "still on the old route")
        timers.advance(by: .seconds(30))
        location.deliver(at(0, 600), speed: 20, clock: timers.clock)
        #expect(provider.commitFasterRoute(found))
        var last: NavigationSnapshot?
        provider.onSnapshot = { last = $0 }
        timers.advance(by: .seconds(1))
        location.deliver(at(0, 620), speed: 20, clock: timers.clock)
        #expect(last?.generation == RouteGeneration(1) && last?.state == .active)
        #expect(abs((last?.step?.distanceMetres ?? 0) - 1_380) <= 30, "\(String(describing: last?.step))")
        #expect(abs((last?.remainingMetres ?? 0) - 9_980) <= 60)
    }
}
