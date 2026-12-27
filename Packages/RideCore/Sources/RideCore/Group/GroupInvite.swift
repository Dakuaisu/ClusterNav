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

    /// From `https://<relay>/join#<secret>` or `n250ride://group#<secret>`.
    public init?(link: String) {
        guard let url = URLComponents(string: link.trimmingCharacters(in: .whitespacesAndNewlines)),
              case let scheme = url.scheme?.lowercased(),
              (scheme == "https" && url.path == "/join") || (scheme == "n250ride" && url.host?.lowercased() == "group"),
              var text = url.fragment, text.count == 22 else { return nil }
        text = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard let data = Data(base64Encoded: text + "=="), data.count == Self.secretBytes else { return nil }
        secret = data
    }

    /// The first invitation in a message somebody sent.
    public init?(message: String) {
        guard let found = message.split(whereSeparator: \.isWhitespace).lazy.compactMap({ GroupInvite(link: String($0)) }).first else { return nil }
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
