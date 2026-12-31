public enum RouteCurviness: String, Codable, CaseIterable, Sendable, Identifiable {
    case fast, flowing, twisty

    public var id: String { rawValue }
    public var title: String {
        switch self {
        case .fast: "Fast"
        case .flowing: "Flowing"
        case .twisty: "Twisty"
        }
    }
}

/// Rider choices applied to every route request and reroute.
public struct RoutePreferences: Equatable, Hashable, Codable, Sendable {
    public var avoidTolls: Bool
    public var avoidHighways: Bool
    public var curviness: RouteCurviness
    public var prefersPaved: Bool

    public init(avoidTolls: Bool = false, avoidHighways: Bool = false, curviness: RouteCurviness = .fast,
                prefersPaved: Bool = false) {
        self.avoidTolls = avoidTolls
        self.avoidHighways = avoidHighways
        self.curviness = curviness
        self.prefersPaved = prefersPaved
    }

    private enum CodingKeys: String, CodingKey { case avoidTolls, avoidHighways, curviness, prefersPaved }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        avoidTolls = try container.decodeIfPresent(Bool.self, forKey: .avoidTolls) ?? false
        avoidHighways = try container.decodeIfPresent(Bool.self, forKey: .avoidHighways) ?? false
        curviness = (try? container.decode(RouteCurviness.self, forKey: .curviness)) ?? .fast
        prefersPaved = try container.decodeIfPresent(Bool.self, forKey: .prefersPaved) ?? false
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(avoidTolls, forKey: .avoidTolls)
        try container.encode(avoidHighways, forKey: .avoidHighways)
        try container.encode(curviness, forKey: .curviness)
        try container.encode(prefersPaved, forKey: .prefersPaved)
    }
}
