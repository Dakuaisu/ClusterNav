import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct LockScreenActionTests {
    @Test func aLockScreenTapSkipsOnlyTheStopItShowed() async throws {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink)
        h.model.propose(h.office, label: "Office")
        let stops = [RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .saved),
                     RideDestination(coordinate: Coordinate(latitude: 12.99, longitude: 77.61)!, label: "Tea", provenance: .saved)]
        h.model.confirmDestination(label: "Office", saveAsFavourite: false, stops: stops)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        h.emit(metres: 300)
        await h.model.liveActivity.settle()
        let shown = try #require(sink.updatedStates.last?.actions?.skipsStop)
        #expect(shown == h.model.ride?.itinerary.stop?.id && sink.updatedStates.last?.actions?.blocksRoad == true)
        h.wait()
        let before = h.spy.routeRequests
        h.model.skipFromLockScreen(stop: UUID().uuidString)
        #expect(h.spy.routeRequests == before, "another stop's button does nothing")
        h.model.skipFromLockScreen(stop: shown.uuidString)
        h.model.skipFromLockScreen(stop: shown.uuidString)
        #expect(h.spy.routeRequests == before + 1, "the second tap is ignored while the route is being found")
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        h.model.skipFromLockScreen(stop: shown.uuidString)
        #expect(h.spy.routeRequests == before + 1 && h.model.ride?.itinerary.stop?.label == "Tea", "a late tap leaves the next stop alone")
    }

    @Test func theBikeConnectingIsShownWithoutWaitingForThePosition() async {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink)
        h.startRide()
        h.emit(metres: 300)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.bikeConnected == false)
        _ = h.attachBike(RecordingTransport())
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.bikeConnected == true)
    }

    /// Out of date, the card says "Guidance paused. Open ClusterNav".
    @Test func onlyADirectionGoesOutOfDate() async throws {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink)
        h.startRide()
        h.emit(metres: 300)
        await h.model.liveActivity.settle()
        #expect(try #require(sink.staleDates.last) == h.clock.wallNow + 5)
        h.wait(6)
        await h.model.liveActivity.settle()
        let paused = try #require(sink.staleDates.last)
        #expect(sink.updatedStates.last?.headline == "Guidance unavailable" && paused == nil)
        for _ in 0..<10 {
            h.wait(5)
            h.model.foregroundSafetyCheck()
        }
        await h.model.liveActivity.settle()
        #expect(zip(sink.updatedStates, sink.updatedStates.dropFirst()).allSatisfy { $0 != $1 }, "the same thing isn't sent twice")
        h.emit(.arrived)
        h.wait(10)
        h.model.foregroundSafetyCheck()
        await h.model.liveActivity.settle()
        let arrived = try #require(sink.staleDates.last)
        #expect(sink.updatedStates.last?.headline == "Arrived" && arrived == nil)
    }

    @Test func openingDuringJustRideShowsDistanceImmediately() {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.startFreeIfMissing(since: timers.clock.wallNow, metres: 12_000, recording: true)
        #expect(sink.initialHeadline == Format.distance(12_000))
    }

    @Test func aWidgetSaveIsRetriedUntilItSucceeds() {
        let h = RideHarness()
        h.widgets.succeeds = false
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        let attempts = h.widgets.published.count
        h.widgets.succeeds = true
        h.model.storageBecameAvailable()
        h.model.storageBecameAvailable()
        #expect(h.widgets.published.count == attempts + 1 && h.widgets.published.last?.hasHome == true)
    }

    @Test func aRideStartedRightAfterTheAppKeepsItsCard() async {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.endOrphans()
        activity.startFree(since: timers.clock.wallNow, recording: false)
        await activity.settle()
        #expect(sink.calls.contains(.endAll(except: "activity")))
    }

    @Test func aClockSetBackHoldsNothingBack() async {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        var correction = 0.0
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow + correction })
        let health = RideHealthEvaluator.evaluate(RideHealthInput(
            phase: .navigating, position: .measured(age: .seconds(1), accuracy: 5), navigationState: .active,
            intent: .clear(.noSession), route: .ok, link: .ready, delivery: .guidanceSubmitted, voice: .ok))
        let session = SessionID()
        func show(_ metres: Int) {
            activity.update(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: timers.clock.now, state: .active,
                                               step: GuidanceStep(maneuver: .turnLeft, distanceMetres: metres), remainingMetres: 900, remainingSeconds: 90),
                            health: health, linkReady: true, staleDate: nil)
        }
        activity.start(destination: "Office")
        show(300)
        correction = -3_600
        show(200)
        timers.advance(by: .seconds(3))
        await activity.settle()
        #expect(sink.updatedStates.last?.headline == "200 m")
        activity.startFree(since: timers.clock.wallNow + correction, recording: false)
        correction = -7_200
        timers.advance(by: .seconds(3))
        activity.updateFree(metres: 40, recording: false)
        await activity.settle()
        #expect(sink.updatedStates.last?.headline == Format.distance(40))
    }

    private func eligible(_ link: RideHealthInput.Link = .ready) -> RideHealth {
        RideHealthEvaluator.evaluate(RideHealthInput(
            phase: .navigating, position: .measured(age: .seconds(1), accuracy: 5), navigationState: .active,
            intent: .clear(.noSession), route: .ok, link: link, delivery: .guidanceSubmitted, voice: .ok))
    }

    /// The date it goes out of date by is on the wall clock too.
    @Test func aClockSetBackDoesNotKeepAnOldTurnCurrent() async throws {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        var correction = 0.0
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow + correction })
        let snapshot = NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0), observedAt: timers.clock.now, state: .active,
                                          step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300), remainingMetres: 900)
        func show(until date: Date) {
            activity.update(snapshot, health: eligible(), linkReady: true, staleDate: date)
            timers.advance(by: .seconds(3))
        }
        activity.start(destination: "Office")
        show(until: timers.clock.wallNow + 5)
        correction = -3_600
        let corrected = timers.clock.wallNow - 3_600 + 5
        show(until: corrected)
        await activity.settle()
        #expect(try #require(sink.staleDates.last) == corrected)
        let sent = sink.staleDates.count
        for _ in 0..<5 { show(until: corrected + 0.001) }
        await activity.settle()
        #expect(sink.staleDates.count == sent, "the same position isn't sent again and again")
    }

    @Test func theRoadIsNamedWithoutABikeToo() async throws {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.minimumInterval = 10
        activity.start(destination: "Office")
        let session = SessionID()
        for connected in [false, true, false] {
            timers.advance(by: .seconds(1))
            activity.update(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: timers.clock.now, state: .active,
                                               step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300, roadText: "MG Road")),
                            health: eligible(connected ? .ready : .down), linkReady: connected, staleDate: nil)
            await activity.settle()
            let shown = try #require(sink.updatedStates.last)
            #expect(shown.detail == "MG Road" && !shown.warning && shown.bikeConnected == connected, "at once, also when saving energy")
        }
        let old = Data(#"{"symbol":"arrow.up","headline":"300 m","detail":"","remaining":"","warning":false}"#.utf8)
        #expect(try JSONDecoder().decode(RideActivityAttributes.ContentState.self, from: old).bikeConnected == nil, "left by an older version")
    }

    /// One line has no room for the whole explanation.
    @Test func theWayToTheRouteFitsOnTheLockScreen() async throws {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink)
        h.startRide()
        h.spy.approach = RouteApproach(metres: 3_000, bearing: 44)
        h.emit(.rerouting)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.headline == "Ride to route" && sink.updatedStates.last?.detail == "3.0 km to the north-east")
        #expect(try #require(sink.staleDates.last) == h.clock.wallNow + 5, "a direction like any other")
        h.wait(6)
        await h.model.liveActivity.settle()
        let expired = try #require(sink.staleDates.last)
        #expect(sink.updatedStates.last?.detail.hasPrefix("Guidance paused") == true && expired == nil)
    }

    @Test func aRideWithoutADestinationIsShownInOneGo() async {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.startFree(since: timers.clock.wallNow, recording: false)
        await activity.settle()
        #expect(sink.calls == [.start("Just ride")] && sink.startedUntil == timers.clock.wallNow + RideLiveActivity.freeLifetime)
    }

    /// Swiped away, or ended by iOS after eight hours.
    @Test func aCardThatIsGoneIsReplacedWithTheNextDestination() async {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.start(destination: "Office")
        activity.start(destination: "Fuel")
        await activity.settle()
        #expect(!sink.calls.contains(.start("Fuel")) && sink.updatedStates.last?.destination == "Fuel")
        sink.isGone = true
        activity.start(destination: "Tea")
        await activity.settle()
        #expect(sink.calls.last == .start("Tea"))
    }

    @Test func aButtonThatWasUsedGoesAwayAtOnce() async throws {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink)
        h.model.energySaving = true
        h.startRide(stop: h.fuel)
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit(metres: 300)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.actions != nil)
        h.wait(2)
        h.model.blockRoadFromLockScreen()
        h.emit(metres: 300)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.actions == nil)
    }

    @Test func buttonsGoAwayWhenTheRideIsOutOfDate() {
        var state = RideActivityAttributes.ContentState(symbol: "arrow.up", headline: "300 m", detail: "", arrival: nil, remaining: "", warning: false)
        state.actions = .init(blocksRoad: true, skipsStop: nil)
        #expect(state.expired.actions == nil)
    }

    @Test func ineligibleActivityCannotPublishTurnActions() async throws {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.start(destination: "Office")
        let snapshot = NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0), observedAt: timers.clock.now,
                                          state: .active, step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300))
        let health = RideHealthEvaluator.evaluate(RideHealthInput(
            phase: .navigating, position: .measured(age: .seconds(5), accuracy: 5), navigationState: .active,
            intent: .clear(.noSession), route: .ok, link: .ready, delivery: .guidanceSubmitted, voice: .ok))
        activity.update(snapshot, health: health, linkReady: true, staleDate: nil,
                        actions: .init(blocksRoad: true, skipsStop: UUID()))
        await activity.settle()
        let shown = try #require(sink.updatedStates.last)
        #expect(shown.headline == "Guidance unavailable")
        #expect(shown.actions == nil && shown.arrival == nil && shown.remaining.isEmpty)
        #expect(shown.symbol == "exclamationmark.triangle")
    }
}
