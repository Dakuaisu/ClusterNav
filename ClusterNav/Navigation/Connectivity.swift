import Foundation
import Network

/// Whether the phone has a data connection, and when that changes.
@MainActor
protocol Connectivity: AnyObject {
    var isOnline: Bool { get }
    /// A mobile network, or a hotspot that uses one.
    var isExpensive: Bool { get }
    /// Low Data Mode is on.
    var isConstrained: Bool { get }
    /// The connection came, went, or moved to another network.
    var onChange: ((Bool) -> Void)? { get set }
}

extension Connectivity {
    var isExpensive: Bool { false }
    var isConstrained: Bool { false }
}

@MainActor
final class PathConnectivity: Connectivity {
    private(set) var isOnline = true
    private(set) var isExpensive = false
    private(set) var isConstrained = false
    var onChange: ((Bool) -> Void)?
    private let monitor = NWPathMonitor()
    private var network: String?
    private var isFirst = true

    /// Tests report the paths themselves.
    init(watching: Bool = true) {
        guard watching else { return }
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            let network = path.availableInterfaces.first?.name
            let (expensive, constrained) = (path.isExpensive, path.isConstrained)
            MainActor.assumeIsolated {
                guard let self else { return }
                (self.isExpensive, self.isConstrained) = (expensive, constrained)
                self.update(online, network)
            }
        }
        monitor.start(queue: .main)
    }

    deinit { monitor.cancel() }

    func update(_ online: Bool, _ network: String?) {
        // The first answer only names the connection that was assumed anyway.
        let isNews = online != isOnline || network != self.network && !isFirst
        (isOnline, self.network, isFirst) = (online, network, false)
        if isNews { onChange?(online) }
    }
}
