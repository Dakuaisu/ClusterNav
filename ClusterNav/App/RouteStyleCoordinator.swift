import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class RouteStyleCoordinator {
    private(set) var state = AppModel.TwistySearch.idle
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private weak var provider: (any LiveNavigationProvider)?
    @ObservationIgnored private var timeout: TimerToken?
    @ObservationIgnored private var searchID = UUID()
    @ObservationIgnored private var isActive = false

    static let searchTimeout: Duration = .seconds(15)

    init(timers: RideTimers) { self.timers = timers }

    func search(_ handle: PreparedRouteHandle, provider: any LiveNavigationProvider,
                completion: @escaping @MainActor (RouteOption?) -> Void) {
        cancel()
        self.provider = provider
        isActive = true
        state = .searching
        let id = searchID
        timeout = timers.schedule(after: Self.searchTimeout) { [weak self] in
            guard let self, isActive, searchID == id else { return }
            provider.cancelTwistierSearch()
            finish(nil, id: id, completion: completion)
        }
        provider.findTwistierRoute(handle) { [weak self] option in
            self?.finish(option, id: id, completion: completion)
        }
    }

    func cancel() {
        searchID = UUID()
        timeout?.cancel()
        timeout = nil
        if isActive { provider?.cancelTwistierSearch() }
        isActive = false
        provider = nil
        state = .idle
    }

    private func finish(_ option: RouteOption?, id: UUID, completion: @MainActor (RouteOption?) -> Void) {
        guard isActive, searchID == id else { return }
        timeout?.cancel()
        timeout = nil
        isActive = false
        provider = nil
        state = option == nil ? .nothing : .idle
        completion(option)
    }
}
