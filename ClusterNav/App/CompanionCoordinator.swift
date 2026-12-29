import Observation
import RideCore

@MainActor
@Observable
final class CompanionCoordinator {
    private(set) var state = CompanionFeed.State()
    @ObservationIgnored var onEvents: (([CompanionFeed.Event]) -> Void)?
    @ObservationIgnored private var feed = CompanionFeed()

    var symbolName: String? { state.navigation?.step.map { TurnCard.symbol(for: $0.maneuver) } }

    func update(session: SessionID?, generation: RouteGeneration, snapshot: NavigationSnapshot?, at now: MonotonicInstant,
                eligible: Bool, bend: SharpBend?, calls: [CompanionCall], weather: [WeatherHazard],
                crash: CompanionCrashAlert? = nil) {
        let events = feed.update(session: session, generation: generation, snapshot: snapshot, at: now,
                                 eligible: eligible, bend: bend, calls: calls, weather: weather, crash: crash)
        state = feed.state
        if !events.isEmpty { onEvents?(events) }
    }

    func end() {
        let events = feed.end()
        state = feed.state
        if !events.isEmpty { onEvents?(events) }
    }
}
