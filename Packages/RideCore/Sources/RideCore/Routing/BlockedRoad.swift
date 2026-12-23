import Foundation

/// A stretch of road the rider said can't be ridden, in either direction.
public struct BlockedRoad: Sendable, Equatable, Codable {
    static let sameRoadMetres = 20.0
    /// Crossing it at a junction is fine; riding along it isn't.
    static let alongMetres = 100.0

    public let points: [Coordinate]

    public init?(_ points: [Coordinate]) {
        guard RoutePolyline(points) != nil else { return nil }
        self.points = points
    }

    /// The road ahead on the route being ridden, from just past the rider.
    public init?(on line: RouteLine, from along: Double, metres: Double, speed: Double) {
        self.init(line.ahead(from: along + max(50, speed * 5), metres: metres))
    }

    public func isUsed(by route: [Coordinate]) -> Bool {
        guard let blocked = RoutePolyline(points), let line = RouteLine(points: route) else { return false }
        let step = Self.sameRoadMetres
        var run = 0.0
        for along in stride(from: 0, through: line.length, by: step) {
            let near = blocked.project(line.point(at: along), within: 0, blocked.length).map { $0.offset <= step } ?? false
            run = near ? run + step : 0
            if run > Self.alongMetres { return true }
        }
        return false
    }

    /// Where a followed line is clear of it again, when it is still ahead.
    public func end(on line: RouteLine, after progress: Double) -> Double? {
        let ends = [points[0], points[points.count - 1]].compactMap { line.along($0, near: progress, within: Self.sameRoadMetres) }
        guard ends.count == 2, let end = ends.max(), end > progress else { return nil }
        return min(end + 50, line.length)
    }

    /// Places to go through when every route offered uses it, nearest first and in pairs, one on
    /// each side. Beside its beginning, where the last roads off it are.
    public var waysRound: [[Coordinate]] {
        guard let line = RouteLine(points: points), let bearing = RoutePolyline(points)?.bearing(from: 0, to: line.length) else { return [] }
        return [400.0, 1_000, 2_500].map { metres in
            [90.0, -90].compactMap { points[0].moved(metres, towards: bearing + $0) }
        }
    }
}

extension Coordinate {
    public func moved(_ metres: Double, towards bearing: Double) -> Coordinate? {
        let angle = bearing * .pi / 180
        return Coordinate(latitude: latitude + metres * cos(angle) / 110_574,
                          longitude: longitude + metres * sin(angle) / (111_320 * cos(latitude * .pi / 180)))
    }
}

extension PlannedRoute {
    /// This route and then `next`, as one. A side road ridden only to turn round in it is left out.
    public func joined(to next: PlannedRoute, drivingSide: DrivingSide = .left) -> PlannedRoute {
        guard let mine = RouteLine(self), let other = RouteLine(next) else { return self }
        var back = 0.0
        while back + 20 <= min(mine.length - 50, other.length - 50),
              mine.point(at: mine.length - back - 20).distance(to: other.point(at: back + 20)) <= 15 { back += 20 }
        var first = back > 0 ? mine.beginning(of: self, to: mine.length - back) : self
        let second = back > 0 ? other.remainder(of: next, from: back) : next
        guard let last = first.steps.indices.last else { return second }
        // Its instruction announces an arrival; what happens here is known only from the lines.
        first.steps[last].instructions = ""
        if let into = RoutePolyline(first.steps.flatMap(\.points)), let out = RoutePolyline(second.steps.flatMap(\.points)),
           let before = into.bearing(from: into.length - 30, to: into.length), let after = out.bearing(from: 0, to: 30) {
            let angle = RoutePolyline.turn(from: before, to: after)
            if abs(angle) >= 30 { first.steps[last].maneuver = ManeuverClassifier.byGeometry(angle, drivingSide: drivingSide) }
        }
        return PlannedRoute(steps: first.steps + second.steps,
                            expectedTravelSeconds: first.expectedTravelSeconds + second.expectedTravelSeconds)
    }
}

extension RouteLine {
    /// The part of `route`, whose line this is, up to `end`.
    func beginning(of route: PlannedRoute, to end: Double) -> PlannedRoute {
        var steps: [PlannedStep] = []
        var from = 0.0
        for step in route.steps where !step.points.isEmpty {
            let metres = zip(step.points, step.points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
            defer { from += metres }
            if from + metres <= end { steps.append(step); continue }
            var kept = step
            kept.points = ahead(from: from, metres: end - from)
            if !kept.points.isEmpty { steps.append(kept) }
            break
        }
        return PlannedRoute(steps: steps, expectedTravelSeconds: route.expectedTravelSeconds * end / length)
    }
}
