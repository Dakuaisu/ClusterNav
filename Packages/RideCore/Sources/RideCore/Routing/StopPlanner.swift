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
    public static let maxSearchPoints = 10
    /// One search reaches five kilometres each way, but in a town it finds more than it returns.
    private static let shortMetres = 36_000.0

    /// The order with the shortest way through all stops in straight lines. Every order is considered.
    public static func bestOrder(of stops: [Coordinate], from start: Coordinate, to end: Coordinate) -> [Int] {
        guard stops.count > 1, stops.count <= 12 else { return Array(stops.indices) }
        let all = 1 << stops.count
        let between = stops.map { a in stops.map { a.distance(to: $0) } }, home = stops.map { $0.distance(to: end) }
        // best[visited][last]: the shortest way through `visited` that ends at `last`.
        var best = [[Double]](repeating: [Double](repeating: .infinity, count: stops.count), count: all)
        var before = [[Int]](repeating: [Int](repeating: -1, count: stops.count), count: all)
        for i in stops.indices { best[1 << i][i] = start.distance(to: stops[i]) }
        for visited in 1..<all {
            for last in stops.indices where best[visited][last] < .infinity {
                for next in stops.indices where visited & (1 << next) == 0 {
                    let metres = best[visited][last] + between[last][next], grown = visited | (1 << next)
                    if metres < best[grown][next] - 0.001 {
                        best[grown][next] = metres
                        before[grown][next] = last
                    }
                }
            }
        }
        var visited = all - 1
        var last = stops.indices.min { best[visited][$0] + home[$0] < best[visited][$1] + home[$1] }!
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
        guard let line = RouteLine(points: line) else { return [] }
        let count = line.length <= shortMetres ? min(4, max(1, Int(line.length / 3_000)))
            : min(maxSearchPoints, Int((line.length / 9_000).rounded(.up)))
        return (1...count).map { line.point(at: line.length * Double($0) / Double(count + 1)) }
    }

    /// Search radius around each point, wide enough for neighbouring searches to meet.
    public static func searchRadius(along line: [Coordinate]) -> Double {
        let total = zip(line, line.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
        let spacing = total / Double(searchPoints(along: line).count + 1)
        return min(max(spacing * 0.6, 1_000), 5_000)
    }

    /// The few candidates nearest the line, without duplicates, nearest first.
    public static func shortlist(_ found: [StopCandidate], along line: [Coordinate]) -> [(candidate: StopCandidate, offRouteMetres: Double)] {
        guard let line = RoutePolyline(line) else { return [] }
        var kept: [(candidate: StopCandidate, offRouteMetres: Double)] = []
        let measured = found.map { (candidate: $0, offRouteMetres: line.project($0.coordinate, within: 0, line.length)?.offset ?? .infinity) }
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
        RoutePolyline(line).flatMap { $0.project(point, within: 0, $0.length)?.offset } ?? line.first?.distance(to: point) ?? .infinity
    }
}
