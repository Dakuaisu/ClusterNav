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
        let search = try #require(h.spy.checks.last)
        #expect(search.request.target == h.office && search.request.generation == RouteGeneration(1))
        let offer = offer()
        search.answer(RouteCheck(offer: offer))
        #expect(h.model.fasterRoute == offer && offer.minutes == 6)
        return offer
    }

    @Test func replacingADeferredOfferDiscardsItsPreparedRoute() throws {
        let monitor = RouteMonitor(clock: h.clock, timers: h.timers, voice: h.model.voice)
        monitor.onDiscard = { [h] in h.spy.discardPrepared($0) }
        let first = offer(), next = offer()
        monitor.answered(monitor.beginCheck(), RouteCheck(offer: first), isWanted: true,
                         .init(fasterRoutes: true, switches: false, traffic: false), canPresentRoutine: false)
        monitor.answered(monitor.beginCheck(), RouteCheck(offer: next), isWanted: true,
                         .init(fasterRoutes: true, switches: false, traffic: false))
        #expect(h.spy.discarded.contains(first.handle))
        #expect(monitor.fasterRoute == next)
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
        #expect(h.spy.checks.count == 2, "and it keeps looking")
    }

    /// A route that will switch itself must still be announced in Essential.
    @Test(arguments: [true, false]) func essentialSpeaksOnlyAnAutomaticOffer(_ switches: Bool) throws {
        h.model.voiceStyle = .essential
        h.model.switchesToFasterRoutes = switches
        _ = try offered()
        h.speech.finish()
        #expect(h.speech.texts.contains { $0.contains("faster route") } == switches)
    }

    @Test(arguments: [true, false]) func anOfferNotTakenGoesAwayForAWhile(_ tapped: Bool) throws {
        h.model.switchesToFasterRoutes = tapped
        let offer = try offered()
        if tapped { h.model.declineFasterRoute() } else { h.wait(60) }
        #expect(h.model.fasterRoute == nil && h.spy.discarded == [offer.handle] && h.spy.fasterCommitted.isEmpty)
        for minute in [10, 15, 20] {
            rideToCheck(tapped || minute > 10 ? 300 : 240)
            h.spy.checks.last?.answer(RouteCheck(offer: self.offer()))
            #expect((h.model.fasterRoute != nil) == (minute == (tapped ? 20 : 25)), "\(minute)")
        }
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

    @Test func anImminentTurnDefersTheEarlyAutomaticSwitch() throws {
        let offer = try offered()
        let line = try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)]))
        h.spy.riddenLine = (line, 4_850)
        h.emit(metres: 40)
        #expect(h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == offer)
        h.wait(1)
        h.emit(metres: 300)
        h.wait(1)
        h.emit(metres: 300)
        #expect(h.spy.fasterCommitted == [offer.handle])
    }

    @Test func anImminentTurnDefersTheAutomaticCountdown() throws {
        let offer = try offered()
        h.wait(28)
        h.emit(metres: 40)
        h.wait(2)
        #expect(h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == offer)
        h.wait(1)
        h.emit(metres: 300)
        h.wait(28)
        h.emit(metres: 300)
        h.wait(2)
        #expect(h.spy.fasterCommitted == [offer.handle])
    }

    @Test func aCrashAlertDefersTheAutomaticCountdown() throws {
        h.model.crashWatch.setEnabled(true)
        let offer = try offered()
        h.wait(28)
        h.emit()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident)
        h.wait(2)
        #expect(h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == offer)
        h.model.crashWatch.okay(incident.id)
        h.wait(29)
        h.emit()
        h.wait(1)
        #expect(h.spy.fasterCommitted == [offer.handle])
    }

    @Test func priorityKeepsTurnAndWarningWithHelpButDefersRoutineCards() {
        var input = RideAlertPriority.Input(imminentTurn: true, bend: true, hazard: true, groupHelp: true, routeFailure: true)
        var selection = RideAlertPriority.select(input)
        #expect(selection.turn && selection.warning && selection.groupHelp)
        #expect(!selection.routeFailure && !selection.routine && !selection.automaticSwitch)
        input.guidanceEligible = false
        selection = RideAlertPriority.select(input)
        #expect(!selection.turn && !selection.warning && selection.groupHelp && !selection.routine)
        input.crash = true
        selection = RideAlertPriority.select(input)
        #expect(!selection.turn && !selection.warning && !selection.groupHelp && !selection.automaticSwitch)
        input = RideAlertPriority.Input(routeFailure: true)
        selection = RideAlertPriority.select(input)
        #expect(selection.routeFailure && !selection.routine)
        input.routeFailure = false
        selection = RideAlertPriority.select(input)
        #expect(selection.routine && selection.automaticSwitch)
    }

    @Test func anOfferWaitsToBeAnnouncedUntilTheTurnHasPassed() throws {
        h.startRide()
        rideToCheck()
        let search = try #require(h.spy.checks.last)
        h.emit(metres: 40)
        let offer = offer()
        search.answer(RouteCheck(offer: offer))
        for _ in 0..<5 { h.speech.finish() }
        #expect(h.model.fasterRoute == offer)
        #expect(!h.speech.texts.contains { $0.contains("faster route") })
        h.wait(1)
        h.emit(metres: 300)
        for _ in 0..<5 { h.speech.finish() }
        #expect(h.speech.texts.contains { $0.contains("faster route") })
    }

    @Test func anOfferQueuedBeforeATurnIsNotSpokenDuringIt() throws {
        _ = try offered()
        h.emit(metres: 40)
        for _ in 0..<5 { h.speech.finish() }
        #expect(!h.speech.texts.contains { $0.contains("faster route") })
    }

    /// The turn-off may already be behind the rider, for instance in a tunnel.
    @Test func aTapWithoutACurrentPositionWaitsForOne() throws {
        h.model.switchesToFasterRoutes = false
        let offer = try offered()
        h.wait(6)
        #expect(!h.model.health.directionEligible)
        #expect(!h.model.takeFasterRoute() && h.spy.fasterCommitted.isEmpty && h.model.fasterRoute == offer)
        h.emit()
        #expect(h.model.takeFasterRoute() && h.spy.fasterCommitted == [offer.handle])
    }

    @Test func aTurnOnTheOldRouteIsNotSpokenOverTheSwitch() throws {
        _ = try offered()
        h.speech.finish()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])), 4_850)
        h.emit(metres: 300)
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
        _ = r.run([.fix(x: 0, y: 1_000, speed: 10)])
        let step = try #require(r.model.guidance?.step)
        #expect(abs(step.distanceMetres - 2_000) <= 100 && step.maneuver == .turnRight)
    }

    @Test func aRerouteOrTheEndOfTheRideDropsIt() throws {
        _ = try offered()
        h.model.requestReroute(.manual)
        #expect(h.model.fasterRoute == nil)
        h.spy.pendingReroute?(.success(()))
        h.wait(299)
        h.emit(generation: 1)
        h.wait(1)
        let late = try #require(h.spy.checks.last)
        #expect(h.spy.checks.count == 2)
        h.model.stopNavigation()
        late.answer(RouteCheck(offer: offer()))
        #expect(h.model.fasterRoute == nil)
        h.wait(2_000)
        #expect(h.spy.checks.count == 2)
    }

    @Test func otherChoicesWithdrawAnOfferMadeForTheOldOnes() throws {
        let offer = try offered()
        h.model.routePreferences.avoidTolls = true
        #expect(h.model.fasterRoute == nil && h.spy.discarded == [offer.handle])
        h.wait(60)
        #expect(h.spy.fasterCommitted.isEmpty)
    }

    @Test func nothingIsAskedOfflineOrWhenTurnedOff() {
        h.startRide()
        h.connectivity.set(false)
        rideToCheck()
        #expect(h.spy.checks.isEmpty)
        h.connectivity.set(true)
        h.model.looksForFasterRoutes = false
        h.model.warnsOfTraffic = false
        rideToCheck()
        #expect(h.spy.checks.isEmpty)
    }

    /// The real provider, from the search to guiding along the other road.
    @Test func theOtherRoadIsRiddenFromWhereTheRiderIs() async throws {
        let timers = ManualRideTimers(clock: ManualClock()), location = FakeLocation(), directions = FakeDirections(), faster = FakeDirections()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: directions, legDirections: FakeDirections(),
                                               checkDirections: faster)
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
        var offer: RouteCheck?
        provider.checkRoute(request(1), secondsLeft: 900) { offer = $0 }
        #expect(faster.queries.last?.alternatives == true)
        faster.answer(.success([planned([at(0, 0), at(0, 2_000), at(800, 2_000), at(800, 9_000), at(0, 9_000)], 700), planned([at(0, 0), at(0, 9_000)], 1_300)]))
        for _ in 0..<500 where offer == nil { try await Task.sleep(for: .milliseconds(5)) }
        let found = try #require(offer?.offer)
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

    // MARK: Traffic

    private func check(_ seconds: Double, _ metres: Double, offer: FasterRouteOffer? = nil) {
        rideToCheck()
        h.spy.checks.last?.answer(RouteCheck(offer: offer, left: .init(seconds: seconds, metres: metres)))
    }

    /// Traffic remains visible without interrupting Essential directions.
    @Test func essentialShowsTrafficWithoutSpeakingIt() {
        h.model.voiceStyle = .essential
        h.startRide()
        check(3_600, 60_000)
        check(4_200, 55_000)
        h.speech.finish()
        #expect(h.model.trafficDelay != nil && !h.speech.texts.contains { $0.hasPrefix("Traffic ahead") })
    }

    @Test func delaysThatAddUpAreMentionedOnceEvenAfterADeclinedOffer() {
        h.startRide()
        check(3_600, 60_000, offer: offer())
        h.model.declineFasterRoute()
        check(3_420, 55_000)
        #expect(h.model.trafficDelay == nil, "two minutes")
        check(3_240, 50_000)
        h.speech.finish()
        h.speech.finish()
        check(3_060, 45_000)
        #expect((5...7).contains(h.model.trafficDelay ?? 0))
        h.speech.finish()
        #expect(h.speech.texts.contains { $0.hasPrefix("Traffic ahead") })
        h.wait(60)
        #expect(h.model.trafficDelay == nil)
        h.wait(239)
        h.emit()
        h.wait(1)
        h.spy.checks.last?.answer(RouteCheck(left: .init(seconds: 2_760, metres: 40_000)))
        #expect(h.model.trafficDelay == nil, "not the same delay again")
    }

    @Test func aFasterRouteIsOfferedInsteadOfTheDelay() {
        h.startRide()
        check(3_600, 60_000)
        check(3_900, 55_000, offer: offer())
        #expect(h.model.trafficDelay == nil && h.model.fasterRoute != nil)
    }

    @Test func eachSettingWorksWithoutTheOther() {
        h.model.warnsOfTraffic = false
        h.startRide()
        check(3_600, 60_000)
        check(4_200, 55_000)
        #expect(h.model.trafficDelay == nil)
        h.model.warnsOfTraffic = true
        h.model.looksForFasterRoutes = false
        check(4_800, 50_000, offer: offer())
        #expect(h.model.fasterRoute == nil && h.model.trafficDelay != nil && h.spy.discarded.count == 1)
        h.model.warnsOfTraffic = false
        let asked = h.spy.checks.count
        rideToCheck()
        #expect(h.spy.checks.count == asked)
    }

    /// The real provider: the arrival time follows the road being ridden.
    @Test func theArrivalTimeFollowsTraffic() async throws {
        let r = AppReplayRunner()
        func at(_ y: Double) -> Coordinate { FakeDirections.point(r.origin, x: 0, y: y) }
        func planned(_ from: Double, _ seconds: Double) -> PlannedCandidate {
            PlannedCandidate(route: PlannedRoute(steps: [PlannedStep(points: [at(from), at(9_000)], instructions: "")], expectedTravelSeconds: seconds),
                             line: [at(from), at(9_000)],
                             option: RouteOption(id: 0, name: "", distanceMetres: 9_000 - from, expectedSeconds: seconds, hasTolls: false, hasHighways: false))
        }
        _ = r.run([.fix(x: 0, y: 0, speed: 5), .confirm])
        r.directions.answer(.success([planned(0, 1_800)]))
        _ = r.run([.start, .advance(milliseconds: 298_000), .fix(x: 0, y: 1_500, speed: 5), .advance(milliseconds: 2_000)])
        #expect(r.model.guidance?.remainingSeconds == 1_500)
        r.faster.answer(.success([planned(1_500, 2_100)]))
        for _ in 0..<500 where r.model.trafficDelay == nil { try await Task.sleep(for: .milliseconds(5)) }
        #expect(r.model.trafficDelay == 10)
        _ = r.run([.fix(x: 0, y: 1_510, speed: 5)])
        #expect(abs((r.model.guidance?.remainingSeconds ?? 0) - 2_097) <= 2)
    }
}
