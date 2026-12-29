import Foundation

/// Routes found on the phone, asked for in the same way as Apple's.
@MainActor
final class OnDeviceDirectionsClient: DirectionsClient {
    private let router: OnDeviceRouter
    private var generation = 0

    init(router: OnDeviceRouter) { self.router = router }

    func calculate(_ query: DirectionsQuery, completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        generation += 1
        let mine = generation
        router.route(OnDeviceRouteRequest.json(for: query), transform: OnDeviceRouteMapper.result) { [weak self] result in
            guard let self, mine == generation else { return }
            completion(result)
        }
    }

    /// The engine can't be interrupted. Its late answer is dropped.
    func cancel() { generation += 1 }
}
