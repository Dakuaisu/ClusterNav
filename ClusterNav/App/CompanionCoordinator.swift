import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class CompanionCoordinator {
    private(set) var state = CompanionFeed.State()
    @ObservationIgnored var onEvents: (([CompanionFeed.Event]) -> Void)?
    @ObservationIgnored private var feed = CompanionFeed()
    @ObservationIgnored private var eventObservers: [UUID: ([CompanionFeed.Event]) -> Void] = [:]
    @ObservationIgnored private var stateObservers: [UUID: (CompanionFeed.State) -> Void] = [:]

    var symbolName: String? { state.navigation?.step.map { TurnCard.symbol(for: $0.maneuver) } }

    func update(session: SessionID?, generation: RouteGeneration, snapshot: NavigationSnapshot?, at now: MonotonicInstant,
                eligible: Bool, bend: SharpBend?, calls: [CompanionCall], weather: [WeatherHazard],
                crash: CompanionCrashAlert? = nil) {
        let events = feed.update(session: session, generation: generation, snapshot: snapshot, at: now,
                                 eligible: eligible, bend: bend, calls: calls, weather: weather, crash: crash)
        state = feed.state
        publishState()
        publish(events)
    }

    func end() {
        let crash = state.crash
        let events = feed.end()
        state = feed.state
        state.crash = crash
        publishState()
        publish(events)
    }

    func observeState(_ observer: @escaping (CompanionFeed.State) -> Void) -> UUID {
        let id = UUID()
        stateObservers[id] = observer
        return id
    }

    func removeStateObserver(_ id: UUID) { stateObservers[id] = nil }

    func observeEvents(_ observer: @escaping ([CompanionFeed.Event]) -> Void) -> UUID {
        let id = UUID()
        eventObservers[id] = observer
        return id
    }

    func removeEventObserver(_ id: UUID) { eventObservers[id] = nil }

    private func publishState() {
        for observer in Array(stateObservers.values) { observer(state) }
    }

    private func publish(_ events: [CompanionFeed.Event]) {
        guard !events.isEmpty else { return }
        onEvents?(events)
        for observer in Array(eventObservers.values) { observer(events) }
    }
}
