import Foundation

/// A saved line the rider wants to follow, and where along it to pick it up.
public struct RouteLine: Sendable, Equatable {
    public enum Join: Sendable, Equatable {
        /// Already on the line, this far along it.
        case onLine(Double)
        /// Get to this point first, then follow the line from there.
        case reach(Coordinate, along: Double)
    }

    /// Inside the guidance engine's own off-route limit, so joining can't start a reroute.
    static let onLineMetres = 35.0
    static let endpointMetres = 60.0
    static let rejoinLeadMetres = 150.0
    static let rejoinWindowMetres = 5_000.0
    static let rejoinMaxOffsetMetres = 2_000.0
    static let defaultMetresPerSecond = 40.0 / 3.6

    public let points: [Coordinate]
    public let length: Double
    public let seconds: Double
    private let polyline: RoutePolyline
    private let alongs: [Double]

    public init?(points: [Coordinate], seconds: Double? = nil) {
        guard let polyline = RoutePolyline(points) else { return nil }
        self.points = points
        self.polyline = polyline
        length = polyline.length
        self.seconds = seconds ?? polyline.length / Self.defaultMetresPerSecond
        var alongs = [0.0]
        for i in points.indices.dropFirst() {
            let d = polyline.local(points[i]) - polyline.local(points[i - 1])
            alongs.append(alongs[i - 1] + (d.x * d.x + d.y * d.y).squareRoot())
        }
        self.alongs = alongs
    }

    public static func == (a: RouteLine, b: RouteLine) -> Bool { a.points == b.points && a.seconds == b.seconds }

    /// Where to pick the line up. `progress` is how far the rider has already followed it;
    /// nil when unknown: a ride just beginning, or with `resuming` one interrupted anywhere on it.
    public func join(from position: Coordinate, progress: Double?, resuming: Bool = false) -> Join {
        if progress == nil, !resuming {
            if position.distance(to: points[0]) <= Self.endpointMetres { return .onLine(0) }
            if let near = polyline.project(position, within: 0, length), near.offset <= Self.onLineMetres,
               length - near.along > Self.endpointMetres {
                return .onLine(near.along)
            }
            return .reach(points[0], along: 0)
        }
        let from = min(max(progress ?? 0, 0), length)
        var nearest = polyline.project(position, within: from,
                                       progress == nil ? length : min(from + Self.rejoinWindowMetres, length))
        if nearest.map({ $0.offset > Self.rejoinMaxOffsetMetres }) ?? true {
            nearest = polyline.project(position, within: from, length)
        }
        guard let nearest else { return .reach(points[points.count - 1], along: length) }
        if nearest.offset <= Self.onLineMetres { return .onLine(nearest.along) }
        // A little past the nearest point, so the way back doesn't start with a U-turn.
        let along = min(nearest.along + Self.rejoinLeadMetres, length)
        return .reach(point(at: along), along: along)
    }

    /// How far along the line a position is, or nil when it isn't on it. Where the line passes
    /// the place twice, the pass within 5 km of `near` is preferred.
    public func along(_ position: Coordinate, near: Double, within metres: Double) -> Double? {
        let windows = [(max(near - Self.rejoinWindowMetres, 0), min(near + Self.rejoinWindowMetres, length)), (0, length)]
        for (from, to) in windows {
            if let found = polyline.project(position, within: from, to), found.offset <= metres { return found.along }
        }
        return nil
    }

    /// Guidance along the rest of the line, after an optional calculated way to it.
    public func route(from along: Double, leadIn: PlannedRoute? = nil) -> PlannedRoute {
        var steps = leadIn?.steps ?? []
        // Its last instruction announces an arrival, but the ride carries on along the line.
        if let last = steps.indices.last { steps[last].instructions = "" }
        var from = along
        for corner in corners() where corner.along > along + 10 {
            steps.append(PlannedStep(points: slice(from, corner.along), instructions: corner.instructions,
                                     maneuver: corner.maneuver))
            from = corner.along
        }
        if length - from > 1 { steps.append(PlannedStep(points: slice(from, length), instructions: "", maneuver: .arrival)) }
        return PlannedRoute(steps: steps, expectedTravelSeconds: (leadIn?.expectedTravelSeconds ?? 0)
                            + seconds * max(length - along, 0) / length)
    }

    public func reversed() -> RouteLine {
        RouteLine(points: points.reversed(), seconds: seconds) ?? self
    }

    struct Corner: Equatable {
        var along: Double
        var angle: Double
        var maneuver: Maneuver?
        var instructions = ""
    }

    /// Places where the line changes direction within a junction's length. Long bends are
    /// the road itself and get no arrow.
    func corners(drivingSide: DrivingSide = .left) -> [Corner] {
        var found: [Corner] = []
        var at = 25.0
        while at <= length - 25 {
            defer { at += 5 }
            guard let angle = bend(at), abs(angle) >= 50 else { continue }
            if let last = found.last, at - last.along <= 40, (last.angle > 0) == (angle > 0) {
                if abs(angle) > abs(last.angle) { found[found.count - 1] = Corner(along: at, angle: angle) }
            } else {
                found.append(Corner(along: at, angle: angle))
            }
        }
        // In, round and out again: two corners against the circulation with an arc between.
        let circulation = drivingSide == .left ? 1.0 : -1.0
        var result: [Corner] = []
        var i = 0
        while i < found.count {
            var corner = found[i]
            if corner.angle * circulation < 0,
               let exit = found[(i + 1)...].firstIndex(where: { $0.angle * circulation < 0 }),
               found[exit].along - corner.along <= 200,
               isRing(from: corner.along + 10, to: found[exit].along - 10, circulation: circulation) {
                corner = found[exit]
                corner.instructions = "Take the exit at the roundabout"
                i = exit
            } else {
                corner.maneuver = ManeuverClassifier.byGeometry(corner.angle, drivingSide: drivingSide)
            }
            result.append(corner)
            i += 1
        }
        return result
    }

    /// Keeps turning the way traffic circulates, unlike a corner between two straights.
    private func isRing(from a: Double, to b: Double, circulation: Double) -> Bool {
        let bearings = stride(from: a, through: b - 10, by: 10).compactMap { polyline.bearing(from: $0, to: $0 + 10) }
        let turns = zip(bearings, bearings.dropFirst()).map { RoutePolyline.turn(from: $0, to: $1) * circulation }
        return turns.reduce(0, +) >= 60 && Double(turns.filter { $0 > 5 }.count) >= 0.7 * Double(turns.count)
    }

    private func bend(_ at: Double) -> Double? {
        guard let into = polyline.bearing(from: at - 25, to: at - 8),
              let out = polyline.bearing(from: at + 8, to: at + 25) else { return nil }
        return RoutePolyline.turn(from: into, to: out)
    }

    private func slice(_ from: Double, _ to: Double) -> [Coordinate] {
        let first = firstIndex(atOrPast: from + 0.1), end = firstIndex(atOrPast: to - 0.1)
        return [point(at: from)] + (first < end ? Array(points[first..<end]) : []) + [point(at: to)]
    }

    private func firstIndex(atOrPast along: Double) -> Int {
        var low = 0, high = alongs.count
        while low < high {
            let mid = (low + high) / 2
            if alongs[mid] < along { low = mid + 1 } else { high = mid }
        }
        return low
    }

    private func point(at along: Double) -> Coordinate {
        let i = min(max(firstIndex(atOrPast: along), 1), points.count - 1)
        let span = alongs[i] - alongs[i - 1]
        let t = span > 0 ? min(max((along - alongs[i - 1]) / span, 0), 1) : 0
        let a = points[i - 1], b = points[i]
        return Coordinate(latitude: a.latitude + (b.latitude - a.latitude) * t,
                          longitude: a.longitude + (b.longitude - a.longitude) * t) ?? a
    }
}
