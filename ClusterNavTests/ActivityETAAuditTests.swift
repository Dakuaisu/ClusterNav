import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct ActivityETAAuditTests {
    @Test func destinationETATakesPrecedenceOverRemainingSeconds() async throws {
        let state = try await updatedState(
            destinationETA: Date(timeIntervalSinceReferenceDate: 60_307), remainingSeconds: 90)

        #expect(state.arrival == Date(timeIntervalSinceReferenceDate: 60_300))
    }

    @Test func destinationETAIsUsedWithoutRemainingSeconds() async throws {
        let state = try await updatedState(
            destinationETA: Date(timeIntervalSinceReferenceDate: 60_307), remainingSeconds: nil)

        #expect(state.arrival == Date(timeIntervalSinceReferenceDate: 60_300))
    }

    @Test func remainingSecondsAreAddedToInjectedTimeAtUpdate() async throws {
        let state = try await updatedState(destinationETA: nil, remainingSeconds: 76)

        #expect(state.arrival == Date(timeIntervalSinceReferenceDate: 60_120))
    }

    @Test func arrivalStaysUnsetWithoutETAOrRemainingSeconds() async throws {
        let state = try await updatedState(destinationETA: nil, remainingSeconds: nil)

        #expect(state.arrival == nil)
    }

    private func updatedState(destinationETA: Date?, remainingSeconds: Int?) async throws
        -> RideActivityAttributes.ContentState {
        let clock = ManualClock(wallNow: Date(timeIntervalSinceReferenceDate: 60_000))
        let timers = ManualRideTimers(clock: clock)
        let sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { clock.wallNow })
        activity.start(destination: "Office")
        timers.advance(by: .seconds(23))
        let snapshot = NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0),
                                          observedAt: clock.now, state: .active,
                                          step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300),
                                          remainingMetres: 900, remainingSeconds: remainingSeconds,
                                          destinationETA: destinationETA)
        let health = RideHealthEvaluator.evaluate(RideHealthInput(
            phase: .navigating, position: .measured(age: .zero, accuracy: 5), navigationState: .active,
            intent: .clear(.noSession), route: .ok, link: .ready, delivery: .guidanceSubmitted, voice: .ok))

        activity.update(snapshot, health: health, linkReady: true, staleDate: nil)
        await activity.settle()
        return try #require(sink.updatedStates.first)
    }
}
