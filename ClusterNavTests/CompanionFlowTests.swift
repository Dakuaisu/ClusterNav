import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CompanionFlowTests {
    @Test func repeatedAndStaleFixesNeverResurrectDirectionsAfterStop() throws {
        let h = RideHarness()
        var events: [CompanionFeed.Event] = []
        h.model.companion.onEvents = { events += $0 }
        h.startRide()
        h.emit(metres: 800)
        #expect(h.model.companion.state.navigation?.step?.distanceMetres == 800)
        #expect(h.model.companion.symbolName == TurnCard.symbol(for: .turnLeft))
        let initialCount = events.count
        for _ in 0..<10 { h.emit(metres: 800) }
        #expect(events.count == initialCount)
        h.timers.advance(by: .seconds(5))
        #expect(h.model.companion.state.navigation == nil)
        let stale = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: h.clock.now,
                                       state: .active, step: GuidanceStep(maneuver: .turnRight, distanceMetres: 10, sequence: 2),
                                       remainingMetres: 100, measurementAt: MonotonicInstant(offset: .zero))
        h.spy.onSnapshot?(stale)
        #expect(h.model.companion.state.navigation == nil && events.count == initialCount)
        h.emit(metres: 700)
        #expect(h.model.companion.state.navigation?.step?.distanceMetres == 700)
        h.model.stopNavigation()
        #expect(h.model.companion.state.session == nil && h.model.companion.state.navigation == nil)
        #expect(events.last == .stopped)
        h.spy.onSnapshot?(stale)
        h.timers.advance(by: .seconds(10))
        #expect(h.model.companion.state.session == nil && events.last == .stopped)
    }

    @Test func aNewRouteClearsTheOldGenerationBeforeItsNextFix() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 500)
        h.wait()
        h.model.requestReroute(.manual)
        h.spy.pendingReroute?(.success(()))
        #expect(h.model.companion.state.generation == RouteGeneration(1) && h.model.companion.state.navigation == nil)
        h.emit(metres: 400, generation: 0)
        #expect(h.model.companion.state.navigation == nil)
        h.emit(metres: 350, generation: 1)
        #expect(h.model.companion.state.navigation?.generation == RouteGeneration(1))
    }

    @Test func anInaccurateFixClearsTheFeedBeforeAnotherSnapshot() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 500)
        #expect(h.model.companion.state.navigation != nil)
        let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 80, timestamp: h.clock.wallNow)
        let fix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.spy.lastFix = fix
        h.spy.onFix?(fix)
        #expect(h.model.companion.state.navigation == nil)
    }

    @Test func arrivalAtAStopIsEmittedBeforeTheFeedClears() {
        let h = RideHarness()
        var events: [CompanionFeed.Event] = []
        h.model.companion.onEvents = { events += $0 }
        h.startRide(stop: h.fuel)
        h.emit(metres: 100)
        h.timers.advance(by: .seconds(1))
        h.emit(.arrived)
        #expect(events.contains(.arrival) && events.last == .stopped)
        #expect(h.model.companion.state.session == nil)
    }

    @Test func justRideHasAStableCompanionScopeUntilItEnds() throws {
        let h = RideHarness()
        h.model.startFreeRide()
        let ride = try #require(h.model.freeRide)
        let session = try #require(h.model.companion.state.session)
        #expect(session == SessionID(ride.id.raw) && h.model.companion.state.generation == RouteGeneration(0))
        #expect(h.model.companion.state.navigation == nil)
        h.model.updateCompanion()
        #expect(h.model.companion.state.session == session)
        var events: [CompanionFeed.Event] = []
        h.model.companion.onEvents = { events += $0 }
        h.model.stopNavigation()
        #expect(h.model.companion.state.session == nil && events.last == .stopped)
    }

    @Test func justRideReceivesAndWithdrawsAGroupSOSWithoutDirections() throws {
        let relay = FakeRelay()
        let rider = RideHarness(relay: relay)
        let friend = RideHarness(relay: relay)
        rider.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        rider.model.startGroup()
        friend.model.joinGroup(try #require(rider.model.group.membership?.invite))
        rider.model.startFreeRide()
        let session = try #require(rider.model.companion.state.session)
        var events: [CompanionFeed.Event] = []
        rider.model.companion.onEvents = { events += $0 }
        friend.model.group.say(.help)
        let call = try #require(rider.model.companion.state.calls.first)
        #expect(call.text == "Ravi: needs help" && events.contains(.groupSOS(call)))
        #expect(rider.model.companion.state.session == session && rider.model.companion.state.navigation == nil)
        friend.model.group.say(.allGood)
        #expect(rider.model.companion.state.calls.isEmpty && rider.model.companion.state.session == session)
        rider.model.stopNavigation()
        #expect(rider.model.companion.state.session == nil && events.last == .stopped)
    }
}
