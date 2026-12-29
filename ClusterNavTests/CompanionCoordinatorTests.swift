import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CompanionCoordinatorTests {
    @Test func forwardsTransitionsAndClearsItsStateOnEnd() {
        let coordinator = CompanionCoordinator()
        let session = SessionID()
        let generation = RouteGeneration(0)
        let now = MonotonicInstant(offset: .zero)
        let step = GuidanceStep(maneuver: .turnLeft, distanceMetres: 800, sequence: 1)
        let snapshot = NavigationSnapshot(session: session, generation: generation, observedAt: now, state: .active,
                                          step: step, remainingMetres: 4_000, measurementAt: now)
        var batches: [[CompanionFeed.Event]] = []
        coordinator.onEvents = { batches.append($0) }

        coordinator.update(session: session, generation: generation, snapshot: snapshot, at: now,
                           eligible: true, bend: nil, calls: [], weather: [])
        #expect(coordinator.state.navigation == snapshot && coordinator.symbolName == TurnCard.symbol(for: .turnLeft))
        #expect(batches == [[.newStep(step)]])
        coordinator.update(session: session, generation: generation, snapshot: snapshot, at: now,
                           eligible: true, bend: nil, calls: [], weather: [])
        #expect(batches.count == 1)
        coordinator.end()
        coordinator.end()
        #expect(coordinator.state.session == nil && coordinator.symbolName == nil)
        #expect(batches == [[.newStep(step)], [.stopped]])
    }
}
