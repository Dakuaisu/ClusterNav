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
    /// See `GPXFile.gaps`.
    public let gaps: [Int]
    private let polyline: RoutePolyline
    var alongs: [Double] { polyline.alongs }

    /// The line of a calculated route.
    public init?(_ route: PlannedRoute) {
        self.init(points: route.steps.flatMap(\.points), seconds: route.expectedTravelSeconds)
    }

    public init?(points: [Coordinate], seconds: Double? = nil, gaps: [Int] = []) {
        guard let polyline = RoutePolyline(points) else { return nil }
        self.points = points
        self.gaps = gaps.filter { points.indices.dropFirst().contains($0) }
        self.polyline = polyline
        length = polyline.length
        self.seconds = seconds ?? polyline.length / Self.defaultMetresPerSecond
    }

    public static func == (a: RouteLine, b: RouteLine) -> Bool { a.points == b.points && a.seconds == b.seconds && a.gaps == b.gaps }

    /// No road is known here, so the way across is calculated to its far end.
    private func gap(at along: Double) -> ClosedRange<Double>? {
        gaps.lazy.map { alongs[$0 - 1]...alongs[$0] }.first { $0.lowerBound + 1 < along && along < $0.upperBound - 1 }
    }

    /// Where to pick the line up. `progress` is how far the rider has already followed it;
    /// nil when unknown: a ride just beginning, or with `resuming` one interrupted anywhere on it.
    public func join(from position: Coordinate, progress: Double?, resuming: Bool = false) -> Join {
        if progress == nil, !resuming {
            if position.distance(to: points[0]) <= Self.endpointMetres { return .onLine(0) }
            if let near = polyline.project(position, within: 0, length), near.offset <= Self.onLineMetres,
               length - near.along > Self.endpointMetres, gap(at: near.along) == nil {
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
        if let gap = gap(at: nearest.along) { return .reach(point(at: gap.upperBound), along: gap.upperBound) }
        if nearest.offset <= Self.onLineMetres { return .onLine(nearest.along) }
        // A little past the nearest point, so the way back doesn't start with a U-turn.
        var along = min(nearest.along + Self.rejoinLeadMetres, length)
        if let gap = gap(at: along) { along = gap.upperBound }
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

    /// The place nearest to `position` on one stretch of the line, and how far from it that is.
    func nearest(to position: Coordinate, from start: Double, to end: Double) -> (along: Double, offset: Double)? {
        polyline.project(position, within: max(start, 0), min(end, length))
    }

    /// The stretch of line from `along`, at most `metres` long.
    public func ahead(from along: Double, metres: Double) -> [Coordinate] {
        let from = min(max(along, 0), length), to = min(from + metres, length)
        return to - from > 1 ? slice(from, to) : []
    }

    /// A route needs some length: right at the end, the last few metres are left.
    private var lastStart: Double { max(length - 5, 0) }

    /// Guidance along the rest of the line, after an optional calculated way to it.
    public func route(from start: Double, leadIn: PlannedRoute? = nil, drivingSide: DrivingSide) -> PlannedRoute {
        var steps = leadIn?.steps ?? []
        // The way to the line is a route already, and it ends where the line is met.
        let along = min(max(start, 0), steps.isEmpty ? lastStart : length)
        // Its last instruction announces an arrival, but the ride carries on along the line.
        if let last = steps.lastIndex(where: { !$0.points.isEmpty }) { steps[last].forgetManeuver() }
        var from = along
        for corner in corners(drivingSide: drivingSide) where corner.along > along + 10 {
            steps.append(PlannedStep(points: slice(from, corner.along), instructions: corner.instructions,
                                     maneuver: corner.maneuver))
            from = corner.along
        }
        if length - from > 1 { steps.append(PlannedStep(points: slice(from, length), instructions: "", maneuver: .arrival)) }
        return PlannedRoute(steps: steps, expectedTravelSeconds: (leadIn?.expectedTravelSeconds ?? 0)
                            + seconds * max(length - along, 0) / length)
    }

    /// What is left of `route`, whose line this is, from `along`: maneuvers already passed are gone.
    public func remainder(of route: PlannedRoute, from start: Double) -> PlannedRoute {
        let along = min(max(start, 0), lastStart)
        var steps: [PlannedStep] = []
        var first = 0
        for step in route.steps where !step.points.isEmpty {
            let end = first + step.points.count
            defer { first = end }
            guard end <= alongs.count, alongs[end - 1] > along + 1 || end == alongs.count else { continue }
            var kept = step
            if alongs[first] < along {
                kept.points = [point(at: along)] + (first..<end).filter { alongs[$0] > along }.map { points[$0] }
            }
            steps.append(kept)
        }
        return PlannedRoute(steps: steps, expectedTravelSeconds: route.expectedTravelSeconds * max(length - along, 0) / length)
    }

    public func reversed() -> RouteLine {
        RouteLine(points: points.reversed(), seconds: seconds, gaps: gaps.map { points.count - $0 }.reversed()) ?? self
    }

    struct Corner: Equatable {
        var along: Double
        var angle: Double
        var maneuver: Maneuver?
        var instructions = ""
    }

    /// Places where the line changes direction within a junction's length. Long bends are
    /// the road itself and get no arrow.
    func corners(drivingSide: DrivingSide) -> [Corner] {
        var found: [Corner] = []
        var at = 25.0
        while at <= length - 25 {
            defer { at += 5 }
            // The line only looks like it turns where a gap begins and ends.
            if gaps.contains(where: { alongs[$0 - 1] - 25 < at && at < alongs[$0] + 25 }) { continue }
            guard let angle = bend(at), abs(angle) >= 50 else { continue }
            if let last = found.last, at - last.along <= 40, (last.angle > 0) == (angle > 0) {
                if abs(angle) > abs(last.angle) { found[found.count - 1] = Corner(along: at, angle: angle) }
            } else {
                found.append(Corner(along: at, angle: angle))
            }
        }
        // In, round and out again: two corners against the circulation with an arc between.
        let circulation = drivingSide == .left ? 1.0 : -1.0
        // The corners of a small ring run into each other.
        let rings = rings(circulation)
        found = found.filter { corner in !rings.contains { $0.entry - 30 < corner.along && corner.along < $0.exit + 30 } }
        found = (found.filter { !isSwerve($0, among: found) }
                 + rings.map { Corner(along: $0.exit, angle: -circulation * 90, instructions: Self.ringInstructions) }).sorted { $0.along < $1.along }
        var result: [Corner] = []
        var i = 0
        while i < found.count {
            var corner = found[i]
            if !corner.instructions.isEmpty {
                // Named already.
            } else if corner.angle * circulation < 0,
               let exit = found[(i + 1)...].firstIndex(where: { $0.angle * circulation < 0 }),
               found[exit].along - corner.along <= 200,
               isRing(from: corner.along + 10, to: found[exit].along - 10, circulation: circulation) {
                corner = found[exit]
                corner.instructions = Self.ringInstructions
                i = exit
            } else {
                corner.maneuver = ManeuverClassifier.byGeometry(corner.angle, drivingSide: drivingSide)
            }
            result.append(corner)
            i += 1
        }
        return result
    }

    private static let ringInstructions = "Take the exit at the roundabout"

    /// Where the road swings in against the circulation, round with it and out against it again within a few metres each.
    private func rings(_ circulation: Double) -> [(entry: Double, exit: Double)] {
        let step = 5.0, places = polyline.positions(every: step)
        guard places.count > 6 else { return [] }
        let ways = (1..<(places.count - 1)).map { RoutePolyline.bearing(from: places[$0 - 1], to: places[$0 + 1]) }
        let turns = zip(ways, ways.dropFirst()).map { a, b -> Double in
            guard let a, let b else { return 0 }
            return RoutePolyline.turn(from: a, to: b) * circulation
        }
        func swing(from start: Int) -> (end: Int, degrees: Double) {
            var end = start, degrees = 0.0
            while end < turns.count, end - start < 4, turns[end] < -5 {
                degrees -= turns[end]
                end += 1
            }
            return (end, degrees)
        }
        func place(_ start: Int, _ end: Int) -> Double { (Double(start + end) / 2 + 1) * step }
        var found: [(entry: Double, exit: Double)] = []
        var i = 0
        while i < turns.count {
            let into = swing(from: i)
            guard into.degrees >= 45 else { i += 1; continue }
            var end = into.end, round = 0.0, turning = 0
            while end < turns.count, end - into.end <= 40, turns[end] >= -5 {
                round += turns[end]
                if turns[end] > 4 { turning += 1 }
                end += 1
            }
            let out = swing(from: end)
            if out.degrees >= 45, round >= 50, Double(turning) >= 0.7 * Double(end - into.end) {
                found.append((place(i, into.end), place(end, out.end)))
                i = out.end
            } else {
                i += 1
            }
        }
        // Where the line only jumps across a gap, there is no road to say anything about.
        return found.filter { ring in !gaps.contains { alongs[$0 - 1] - 25 < ring.exit && ring.entry < alongs[$0] + 25 } }
    }

    /// A road that swings aside and carries on as before is no turn, unless the next corner takes the direction back.
    private func isSwerve(_ corner: Corner, among found: [Corner]) -> Bool {
        guard let into = polyline.bearing(from: corner.along - 60, to: corner.along - 35),
              let out = polyline.bearing(from: corner.along + 35, to: corner.along + 60),
              abs(RoutePolyline.turn(from: into, to: out)) < 25 else { return false }
        return !found.contains { ($0.angle > 0) != (corner.angle > 0) && abs($0.along - corner.along) < 80 }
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

    func point(at along: Double) -> Coordinate {
        let i = min(max(firstIndex(atOrPast: along), 1), points.count - 1)
        let span = alongs[i] - alongs[i - 1]
        let t = span > 0 ? min(max((along - alongs[i - 1]) / span, 0), 1) : 0
        let a = points[i - 1], b = points[i], longitude = a.longitude + RoutePolyline.turn(from: a.longitude, to: b.longitude) * t
        return Coordinate(latitude: a.latitude + (b.latitude - a.latitude) * t, longitude: RoutePolyline.turn(from: 0, to: longitude)) ?? a
    }
}
