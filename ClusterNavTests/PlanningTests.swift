import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct PlanningTests {
    let h = RideHarness()

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(h.office, x: x, y: y) }

    // MARK: Stop order

    private func stop(_ name: String, _ y: Double) -> RideDestination { RideDestination(coordinate: at(0, y), label: name, provenance: .saved) }

    private func locate() {
        h.spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: at(0, 0), horizontalAccuracy: 5, timestamp: h.clock.wallNow),
                                    measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
    }

    @Test func liveRehearsalRequiresAnAccurateCurrentPosition() {
        preview([option(0, 600, 20)])
        let step = GuidanceStep(maneuver: .turnLeft, distanceMetres: 200, sequence: 1)
        func fix(_ milliseconds: Int64, accuracy: Double) {
            let measured = h.clock.now + .milliseconds(milliseconds)
            let sample = LocationSample(coordinate: h.office, horizontalAccuracy: accuracy, timestamp: h.clock.wallNow)
            h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: measured, expiresAt: measured + .seconds(5))
        }

        #expect(!h.model.rehearsalCanShowTurns)
        h.model.hearRehearsalCue(step)
        #expect(h.speech.texts.isEmpty)
        fix(-4_999, accuracy: 50)
        #expect(h.model.rehearsalCanShowTurns)
        h.model.hearRehearsalCue(step)
        #expect(h.speech.texts.count == 1)
        fix(-5_000, accuracy: 50)
        #expect(!h.model.rehearsalCanShowTurns)
        h.model.hearRehearsalCue(step)
        #expect(h.speech.texts.count == 1)
        fix(0, accuracy: 50.1)
        #expect(!h.model.rehearsalCanShowTurns)
        fix(1, accuracy: 10)
        #expect(!h.model.rehearsalCanShowTurns)
        fix(0, accuracy: 10)
        h.model.locationAccuracyAuthorization = { .reducedAccuracy }
        #expect(!h.model.rehearsalCanShowTurns)
    }

    @Test func simulatedRehearsalDoesNotNeedARealPosition() {
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        #expect(h.spy.lastFix == nil && h.model.rehearsalCanShowTurns)
        let step = GuidanceStep(maneuver: .turnLeft, distanceMetres: 200, sequence: 1)
        h.model.hearRehearsalCue(step)
        #expect(h.speech.texts.count == 1)
    }

    @Test func aShorterOrderShowsWhatItSavesByRoad() async {
        var asked = 0
        h.model.stopSearcher.legTravel = { from, to, _ in
            asked += 1
            return LegTravel(seconds: from.distance(to: to) / 10, metres: from.distance(to: to))
        }
        let stops = [stop("C", 6_000), stop("A", 2_000), stop("B", 4_000)]
        guard case .unknown = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("no position yet"); return }
        locate()
        guard case .better(let best, let saved) = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("expected a better order"); return }
        #expect(best.map(\.label) == ["A", "B", "C"] && abs(saved.metres - 8_000) < 100 && abs(saved.seconds - 800) < 10)
        #expect(asked <= 8)
        #expect(await h.model.shorterOrder(of: best, to: at(0, 9_000)) == .alreadyBest)
    }

    @Test func anOrderThatIsOnlyShorterOnTheMapIsNotSuggested() async {
        locate()
        h.model.stopSearcher.legTravel = { _, _, _ in LegTravel(seconds: 600, metres: 5_000) }
        let stops = [stop("B", 4_000), stop("A", 2_000)]
        #expect(await h.model.shorterOrder(of: stops, to: at(0, 9_000)) == .alreadyBest)
        h.model.stopSearcher.legTravel = { _, _, _ in nil }
        guard case .unknown = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("offline"); return }
    }

    // MARK: Twisty routes

    private func option(_ id: Int, _ seconds: Double, _ twistiness: Double) -> RouteOption {
        RouteOption(id: id, name: "", distanceMetres: 9_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false, twistiness: twistiness)
    }

    private func preview(_ options: [RouteOption]) {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(options))
    }

    @Test func aTwistierRouteIsLookedForOnlyOnRequest() {
        preview([option(0, 1_000, 20), option(1, 1_100, 30)])
        #expect(h.model.twistiestRouteID == nil && h.spy.twistySearches.isEmpty)
        h.model.lookForTwistierRoute()
        #expect(h.model.twistySearch == .searching)
        h.spy.twistySearches[0](option(2, 1_500, 300))
        #expect(h.model.twistiestRouteID == 2 && h.model.selectedRouteID == 2 && h.model.routeOptions.count == 3)
        #expect(!h.model.canLookForTwistierRoute && h.spy.routeRequests == 1)
    }

    @Test func aBadgeNeedsNoSearchAndAnEmptySearchSaysSo() {
        preview([option(0, 1_000, 20), option(1, 1_100, 300)])
        #expect(h.model.twistiestRouteID == 1 && !h.model.canLookForTwistierRoute)
        h.model.cancelPreview()
        h.wait()
        preview([option(0, 1_000, 20)])
        h.model.lookForTwistierRoute()
        h.spy.twistySearches[0](nil)
        #expect(h.model.twistySearch == .nothing)
    }

    @Test func flowingSelectsTheTwistiestAlternativeWithinTheTimeLimit() {
        h.model.routePreferences.curviness = .flowing
        preview([option(0, 1_000, 20), option(1, 1_500, 80), option(2, 1_700, 400)])
        #expect(h.model.selectedRouteID == 1 && h.spy.selected == [1])
        #expect(h.spy.twistySearches.isEmpty)
    }

    @Test func pavedPreferenceIsOfferedOnlyForACapableProvider() {
        #expect(!h.model.canPreferPaved)
        h.spy.capabilities = NavigationCapabilities(prefersPaved: true)
        #expect(h.model.canPreferPaved)
    }

    @Test func twistySearchesAutomaticallyAndKeepsAnExplicitRiderChoice() {
        h.model.routePreferences.curviness = .twisty
        preview([option(0, 1_000, 20), option(1, 1_100, 300)])
        #expect(h.model.selectedRouteID == 1 && h.spy.twistySearches.count == 1 && h.model.twistySearch == .searching)
        h.model.selectRoute(0)
        h.spy.twistySearches[0](option(2, 1_400, 500))
        #expect(h.model.routeOptions.count == 3 && h.model.selectedRouteID == 0 && h.model.twistySearch == .idle)
    }

    @Test func anAutomaticSearchTimesOutAndIgnoresItsLateAnswer() {
        h.model.routePreferences.curviness = .twisty
        preview([option(0, 1_000, 20)])
        let late = h.spy.twistySearches[0]
        h.timers.advance(by: RouteStyleCoordinator.searchTimeout)
        #expect(h.model.twistySearch == .nothing && h.spy.cancelledTwistySearches == 1)
        late(option(1, 1_200, 300))
        #expect(h.model.routeOptions.count == 1 && h.model.selectedRouteID == 0)
    }

    @Test func changingPreferencesCancelsTheOldAutomaticSearch() {
        h.model.routePreferences.curviness = .twisty
        preview([option(0, 1_000, 20)])
        let late = h.spy.twistySearches[0]
        h.model.routePreferences.curviness = .fast
        #expect(h.model.twistySearch == .idle && h.spy.cancelledTwistySearches == 1)
        late(option(1, 1_200, 300))
        #expect(h.model.routeOptions.count == 1 && h.model.selectedRouteID == 0)
    }

    /// Someone who chose the slow road on purpose isn't sent back to the main road.
    @Test(arguments: [(500.0, false), (700, true)]) func aSlowerRouteChosenOnPurposeIsKept(_ saves: Double, _ offered: Bool) {
        preview([option(0, 1_000, 20), option(1, 1_500, 300)])
        h.model.selectRoute(1)
        h.model.startNavigation()
        h.wait(299)
        h.emit()
        h.wait(1)
        h.spy.checks.last?.answer(RouteCheck(offer: FasterRouteOffer(handle: PreparedRouteHandle(id: UUID()), option: option(0, 900, 20),
                                                                     savedSeconds: saves, forkAlong: 5_000)))
        #expect((h.model.fasterRoute != nil) == offered)
    }

    /// A new route is the quickest from there; the slow road was left behind.
    @Test func afterAnotherRouteFasterOnesAreOfferedAsUsual() {
        preview([option(0, 1_000, 20), option(1, 1_500, 300)])
        h.model.selectRoute(1)
        h.model.startNavigation()
        h.emit()
        h.wait()
        h.model.requestReroute(.offRoute)
        h.spy.pendingReroute?(.success(()))
        h.wait(299)
        h.emit(generation: 1)
        h.wait(1)
        h.spy.checks.last?.answer(RouteCheck(offer: FasterRouteOffer(handle: PreparedRouteHandle(id: UUID()), option: option(0, 900, 20),
                                                                     savedSeconds: 200, forkAlong: 5_000)))
        #expect(h.model.fasterRoute != nil)
    }

    @Test func theProviderAddsItToThePreview() throws {
        let timers = ManualRideTimers(clock: ManualClock()), location = FakeLocation(), directions = FakeDirections(), more = FakeDirections()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: directions, legDirections: FakeDirections(), checkDirections: more)
        location.deliver(h.office, clock: timers.clock)
        var handle: PreparedRouteHandle?
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0), target: at(-400, 500),
                                                     title: "", preferences: RoutePreferences(curviness: .twisty, prefersPaved: true), reason: .initial, alternatives: true, fix: .initial)) {
            handle = try? $0.get().handle
        }
        #expect(directions.queries.last?.curviness == .twisty && directions.queries.last?.prefersPaved == true)
        func route(_ twistiness: Double, _ seconds: Double) -> PlannedCandidate {
            var route = FakeDirections.route(from: h.office)
            route.option = option(0, seconds, twistiness)
            return route
        }
        directions.answer(.success([route(20, 100)]))
        var added: RouteOption?
        provider.findTwistierRoute(try #require(handle)) { added = $0 }
        #expect(more.queries.last?.avoidHighways == true)
        #expect(more.queries.last?.curviness == .twisty && more.queries.last?.prefersPaved == true)
        more.answer(.success([route(25, 110), route(250, 140)]))
        #expect(added?.id == 1 && added?.twistiness == 250)
        #expect(provider.commitPreparedRoute(try #require(handle), option: 1))
    }

    // MARK: Joining a GPX route

    @Test func aSavedRouteCanBeJoinedAtItsNearestPoint() throws {
        let r = AppReplayRunner()
        func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(r.origin, x: x, y: y) }
        let points = stride(from: -4_000.0, through: 6_000, by: 50).map { at(1_000, $0) }
        let gpx = "<gpx><trk><trkseg>" + points.map { "<trkpt lat=\"\($0.latitude)\" lon=\"\($0.longitude)\"/>" }.joined() + "</trkseg></trk></gpx>"
        #expect(r.model.routes.add(try GPXFile.parse(Data(gpx.utf8)), fallbackName: "Loop", now: r.timers.clock.wallNow) == nil)
        _ = r.run([.fix(x: 0, y: 0, speed: 5)])
        r.model.rideRoute(SavedRouteRef(id: try #require(r.model.routes.routes.first?.id)))
        #expect(r.directions.queries.last!.destination.distance(to: at(1_000, -4_000)) < 5)
        func leadIn(_ to: Coordinate) -> PlannedCandidate {
            PlannedCandidate(route: PlannedRoute(steps: [PlannedStep(points: [at(0, 0), to], instructions: "Arrive")], expectedTravelSeconds: 100), line: [at(0, 0), to],
                             option: RouteOption(id: 0, name: "", distanceMetres: 1_000, expectedSeconds: 100, hasTolls: false, hasHighways: false))
        }
        r.directions.answer(.success([leadIn(at(1_000, -4_000))]))
        #expect(abs((r.model.nearestSkips ?? 0) - 4_150) < 60, "\(String(describing: r.model.nearestSkips))")
        r.model.joinRoute(atNearest: true)
        r.timers.advance(by: .seconds(3))
        let join = r.directions.queries.last!.destination
        #expect(join.distance(to: at(1_000, 150)) < 60)
        r.directions.answer(.success([leadIn(join)]))
        #expect(r.model.joinsNearest && r.model.nearestSkips != nil)
        _ = r.run([.start, .advance(milliseconds: 3_000), .fix(x: 100, y: 0, speed: 5)])
        // A wrong turn on the way there doesn't send the rider back to the beginning.
        r.model.requestReroute(.manual)
        #expect(r.directions.queries.last!.destination.distance(to: at(1_000, 150)) < 400)
    }
}
