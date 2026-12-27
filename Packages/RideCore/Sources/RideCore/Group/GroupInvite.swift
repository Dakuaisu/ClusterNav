import CryptoKit
import Foundation

/// The secret one group of riders shares. Whoever has the link can join and see everyone,
/// so the relay only ever learns the room name derived from it, never the secret.
public struct GroupInvite: Sendable, Hashable, Codable {
    static let secretBytes = 16
    public let secret: Data

    public init() {
        secret = SymmetricKey(size: .bits128).withUnsafeBytes { Data($0) }
    }

    /// As it stands in a link: base64url without padding.
    init?(secret text: String) {
        let text = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard text.count == 22, let data = Data(base64Encoded: text + "=="), data.count == Self.secretBytes else { return nil }
        secret = data
    }

    /// The first invitation in a message somebody sent.
    public init?(message: String) {
        guard case .invitation(let found, _)? = GroupLink(message: message) else { return nil }
        self = found
    }

    public func link(relayHost: String) -> String {
        let text = secret.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return "https://\(relayHost)/join#\(text)"
    }

    /// 32 hex digits.
    public var room: String {
        derived("clusternav group room v1", bytes: 16).withUnsafeBytes { $0.map { String(format: "%02x", $0) }.joined() }
    }

    var key: SymmetricKey { derived("clusternav group key v1", bytes: 32) }

    private func derived(_ info: String, bytes: Int) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret), info: Data(info.utf8), outputByteCount: bytes)
    }
}

/// What a link to a group ride leads to.
public enum GroupLink: Sendable, Equatable {
    /// `relay` is the one this group is on, if the link says so.
    case invitation(GroupInvite, relay: String?)
    /// The end of it was lost on the way.
    case incomplete

    /// From `https://<relay>/join#<secret>` or `n250ride://group?relay=<relay>#<secret>`, the first complete one in a
    /// message. Without a secret, a page called "join" is about a group only on `ownRelay`.
    public init?(message: String, ownRelay: String? = nil) {
        var isIncomplete = false
        for match in message.matches(of: #/(?i)(?:https://([a-z0-9.-]+)/join|n250ride://group)/?(?:\?([^#\s]*))?(?:#([a-z0-9_-]*))?/#) {
            let host = match.1.map { $0.lowercased() }
            if let invite = match.3.flatMap({ GroupInvite(secret: String($0)) }) {
                let named = match.2?.firstMatch(of: #/(?i)(?:^|&)relay=([a-z0-9.-]+)/#)?.1.lowercased()
                self = .invitation(invite, relay: host ?? named)
                return
            }
            if let host { isIncomplete = isIncomplete || host == ownRelay?.lowercased() } else if match.3?.isEmpty == false { isIncomplete = true }
        }
        guard isIncomplete else { return nil }
        self = .incomplete
    }
}
