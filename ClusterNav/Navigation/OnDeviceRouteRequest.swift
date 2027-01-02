import Foundation
import RideCore

/// What the routing engine on the phone (Valhalla) is asked, as JSON: the wrapper's own types leave out alternatives and
/// send values that nobody chose.
enum OnDeviceRouteRequest {
    /// Looking for a second route takes too long beyond this.
    static let alternativesMetres = 500_000.0
    /// As many as the engine takes.
    static let mostExcluded = 50

    private struct Body: Encodable {
        struct Location: Encodable {
            let lat, lon: Double
            var type: String? = nil
            var heading, heading_tolerance: Int?
        }
        struct Options: Encodable {
            struct Motorcycle: Encodable { let use_highways, use_tolls: Double }
            let motorcycle: Motorcycle
        }
        let locations: [Location]
        let costing = "motorcycle"
        let costing_options: Options
        let alternates: Int
        let exclude_locations: [Location]?
        /// The same maneuvers without sentences, which nothing here reads.
        let directions_type = "maneuvers"
        let units = "kilometers"
        let roundabout_exits = true
    }

    static func json(for query: DirectionsQuery) -> String {
        var from = Body.Location(lat: query.origin.latitude, lon: query.origin.longitude, type: "break")
        if let heading = query.heading, heading.isFinite {
            let whole = Int(heading.truncatingRemainder(dividingBy: 360).rounded()) % 360
            from.heading = whole < 0 ? whole + 360 : whole
            from.heading_tolerance = 60
        }
        let to = Body.Location(lat: query.destination.latitude, lon: query.destination.longitude, type: "break")
        let excluded = query.avoiding.reversed().flatMap { $0.samples() }.prefix(mostExcluded).map { Body.Location(lat: $0.latitude, lon: $0.longitude) }
        let isShort = query.origin.distance(to: query.destination) <= alternativesMetres
        // Both are soft, as Apple's are: a toll road that is the only way is still found.
        let body = Body(locations: [from, to],
                        costing_options: .init(motorcycle: .init(use_highways: query.avoidHighways ? 0 : 0.5, use_tolls: query.avoidTolls ? 0 : 0.5)),
                        alternates: query.alternatives && from.heading == nil && isShort ? 2 : 0, exclude_locations: excluded.isEmpty ? nil : excluded)
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (try? encoder.encode(body)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }
}
