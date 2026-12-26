import Foundation

/// A ride worth repeating: where to, any stops, and the route choices that go
/// with it. No route is stored; one is calculated from the rider's position each time.
public struct RidePlan: Sendable, Hashable, Codable, Identifiable {
    public let id: UUID
    public var name: String
    public var destination: Favourite
    public var stops: [Favourite]
    public var preferences: RoutePreferences

    public init(id: UUID = UUID(), name: String, destination: Favourite, stops: [Favourite] = [],
                preferences: RoutePreferences = RoutePreferences()) {
        self.id = id
        self.name = name
        self.destination = destination
        self.stops = Array(stops.prefix(Itinerary.maxStops))
        self.preferences = preferences
    }

    /// "To Office · via Fuel · no tolls", for a list row.
    public var summary: String {
        var parts = ["To \(destination.label)"]
        if !stops.isEmpty { parts.append("via \(stops.map(\.label).joined(separator: ", "))") }
        if preferences.avoidTolls { parts.append("no tolls") }
        if preferences.avoidHighways { parts.append("no highways") }
        return parts.joined(separator: " · ")
    }

    private enum CodingKeys: String, CodingKey { case id, name, destination, stops, stop, preferences }

    /// Plans saved before a trip could have several stops hold a single `stop`.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let stops = try c.decodeIfPresent([Favourite].self, forKey: .stops)
            ?? c.decodeIfPresent(Favourite.self, forKey: .stop).map { [$0] } ?? []
        self.init(id: try c.decode(UUID.self, forKey: .id), name: try c.decode(String.self, forKey: .name),
                  destination: try c.decode(Favourite.self, forKey: .destination), stops: stops,
                  preferences: try c.decode(RoutePreferences.self, forKey: .preferences))
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(name, forKey: .name)
        try c.encode(destination, forKey: .destination)
        try c.encode(stops, forKey: .stops)
        try c.encode(preferences, forKey: .preferences)
    }
}

public struct RidePlanList: Sendable, Equatable, Codable {
    public private(set) var items: [RidePlan] = []
    public static let maxPlans = 20

    public init(items: [RidePlan] = []) {
        self.items = Array(items.prefix(Self.maxPlans))
    }

    private static func name(of plan: RidePlan, longest: Int = FavouritesList.maxLabelLength) -> String {
        func cut(_ text: String) -> String {
            String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(longest)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return [plan.name, plan.destination.label].map(cut).first { !$0.isEmpty } ?? "Ride plan"
    }

    /// Newest first. A plan with the same name (ignoring case) is replaced. False when full.
    @discardableResult
    public mutating func save(_ plan: RidePlan) -> Bool {
        var plan = plan
        plan.name = Self.name(of: plan)
        let replaced = items.contains { $0.name.caseInsensitiveCompare(plan.name) == .orderedSame }
        guard replaced || items.count < Self.maxPlans else { return false }
        items.removeAll { $0.name.caseInsensitiveCompare(plan.name) == .orderedSame }
        items.insert(plan, at: 0)
        return true
    }

    /// A plan from somebody else never replaces one of the rider's own. Its name here, or nil when full.
    public mutating func add(_ plan: RidePlan) -> String? {
        guard items.count < Self.maxPlans else { return nil }
        // Room for a number, which only a name already taken needs.
        let short = Self.name(of: plan, longest: FavouritesList.maxLabelLength - 3)
        var plan = plan
        plan.name = Self.name(of: plan)
        var number = 2
        while items.contains(where: { $0.name.caseInsensitiveCompare(plan.name) == .orderedSame }) {
            plan.name = "\(short) \(number)"
            number += 1
        }
        return save(plan) ? plan.name : nil
    }

    public mutating func remove(_ id: UUID) {
        items.removeAll { $0.id == id }
    }
}
