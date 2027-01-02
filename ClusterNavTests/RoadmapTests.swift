import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RoadmapTests {
    let relay = FakeRelay()
    let h: RideHarness
    let friend: RideHarness

    init() {
        h = RideHarness(relay: relay)
        friend = RideHarness(relay: relay)
        h.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
    }

    private func point(_ x: Double, _ y: Double) -> Coordinate {
        FakeDirections.point(Coordinate(latitude: 12.97, longitude: 77.59)!, x: x, y: y)
    }

    private func fix(_ place: Coordinate, speed: Double) -> AdmittedFix {
        AdmittedFix(sample: LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: h.clock.wallNow, speed: speed),
                    measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
    }

    private func loseBike(at place: Coordinate, speed: Double) {
        let pump = h.attachBike(RecordingTransport())
        h.spy.lastFix = fix(place, speed: speed)
        h.model.bike.disconnect()
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
    }

    // MARK: Parked bike

    @Test func aLinkLostWhileMovingParksTheBikeWhereItStops() {
        h.startRide()
        loseBike(at: point(0, 0), speed: 14)
        #expect(h.model.parked.spot == nil && h.parking.requests == 0, "nobody parks at 50 km/h")
        h.spy.onFix?(fix(point(0, 400), speed: 9))
        #expect(h.model.parked.spot == nil)
        h.wait()
        h.spy.onFix?(fix(point(0, 900), speed: 0))
        #expect(h.model.parked.spot?.coordinate == point(0, 900))
        h.wait()
        h.spy.onFix?(fix(point(0, 1_400), speed: 8))
        h.wait()
        h.spy.onFix?(fix(point(0, 2_000), speed: 0.3))
        #expect(h.model.parked.spot?.coordinate == point(0, 2_000), "the last stop counts")
    }

    @Test func aFailedParkingFixDoesNotSaveAnOldPosition() {
        h.startRide()
        loseBike(at: point(0, 0), speed: 14)
        h.wait(61)
        h.model.stopNavigation()
        #expect(h.parking.requests == 1)
        h.parking.pending?(nil)
        #expect(h.model.parked.spot == nil)
    }

    @Test func walkingAwayLeavesTheBikeWhereItStopped() {
        h.startRide()
        loseBike(at: point(0, 0), speed: 14)
        h.wait()
        h.spy.onFix?(fix(point(0, 900), speed: 0))
        for metres in [60.0, 120, 200] {
            h.wait(40)
            h.spy.onFix?(fix(point(metres, 900), speed: 1.4))
            h.spy.onFix?(fix(point(metres, 900), speed: 0))
        }
        #expect(h.model.parked.spot?.coordinate == point(0, 900), "standing in a queue for tea")
        h.model.stopNavigation()
        #expect(h.parking.requests == 0 && h.model.parked.spot?.coordinate == point(0, 900))
    }

    /// With the phone locked, iOS gives no position to an app that has just stopped using them.
    @Test(arguments: ["ride", "stop", "free"]) func theBikeIsLookedForBeforeTheRidesPositionsStop(_ kind: String) {
        if kind == "free" { h.model.startFreeRide() } else { h.startRide(stop: kind == "stop" ? h.fuel : nil) }
        loseBike(at: point(0, 0), speed: 14)
        var asked: [Int] = []
        h.spy.onStop = { [h] in asked.append(h.parking.requests) }
        if kind == "stop" { h.emit(.arrived) } else { h.model.stopNavigation() }
        #expect(asked.first == 1 && h.parking.requests == 1)
    }

    /// The bike is still running, so it hasn't been parked, and that needs a position.
    @Test func positionsGoOnUntilTheBikeIsParked() {
        h.startRide()
        let pump = h.attachBike(RecordingTransport())
        h.emit(.arrived)
        h.wait(30 * 60)
        #expect(h.spy.rests == 0)
        h.model.bike.disconnect()
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
        h.wait(10 * 60)
        #expect(h.spy.rests == 1)
        h.wait(30 * 60)
        #expect(h.spy.rests == 1)
    }

    /// GPS stops there, and the ride may go on without the bike's link.
    @Test func theBikeCanBeParkedAtAStopOnTheWay() {
        h.startRide(stop: h.fuel)
        loseBike(at: point(0, 0), speed: 14)
        h.wait()
        h.emit(.arrived)
        #expect(h.parking.requests == 1)
        h.parking.pending?(LocationSample(coordinate: point(0, 900), horizontalAccuracy: 5, timestamp: h.clock.wallNow))
        #expect(h.model.parked.spot?.coordinate == point(0, 900))
        h.wait()
        h.model.continueJourney()
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        h.spy.onFix?(fix(point(0, 1_400), speed: 12))
        h.wait()
        h.spy.onFix?(fix(point(0, 3_000), speed: 0))
        #expect(h.model.parked.spot?.coordinate == point(0, 3_000), "not where it stood before")
    }

    @Test func aLinkLostAtSpeedWithAPoorPositionDoesNotParkOnTheHighway() {
        h.startRide()
        let pump = h.attachBike(RecordingTransport())
        var poor = fix(point(0, 0), speed: 20)
        poor.sample.horizontalAccuracy = 45
        h.spy.lastFix = poor
        h.model.bike.disconnect()
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
        #expect(h.parking.requests == 0 && h.model.parked.spot == nil)
        h.spy.onFix?(fix(point(0, 3_000), speed: 0))
        #expect(h.model.parked.spot?.coordinate == point(0, 3_000))
    }

    @Test func theRidersOwnPinIsKeptAtTheSameStopOnly() {
        _ = h.attachBike(RecordingTransport())
        h.model.saveParkedBike()
        h.parking.pending?(LocationSample(coordinate: point(0, 0), horizontalAccuracy: 5, timestamp: h.clock.wallNow))
        loseBike(at: point(60, 0), speed: 0)
        #expect(h.model.parked.spot?.coordinate == point(0, 0))
        loseBike(at: point(3_000, 0), speed: 0)
        #expect(h.model.parked.spot?.coordinate == point(3_000, 0))
    }

    // MARK: Stops ahead

    @Test func stopsAheadAreFoundOnARideAndComeNext() throws {
        let finder = FakeStopFinder()
        h.model.stopSearcher.finder = finder
        h.startRide()
        h.emit()
        let line = try #require(RouteLine(points: [point(0, 0), point(0, 50_000)]))
        h.spy.riddenLine = (line, 10_000)
        let pump = point(200, 14_000), behind = point(0, 2_000)
        finder.found = [StopCandidate(name: "Pump", coordinate: pump), StopCandidate(name: "Behind", coordinate: behind)]
        finder.seconds = ["\(pump.latitude),\(pump.longitude)": 720]
        finder.direct = 600
        h.model.findStops(.fuel)
        guard case .results(.fuel, let stops) = h.model.stopSearch else {
            Issue.record("expected results, got \(h.model.stopSearch)")
            return
        }
        #expect(stops.map(\.name) == ["Pump"] && stops[0].addedSeconds == 120, "nothing already passed")
        #expect(abs((stops[0].aheadMetres ?? 0) - 4_000) < 20)
        h.wait()
        h.model.chooseStop(stops[0])
        #expect(h.spy.requests.last?.target == pump && h.spy.requests.last?.reason == .replacement)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.isRiding && h.model.ride?.itinerary.stops.count == 1 && h.model.ride?.itinerary.final.label == "Office")
    }

    // MARK: Route choices

    @Test func routeChoicesInThePreviewAskOnceAfterTheLastTap() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.routePreferences = RoutePreferences(avoidTolls: true)
        h.timers.advance(by: .milliseconds(500))
        h.model.routePreferences = RoutePreferences(avoidTolls: true, avoidHighways: true)
        #expect(h.spy.routeRequests == 1)
        h.timers.advance(by: .seconds(3))
        #expect(h.spy.routeRequests == 2)
        #expect(h.spy.requests.last?.preferences == RoutePreferences(avoidTolls: true, avoidHighways: true))
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.routePreferences = RoutePreferences()
        h.model.cancelPreview()
        h.timers.advance(by: .seconds(5))
        #expect(h.spy.routeRequests == 2 && h.model.stage == .choosing)
    }

    // MARK: Group

    private func joinBoth() throws {
        h.model.startGroup()
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
    }

    @Test func aSharedPlanIsConfirmedFirstOrReplacesARideWhenReady() throws {
        try joinBoth()
        h.startRide(stop: h.fuel)
        h.model.sharePlanWithGroup()
        #expect(friend.model.group.roster.plan?.places.map(\.label) == ["Fuel", "Office"] && h.model.group.roster.plan == nil)
        #expect(friend.model.group.banner?.text == "Asha shared a route to follow")

        friend.model.showingGroup = true
        friend.model.followGroupPlan()
        #expect(!friend.model.showingGroup && friend.model.stage == .choosing, "waits for the sheet to close")
        friend.model.groupSheetClosed()
        guard case .confirming(let pending) = friend.model.stage else {
            Issue.record("expected the confirmation, got \(friend.model.stage)")
            return
        }
        #expect(pending.label == "Office" && pending.stops.map(\.label) == ["Fuel"] && friend.spy.routeRequests == 0)
        friend.model.cancelDestination()

        friend.model.propose(point(9_000, 0), label: "Elsewhere")
        friend.model.confirmDestination(label: "Elsewhere", saveAsFavourite: nil)
        friend.spy.pendingRoute?(.success(friend.spy.options))
        friend.model.startNavigation()
        friend.wait()
        friend.model.followGroupPlan()
        #expect(friend.model.ride?.itinerary.final.label == "Elsewhere", "kept until the new route is ready")
        friend.spy.pendingRoute?(.success(friend.spy.options))
        #expect(friend.model.isRiding && friend.model.ride?.itinerary.final.label == "Office")
    }

    /// The relay keeps it for them, or the next one that is sent has it: an older relay keeps nothing.
    @Test(arguments: [2, 1]) func someoneJoiningLaterStillGetsThePlan(_ version: Int) throws {
        relay.version = version
        h.model.startGroup()
        h.startRide()
        h.model.sharePlanWithGroup()
        for metres in [0.0, 20, 40] {
            h.spy.shareHandler?(LocationSample(coordinate: point(0, metres), horizontalAccuracy: 5, timestamp: h.clock.wallNow, speed: 10))
            h.wait(2)
        }
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        #expect(friend.model.group.riders.map(\.name) == ["Asha"], "the relay had her last message")
        #expect((friend.model.group.roster.plan != nil) == (version == 2))
        h.timers.advance(by: .seconds(22))
        #expect(friend.model.group.roster.plan?.places.last?.label == "Office")
        #expect(h.groupTransport.connects == 1 && friend.model.group.riders.count == 1)
    }

    @Test func aRouteThatWasReplacedIsNotKeptForLaterRiders() throws {
        try joinBoth()
        h.startRide()
        h.model.sharePlanWithGroup()
        h.wait(4)
        friend.model.propose(point(9_000, 0), label: "Elsewhere")
        friend.model.confirmDestination(label: "Elsewhere", saveAsFavourite: nil)
        friend.spy.pendingRoute?(.success(friend.spy.options))
        friend.clock.advance(by: .seconds(10))
        friend.model.sharePlanWithGroup()
        #expect(h.model.group.offeredPlan == nil)
        h.wait(12)
        let later = RideHarness(relay: relay)
        later.model.group.name = "Meera"
        later.model.joinGroup(try #require(h.model.group.membership?.invite))
        #expect(later.model.group.roster.plan?.places.last?.label == "Elsewhere")
        #expect(later.speech.texts.filter { $0.contains("shared a route") } == ["Ravi shared a route to follow"])
    }

    @Test func aPlanTheRelayDroppedIsSentAgainSoon() throws {
        try joinBoth()
        h.startRide()
        h.groupTransport.isFlooding = true
        h.model.sharePlanWithGroup()
        h.wait(2)
        #expect(h.model.group.planIsWaiting && friend.model.group.roster.plan == nil)
        h.groupTransport.isFlooding = false
        h.wait(2)
        #expect(!h.model.group.planIsWaiting && friend.model.group.roster.plan != nil)
    }

    @Test func aReplacedRouteIsTakenBackEvenIfTheRelayDropsThat() throws {
        try joinBoth()
        h.startRide()
        h.model.sharePlanWithGroup()
        h.wait(4)
        friend.startRide()
        friend.clock.advance(by: .seconds(10))
        h.groupTransport.isFlooding = true
        friend.model.sharePlanWithGroup()
        #expect(h.model.group.offeredPlan == nil)
        h.wait(12)
        h.groupTransport.isFlooding = false
        h.wait(4)
        let invite = try #require(h.model.group.membership?.invite)
        friend.model.group.leave()
        let later = RideHarness(relay: relay)
        later.model.group.name = "Meera"
        later.model.joinGroup(invite)
        #expect(later.model.group.riders.map(\.name) == ["Asha"] && later.model.group.roster.plan == nil)
    }

    @Test func aPlanIsKeptAgainAfterReconnectingEvenIfTheRelayDropsThat() throws {
        h.model.startGroup()
        h.startRide()
        h.model.sharePlanWithGroup()
        let hear = h.groupTransport.onText
        h.groupTransport.onText = { [transport = h.groupTransport] in
            if $0.hasPrefix("relay") { transport.isFlooding = true }
            hear?($0)
        }
        h.groupTransport.drop()
        h.groupTransport.onClose?(nil)
        h.wait(1)
        #expect(h.groupTransport.connects == 2 && h.groupTransport.isFlooding)
        h.model.group.say(.fuel)
        h.groupTransport.isFlooding = false
        h.wait(4)
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        #expect(friend.model.group.roster.plan?.places.last?.label == "Office")
    }

    @Test func fallingBehindTheLeadIsSaidOnce() throws {
        try joinBoth()
        friend.model.group.role = .lead
        for _ in 0..<5 {
            for (rider, y) in [(h, 0.0), (friend, 3_000)] {
                rider.spy.shareHandler?(LocationSample(coordinate: point(0, y), horizontalAccuracy: 5,
                                                       timestamp: rider.clock.wallNow, speed: 12, course: 0))
                rider.wait(5)
            }
        }
        #expect(h.speech.texts == ["You are 3 kilometres behind Ravi, the lead"])
        #expect(h.spy.markers.first?.name == "Ravi · Lead")
    }

    @Test func allGoodTakesBackACallForHelp() throws {
        try joinBoth()
        friend.model.group.say(.help)
        #expect(h.model.group.banner?.urgent == true)
        friend.model.group.say(.allGood)
        #expect(h.model.group.banner?.text == "Ravi: all good" && h.model.group.banner?.urgent == false)
    }

    // MARK: Voice actions

    @Test func voiceActionsSayWhatHappened() async throws {
        #expect(h.model.skipStopByVoice().english == AppModel.notRiding && h.model.spokenRideStatus() == AppModel.notRiding)
        #expect(await h.model.tellGroupByVoice(.fuel) == "You're not in a group ride.")
        #expect(h.model.showParkedBike() == "No parked spot is saved." && h.model.selectedTab == .bike)
        h.startRide(stop: h.fuel)
        h.emit()
        let status = h.model.spokenRideStatus()
        #expect(status.hasPrefix("4.0 km to Fuel, arriving at") && status.contains("turn left"))
        h.wait()
        #expect(h.model.skipStopByVoice().english == "Skipping Fuel. Finding a route to Office.")
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.skipStopByVoice().english == "There's no stop left to skip.")
        try joinBoth()
        #expect(await h.model.tellGroupByVoice(.wait) == "Sent to your group.")
        #expect(friend.model.group.banner?.text == "Asha: wait for me")
    }

    // MARK: Without a connection

    @Test func aSavedRouteStartsWithoutAConnectionAndGuidesFromWhereItIsMet() throws {
        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation(), directions = FakeDirections()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers,
                                               defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: directions)
        let line = try #require(RouteLine(points: (0...150).map { point(0, Double($0) * 20) }))
        var states: [NavigationState] = []
        var remaining: Int?
        var reroutes = 0
        provider.onSnapshot = { states.append($0.state); remaining = $0.remainingMetres }
        provider.onRerouteNeeded = { reroutes += 1 }
        func request(follow: Bool) -> NavigationRouteRequest {
            NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0),
                                   target: line.points.last!, title: "Nandi", preferences: RoutePreferences(), reason: .initial,
                                   alternatives: true, fix: .initial,
                                   follow: follow ? FollowedRoute(ref: SavedRouteRef(id: UUID()), name: "Nandi", line: line) : nil)
        }
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(point(-2_000, 0), clock: timers.clock)
        provider.prepareRoute(request(follow: false)) { result = $0 }
        location.deliver(point(-2_000, 0), clock: timers.clock)
        directions.answer(.failure(.network))
        #expect((try? result?.get()) == nil, "an ordinary route still needs a connection")

        provider.prepareRoute(request(follow: true)) { result = $0 }
        directions.answer(.failure(.network))
        let route = try #require(result).get()
        #expect(route.approach?.compass == "east" && abs((route.approach?.metres ?? 0) - 2_000) < 10)
        #expect(provider.commitPreparedRoute(route.handle, option: 0))
        provider.startGuidance()
        for x in stride(from: -1_800.0, to: -100, by: 200) {
            timers.advance(by: .seconds(10))
            location.deliver(point(x, 600), clock: timers.clock)
        }
        #expect(states.allSatisfy { $0 == .rerouting } && reroutes == 3 && provider.riddenLine == nil, "no invented turns")
        #expect(provider.approach != nil)
        timers.advance(by: .seconds(10))
        location.deliver(point(0, 600), clock: timers.clock)
        #expect(states.last == .active && provider.approach == nil)
        #expect(abs((remaining ?? 0) - 2_400) < 10, "from where the rider met it")
    }

    @Test func approachingARouteIsExplainedInsteadOfCalledRerouting() {
        h.startRide()
        h.spy.approach = RouteApproach(metres: 3_000, bearing: 44)
        h.emit(.rerouting)
        #expect(h.model.health.primary.message.hasPrefix("No directions from here"))
        #expect(h.speech.texts == ["No directions from here. Your route is 3 kilometres to the north-east."])
        #expect(!h.model.canSuggestStops)
        h.wait(1)
        h.emit(.rerouting)
        #expect(h.model.spokenRideStatus() == "Your route is 3 kilometres to the north-east.")
        h.wait(20)
        #expect(h.model.spokenRideStatus().hasPrefix("Guidance paused"), "the rider has moved on since")
        h.emit(.rerouting)
        #expect(h.speech.texts.count == 1)
        h.spy.approach = nil
        h.emit()
        #expect(h.model.routeApproach == nil && h.model.health.directionEligible)
    }
}
