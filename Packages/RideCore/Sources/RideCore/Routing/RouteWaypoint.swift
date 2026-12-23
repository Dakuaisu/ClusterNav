import Foundation

/// A place marked in a GPX file near its line, such as a pass or a fuel stop.
public struct RouteWaypoint: Sendable, Equatable, Codable {
    public enum Kind: String, Sendable, Codable, CaseIterable {
        case fuel, food, view, pass, sleep, camp, parking, other
    }

    public let at: Coordinate
    /// Empty when the file gives none.
    public let name: String
    public let kind: Kind
    /// Where along the line it is passed.
    public let alongMetres: Double

    public init(at: Coordinate, name: String, kind: Kind, alongMetres: Double) {
        self.at = at
        self.name = name
        self.kind = kind
        self.alongMetres = alongMetres
    }

    public static let maxCount = 100
    public static let maxNameLength = 40
    /// Exports often carry every pin of a whole map; only those by the route are kept.
    static let maxOffRouteMetres = 2_000.0

    /// The file's symbol or type says it best; its name is the next clue. Whole words only,
    /// so a Gasthof isn't a petrol station.
    static func kind(symbol: String, name: String) -> Kind {
        for text in [symbol, name] {
            let words = Set(text.lowercased().components(separatedBy: CharacterSet.letters.inverted))
            if let match = keywords.first(where: { !$0.words.isDisjoint(with: words) }) { return match.kind }
        }
        return .other
    }

    private static let keywords: [(kind: Kind, words: Set<String>)] = [
        (.fuel, ["gas", "fuel", "petrol"]),
        (.food, ["restaurant", "food", "cafe", "café", "coffee", "chai", "tea", "dhaba", "diner", "bakery"]),
        (.camp, ["camp", "campground", "campsite", "camping"]),
        (.sleep, ["hotel", "lodging", "lodge", "hostel", "homestay"]),
        (.parking, ["parking"]),
        (.view, ["view", "viewpoint", "scenic", "overlook", "panorama", "lookout"]),
        (.pass, ["pass", "summit", "peak", "mountain", "ghat"]),
    ]

    /// Those near the line, in riding order. `metres` is its length as the rider is told it.
    static func along(_ line: [Coordinate], metres: Double, _ found: [(at: Coordinate, name: String, symbol: String)]) -> [RouteWaypoint] {
        guard !found.isEmpty, let polyline = RoutePolyline(line) else { return [] }
        return found.compactMap { pin -> RouteWaypoint? in
            guard let near = polyline.project(pin.at, within: 0, polyline.length), near.offset <= maxOffRouteMetres else { return nil }
            let name = pin.name.components(separatedBy: .newlines).joined(separator: " ").trimmingCharacters(in: .whitespaces)
            return RouteWaypoint(at: pin.at, name: String(name.prefix(maxNameLength)),
                                 kind: kind(symbol: pin.symbol, name: name), alongMetres: near.along * metres / polyline.length)
        }
        .sorted { $0.alongMetres < $1.alongMetres }
        .prefix(maxCount).map { $0 }
    }
}
