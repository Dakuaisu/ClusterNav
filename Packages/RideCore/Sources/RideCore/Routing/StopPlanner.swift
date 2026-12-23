import Foundation

public enum StopKind: String, Sendable, CaseIterable, Identifiable {
    case fuel, rest
    public var id: String { rawValue }
}

/// A place a search returned, before anything is known about the detour to it.
public struct StopCandidate: Sendable, Equatable {
    public var name: String
    public var coordinate: Coordinate

    public init(name: String, coordinate: Coordinate) {
        self.name = name
        self.coordinate = coordinate
    }
}

/// A stop worth offering: how much longer the ride takes with it, and how far it is
/// from the planned line.
public struct StopSuggestion: Sendable, Equatable, Identifiable {
    public var id: String { "\(name)|\(coordinate.latitude)|\(coordinate.longitude)" }
    public var name: String
    public var coordinate: Coordinate
    public var addedSeconds: Double
    public var offRouteMetres: Double
    /// How far along the route it comes, when a ride is under way.
    public var aheadMetres: Double?

    public init(name: String, coordinate: Coordinate, addedSeconds: Double, offRouteMetres: Double) {
        self.name = name
        self.coordinate = coordinate
        self.addedSeconds = addedSeconds
        self.offRouteMetres = offRouteMetres
    }
}

/// Chooses where to look for stops along a planned line and ranks what was found by
/// the time a stop adds to the ride, not by straight-line distance.
public enum StopPlanner {
    public static let maxSearchPoints = 4

    /// The order with the shortest way through all stops in straight lines. Every order is considered.
    public static func bestOrder(of stops: [Coordinate], from start: Coordinate, to end: Coordinate) -> [Int] {
        guard stops.count > 1, stops.count <= 12 else { return Array(stops.indices) }
        let all = 1 << stops.count
        // best[visited][last]: the shortest way through `visited` that ends at `last`.
        var best = [[Double]](repeating: [Double](repeating: .infinity, count: stops.count), count: all)
        var before = [[Int]](repeating: [Int](repeating: -1, count: stops.count), count: all)
        for i in stops.indices { best[1 << i][i] = start.distance(to: stops[i]) }
        for visited in 1..<all {
            for last in stops.indices where best[visited][last] < .infinity {
                for next in stops.indices where visited & (1 << next) == 0 {
                    let metres = best[visited][last] + stops[last].distance(to: stops[next]), grown = visited | (1 << next)
                    if metres < best[grown][next] - 0.001 {
                        best[grown][next] = metres
                        before[grown][next] = last
                    }
                }
            }
        }
        var visited = all - 1
        var last = stops.indices.min { best[visited][$0] + stops[$0].distance(to: end) < best[visited][$1] + stops[$1].distance(to: end) }!
        var order: [Int] = []
        while last >= 0 {
            order.append(last)
            (visited, last) = (visited & ~(1 << last), before[visited][last])
        }
        return order.reversed()
    }

    public static let maxOffRouteMetres = 1_500.0
    public static let shortlistSize = 5
    /// Two results this close with the same name are one place.
    static let samePlaceMetres = 75.0

    /// Evenly spaced points inside the line (never its ends): one for a short ride,
    /// up to `maxSearchPoints` for a long one.
    public static func searchPoints(along line: [Coordinate]) -> [Coordinate] {
        let lengths = zip(line, line.dropFirst()).map { $0.distance(to: $1) }
        let total = lengths.reduce(0, +)
        guard total > 0 else { return [] }
        let count = min(maxSearchPoints, max(1, Int(total / 3_000)))
        return (1...count).compactMap { index in
            var remaining = total * Double(index) / Double(count + 1)
            for (segment, length) in lengths.enumerated() {
                if remaining <= length, length > 0 {
                    let t = remaining / length
                    let a = line[segment], b = line[segment + 1]
                    return Coordinate(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                      longitude: a.longitude + (b.longitude - a.longitude) * t)
                }
                remaining -= length
            }
            return line.last
        }
    }

    /// Search radius around each point, wide enough for neighbouring searches to meet.
    public static func searchRadius(along line: [Coordinate]) -> Double {
        let total = zip(line, line.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
        let spacing = total / Double(searchPoints(along: line).count + 1)
        return min(max(spacing * 0.6, 1_000), 5_000)
    }

    /// The few candidates nearest the line, without duplicates, nearest first.
    public static func shortlist(_ found: [StopCandidate], along line: [Coordinate]) -> [(candidate: StopCandidate, offRouteMetres: Double)] {
        var kept: [(candidate: StopCandidate, offRouteMetres: Double)] = []
        let measured = found.map { (candidate: $0, offRouteMetres: distance(from: $0.coordinate, to: line)) }
            .filter { $0.offRouteMetres <= maxOffRouteMetres }
            .sorted { $0.offRouteMetres < $1.offRouteMetres }
        for item in measured where !kept.contains(where: {
            $0.candidate.name.caseInsensitiveCompare(item.candidate.name) == .orderedSame
                && $0.candidate.coordinate.distance(to: item.candidate.coordinate) < samePlaceMetres
        }) {
            kept.append(item)
            if kept.count == shortlistSize { break }
        }
        return kept
    }

    /// Smallest detour first. `viaSeconds` is the travel time through the stop to the
    /// destination; a stop on the way can't make the ride shorter than planned.
    public static func ranked(_ timed: [(candidate: StopCandidate, offRouteMetres: Double, viaSeconds: Double)],
                              baseSeconds: Double) -> [StopSuggestion] {
        timed.map {
            StopSuggestion(name: $0.candidate.name, coordinate: $0.candidate.coordinate,
                           addedSeconds: max($0.viaSeconds - baseSeconds, 0), offRouteMetres: $0.offRouteMetres)
        }
        .sorted { ($0.addedSeconds, $0.offRouteMetres) < ($1.addedSeconds, $1.offRouteMetres) }
    }

    /// Where a new stop fits with the least extra riding, as the crow flies.
    public static func bestPosition(for stop: Coordinate, among stops: [Coordinate], from start: Coordinate,
                                    to end: Coordinate) -> Int {
        let path = [start] + stops + [end]
        let extra = zip(path, path.dropFirst()).map { $0.distance(to: stop) + stop.distance(to: $1) - $0.distance(to: $1) }
        return extra.indices.min { extra[$0] < extra[$1] } ?? stops.count
    }

    /// Extra time for leaving the route and coming back, when it can't be asked for: riding
    /// a saved line, whose own way to the end no route service knows.
    public static func estimatedDetourSeconds(offRouteMetres: Double) -> Double {
        2 * offRouteMetres * 1.3 / RouteLine.defaultMetresPerSecond
    }

    /// Metres from a point to the nearest part of the line.
    static func distance(from point: Coordinate, to line: [Coordinate]) -> Double {
        guard let first = line.first else { return .infinity }
        let metresPerLongitude = cos(point.latitude * .pi / 180) * 111_320
        func local(_ c: Coordinate) -> (x: Double, y: Double) {
            ((c.longitude - point.longitude) * metresPerLongitude, (c.latitude - point.latitude) * 110_574)
        }
        var nearest = point.distance(to: first)
        for (a, b) in zip(line, line.dropFirst()) {
            let p = local(a), q = local(b)
            let dx = q.x - p.x, dy = q.y - p.y
            let lengthSquared = dx * dx + dy * dy
            let t = lengthSquared > 0 ? max(0, min(1, -(p.x * dx + p.y * dy) / lengthSquared)) : 0
            let x = p.x + t * dx, y = p.y + t * dy
            nearest = min(nearest, (x * x + y * y).squareRoot())
        }
        return nearest
    }
}
