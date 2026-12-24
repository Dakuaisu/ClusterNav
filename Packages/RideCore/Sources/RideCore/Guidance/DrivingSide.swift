import Foundation

/// Which side of the road traffic keeps to. Sets roundabout circulation and the
/// side of U-turns (left-hand traffic, e.g. India: clockwise roundabouts, U-turns
/// to the right).
public enum DrivingSide: String, Sendable, Codable {
    case left
    case right
}

public enum DrivingSidePreference: String, Sendable, Codable, CaseIterable {
    case automatic, left, right

    public func resolved(regionCode: String? = Locale.current.region?.identifier) -> DrivingSide {
        switch self {
        case .left: .left
        case .right: .right
        case .automatic: Self.keepsLeft.contains(regionCode?.uppercased() ?? "") ? .left : .right
        }
    }

    /// On both Wikipedia's and worldstandards.eu's list of left-hand traffic, 2026-12-24.
    static let keepsLeft: Set<String> = [
        "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM", "FJ", "FK", "GB",
        "GD", "GG", "GY", "HK", "ID", "IE", "IM", "IN", "JE", "JM", "JP", "KE", "KI", "KN", "KY", "LC", "LK", "LS",
        "MO", "MS", "MT", "MU", "MV", "MW", "MY", "MZ", "NA", "NF", "NP", "NR", "NU", "NZ", "PG", "PK", "PN", "SB",
        "SC", "SG", "SH", "SR", "SZ", "TC", "TH", "TK", "TL", "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS",
        "ZA", "ZM", "ZW",
    ]
}
