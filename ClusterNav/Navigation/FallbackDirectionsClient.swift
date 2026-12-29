import Foundation

/// Asks Apple while there is a connection, and the phone where Apple can't answer. Decided for each calculation by itself.
@MainActor
final class FallbackDirectionsClient: DirectionsClient {
    enum Mode {
        /// The phone also answers when Apple fails for want of a connection, or takes too long.
        case onFailure
        /// Only without any connection.
        case offlineOnly
    }

    /// With one bar of signal Apple may neither answer nor fail, and the rider is waiting.
    static let onlinePatience: Duration = .seconds(5)

    private let online: DirectionsClient
    private let onDevice: DirectionsClient
    private let mode: Mode
    private let timers: RideTimers
    private let isOnline: @MainActor () -> Bool
    private let canAnswer: @MainActor () -> Bool
    private let covers: @MainActor (DirectionsQuery) -> Bool
    private var generation = 0
    private var patience: TimerToken?

    init(online: DirectionsClient, onDevice: DirectionsClient, mode: Mode, timers: RideTimers, isOnline: @escaping @MainActor () -> Bool,
         canAnswer: @escaping @MainActor () -> Bool, covers: @escaping @MainActor (DirectionsQuery) -> Bool) {
        self.online = online
        self.onDevice = onDevice
        self.mode = mode
        self.timers = timers
        self.isOnline = isOnline
        self.canAnswer = canAnswer
        self.covers = covers
    }

    func calculate(_ query: DirectionsQuery, completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        cancel()
        let mine = generation
        let answer: @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void = { [weak self] result in
            guard let self, mine == generation else { return }
            // One answer for each question.
            cancel()
            completion(result)
        }
        guard isOnline() || !canAnswer() else {
            return covers(query) ? onDevice.calculate(query, completion: answer) : answer(.failure(.noOfflineMap))
        }
        guard mode == .onFailure, isOnline(), canAnswer(), covers(query) else { return online.calculate(query, completion: answer) }
        let askThePhone: @MainActor () -> Void = { [weak self] in
            guard let self, mine == generation else { return }
            patience?.cancel()
            online.cancel()
            onDevice.calculate(query) { result in
                // The phone's own reason would hide the real one: with a better signal Apple would have answered.
                answer(result.mapError { _ in .network })
            }
        }
        patience = timers.schedule(after: Self.onlinePatience, askThePhone)
        online.calculate(query) { result in
            if case .failure(.network) = result { askThePhone() } else { answer(result) }
        }
    }

    func cancel() {
        generation += 1
        patience?.cancel()
        patience = nil
        online.cancel()
        onDevice.cancel()
    }
}
