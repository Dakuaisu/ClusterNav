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

    @Test func aRideStartedRightAfterTheAppKeepsItsCard() async {
        let timers = ManualRideTimers(clock: ManualClock()), sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.endOrphans()
        activity.startFree(since: timers.clock.wallNow, recording: false)
        await activity.settle()
        #expect(sink.calls.contains(.endAll(except: "activity")))
    }

    @Test func buttonsGoAwayWhenTheRideIsOutOfDate() {
        var state = RideActivityAttributes.ContentState(symbol: "arrow.up", headline: "300 m", detail: "", arrival: nil, remaining: "", warning: false)
        state.actions = .init(blocksRoad: true, skipsStop: nil)
        #expect(state.expired.actions == nil)
    }
}
