import Foundation
import Network

/// Whether the phone has a data connection, and when that changes.
@MainActor
protocol Connectivity: AnyObject {
    var isOnline: Bool { get }
    /// The connection came, went, or moved to another network.
    var onChange: ((Bool) -> Void)? { get set }
}

@MainActor
final class PathConnectivity: Connectivity {
    private(set) var isOnline = true
    var onChange: ((Bool) -> Void)?
    private let monitor = NWPathMonitor()
    private var network: String?

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            let network = path.availableInterfaces.first?.name
            MainActor.assumeIsolated { self?.update(online, network) }
        }
        monitor.start(queue: .main)
    }

    deinit { monitor.cancel() }

    private func update(_ online: Bool, _ network: String?) {
        guard online != isOnline || network != self.network else { return }
        isOnline = online
        self.network = network
        onChange?(online)
    }
}
