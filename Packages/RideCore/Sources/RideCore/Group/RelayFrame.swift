import Foundation

/// What the relay says itself, between the messages it passes on. See docs/protocol/group-ride.md.
public enum RelayFrame: Sendable, Equatable {
    /// The first frame of a relay that confirms messages and can keep one. An older relay says nothing.
    case version(Int)
    /// It has passed on the message with this `id(of:)`.
    case got(String)

    public init?(_ frame: String) {
        let parts = frame.split(separator: " ", maxSplits: 1).map(String.init)
        guard parts.count == 2 else { return nil }
        switch parts[0] {
        case "relay":
            guard let version = Int(parts[1]) else { return nil }
            self = .version(version)
        case "got": self = .got(parts[1])
        default: return nil
        }
    }

    /// A sealed message begins with its random nonce, which tells it apart.
    public static func id(of sealed: String) -> String { String(sealed.prefix(16)) }

    /// Asks the relay to keep the message for whoever joins later. An older one ends the connection over this.
    public static func keep(_ sealed: String) -> String { "keep " + sealed }
}
