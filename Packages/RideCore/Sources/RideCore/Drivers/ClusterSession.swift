/// One thing to do while a dashboard is being set up, in order.
public enum ClusterStep: Sendable, Equatable {
    /// Subscribe, and go on once the bike has agreed.
    case listen(String)
    case read(String)
    case write([UInt8], to: String, response: Bool)
    case wait(milliseconds: Int)
    /// Ask again with `timedOut()` after this long, unless a newer timer or `ready` comes first.
    case timer(milliseconds: Int)
    /// Remember this bike's key for next time.
    case remember([UInt8])
    case ready
    /// A button on the bike or its display. Sessions report these only once ready.
    case button(HandlebarEvent)
    /// Won't work, in words for the rider.
    case refuse(String)
}

/// The exchange some dashboards need before they show anything. It keeps running afterwards for
/// those that want an answer now and then.
public protocol ClusterSession: Sendable {
    mutating func start() -> [ClusterStep]
    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep]
    mutating func timedOut() -> [ClusterStep]
}

extension ClusterSession {
    public mutating func timedOut() -> [ClusterStep] { [] }
}
