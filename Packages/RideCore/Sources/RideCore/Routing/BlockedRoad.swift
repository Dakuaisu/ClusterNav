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

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        guard let road = try Self(values.decode([Coordinate].self, forKey: .points)) else {
            throw DecodingError.dataCorruptedError(forKey: .points, in: values, debugDescription: "No road to block")
        }
        self = road
    }

    /// The road ahead on the route being ridden, from just past the rider.
    public init?(on line: RouteLine, from along: Double, metres: Double, speed: Double) {
        self.init(line.ahead(from: along + max(50, speed * 5), metres: metres))
    }

    public func isUsed(by route: [Coordinate]) -> Bool {
        guard let blocked = RoutePolyline(points), let line = RouteLine(points: route) else { return false }
        let near = Self.sameRoadMetres
        // A short one, just before the destination, has to be recognised from the part of it that is ridden.
        let isShort = blocked.length <= Self.alongMetres, step = isShort ? 5.0 : near
        var run = 0.0, ridden: (from: Double, to: Double)?
        for along in stride(from: 0, through: line.length, by: step) {
            guard let place = blocked.project(line.point(at: along), within: 0, blocked.length), place.offset <= near else {
                run = 0
                ridden = nil
                continue
            }
            run += step
            if !isShort, run > Self.alongMetres { return true }
            ridden = (min(ridden?.from ?? place.along, place.along), max(ridden?.to ?? place.along, place.along))
            if isShort, let ridden, ridden.to - ridden.from >= blocked.length * 0.6 { return true }
        }
        return false
    }

    /// Places on it, clear of its ends, for an engine that can be told where not to go.
    public func samples(spacing: Double = 60, inset: Double = 30) -> [Coordinate] {
        guard let line = RouteLine(points: points) else { return [] }
        guard line.length >= 2 * inset, spacing >= 1 else { return [line.point(at: line.length / 2)] }
        return stride(from: inset, through: line.length - inset, by: spacing).map(line.point)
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
        guard let line = RoutePolyline(points), let bearing = line.bearing(from: 0, to: min(50, line.length)) else { return [] }
        return [400.0, 1_000, 2_500].map { metres in
            [90.0, -90].compactMap { points[0].moved(metres, towards: bearing + $0) }
        }
    }
}

extension Coordinate {
    public func moved(_ metres: Double, towards bearing: Double) -> Coordinate? {
        let angle = bearing * .pi / 180
        return Coordinate(latitude: latitude + metres * cos(angle) / 110_574,
                          longitude: RoutePolyline.turn(from: 0, to: longitude + metres * sin(angle) / (111_320 * cos(latitude * .pi / 180))))
    }
}

extension PlannedRoute {
    /// This route and then `next`, as one. A side road ridden only to turn round in it is left out.
    public func joined(to next: PlannedRoute, drivingSide: DrivingSide) -> PlannedRoute {
        guard let mine = RouteLine(self), let other = RouteLine(next) else { return self }
        var back = 0.0
        while back + 20 <= min(mine.length - 50, other.length - 50),
              mine.point(at: mine.length - back - 20).distance(to: other.point(at: back + 20)) <= 15 { back += 20 }
        var first = back > 0 ? mine.beginning(of: self, to: mine.length - back) : self
        let second = back > 0 ? other.remainder(of: next, from: back) : next
        guard let last = first.steps.indices.last else { return second }
        // Its instruction announces an arrival; what happens here is known only from the lines.
        first.steps[last].forgetManeuver()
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
        var first = 0
        for step in route.steps where !step.points.isEmpty {
            let from = alongs[first]
            first += step.points.count
            if alongs[first - 1] <= end { steps.append(step); continue }
            var kept = step
            kept.points = ahead(from: from, metres: end - from)
            if !kept.points.isEmpty { steps.append(kept) }
            break
        }
        return PlannedRoute(steps: steps, expectedTravelSeconds: route.expectedTravelSeconds * end / length)
    }
}
