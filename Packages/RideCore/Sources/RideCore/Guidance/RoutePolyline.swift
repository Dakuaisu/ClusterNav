import Foundation

/// A route line. Positions along it are metres from its start.
struct RoutePolyline: Sendable {
    let length: Double
    /// Where along the line each of the points it was made from is.
    let alongs: [Double]
    /// Degrees east of the first point and degrees of latitude, without repeated points. Metres are
    /// worked out where they are needed: one scale for a long route is wrong at its far end.
    private let points: [SIMD2<Double>]
    private let cumulative: [Double]
    private let firstLongitude: Double

    init?(_ coordinates: [Coordinate]) {
        guard let first = coordinates.first else { return nil }
        firstLongitude = first.longitude
        var points = [SIMD2(0, first.latitude)], cumulative = [0.0], alongs = [0.0]
        var east = 0.0
        for (before, c) in zip(coordinates, coordinates.dropFirst()) {
            let last = points[points.count - 1]
            let p = SIMD2(last.x + Self.turn(from: before.longitude, to: c.longitude), c.latitude)
            let step = Self.length((p - last) * Self.metresPerDegree(at: (p.y + last.y) / 2))
            if step > 0.01 {
                points.append(p)
                cumulative.append(cumulative[cumulative.count - 1] + step)
            }
            alongs.append(cumulative[cumulative.count - 1])
        }
        guard points.count >= 2 else { return nil }
        self.points = points
        self.cumulative = cumulative
        self.alongs = alongs
        length = cumulative[cumulative.count - 1]
    }

    /// Closest point to `c` on the part of the line between `lower` and `upper` metres, leaving out
    /// what runs against `course`.
    func project(_ c: Coordinate, within lower: Double, _ upper: Double, course: Double? = nil) -> (along: Double, offset: Double)? {
        guard lower <= min(upper, length) else { return nil }
        let here = SIMD2(Self.turn(from: firstLongitude, to: c.longitude), c.latitude), scale = Self.metresPerDegree(at: c.latitude)
        var best: (along: Double, offset: Double)?
        for i in segment(at: lower)..<(points.count - 1) {
            guard cumulative[i] <= upper else { break }
            if let course, runs(i, against: course) { continue }
            let fit = nearest(on: i, to: here, scale, lower, upper)
            if best == nil || fit.offset < best!.offset { best = (fit.along, fit.offset) }
        }
        return best
    }

    /// Walking forward from `lower`, the first point where the distance to `c` stops falling,
    /// so a later stretch doubling back beside the line (a U-turn) cannot win as `project` lets it.
    func projectForward(_ c: Coordinate, from lower: Double, _ upper: Double) -> (along: Double, offset: Double)? {
        guard lower <= min(upper, length) else { return nil }
        let here = SIMD2(Self.turn(from: firstLongitude, to: c.longitude), c.latitude), scale = Self.metresPerDegree(at: c.latitude)
        for i in segment(at: lower)..<(points.count - 1) {
            guard cumulative[i] <= upper else { break }
            let fit = nearest(on: i, to: here, scale, lower, upper)
            if fit.isAtEnd, i + 2 < points.count, cumulative[i + 1] < upper { continue }
            return (fit.along, fit.offset)
        }
        return nil
    }

    func runs(against course: Double, at along: Double) -> Bool { runs(segment(at: along), against: course) }

    private func runs(_ segment: Int, against course: Double) -> Bool {
        let way = (points[segment + 1] - points[segment]) * Self.metresPerDegree(at: points[segment].y), angle = course * .pi / 180
        return way.x * sin(angle) + way.y * cos(angle) < 0
    }

    private func nearest(on i: Int, to here: SIMD2<Double>, _ scale: SIMD2<Double>, _ lower: Double, _ upper: Double)
        -> (along: Double, offset: Double, isAtEnd: Bool) {
        let a = (points[i] - here) * scale, ab = (points[i + 1] - points[i]) * scale
        let segment = cumulative[i + 1] - cumulative[i]
        let least = min(max((lower - cumulative[i]) / segment, 0), 1), most = min((upper - cumulative[i]) / segment, 1)
        let t = min(max(-(a.x * ab.x + a.y * ab.y) / (ab.x * ab.x + ab.y * ab.y), least), most)
        return (cumulative[i] + t * segment, Self.length(a + ab * t), t == 1)
    }

    /// Index of the segment that `along` is on.
    private func segment(at along: Double) -> Int {
        var lo = 0, hi = cumulative.count - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if cumulative[mid] <= along { lo = mid } else { hi = mid }
        }
        return lo
    }

    private func position(at along: Double) -> SIMD2<Double> {
        let i = segment(at: along)
        let t = min(max((along - cumulative[i]) / (cumulative[i + 1] - cumulative[i]), 0), 1)
        return points[i] + (points[i + 1] - points[i]) * t
    }

    /// Compass bearing (degrees clockwise from north) from one position to another.
    func bearing(from a: Double, to b: Double) -> Double? {
        let start = position(at: a)
        let v = (position(at: b) - start) * Self.metresPerDegree(at: start.y)
        guard Self.length(v) > 1 else { return nil }
        let degrees = atan2(v.x, v.y) * 180 / .pi
        return degrees < 0 ? degrees + 360 : degrees
    }

    /// How many of the line's own points between two places turn it clearly to one side (1 is right, -1 left).
    func bendingPoints(from start: Double, to end: Double, side: Double) -> Int {
        var count = 0
        for i in max(segment(at: start), 1)..<(points.count - 1) where cumulative[i] >= start {
            guard cumulative[i] <= end else { break }
            if let into = bearing(from: cumulative[i - 1], to: cumulative[i]), let out = bearing(from: cumulative[i], to: cumulative[i + 1]),
               side * Self.turn(from: into, to: out) > 5 { count += 1 }
        }
        return count
    }

    /// Signed turn from one bearing to another, (-180, 180], positive = right. Also the way
    /// from one longitude to another, which is short where they meet at 180 degrees.
    static func turn(from incoming: Double, to outgoing: Double) -> Double {
        var d = (outgoing - incoming).truncatingRemainder(dividingBy: 360)
        if d <= -180 { d += 360 }
        if d > 180 { d -= 360 }
        return d
    }

    private static func metresPerDegree(at latitude: Double) -> SIMD2<Double> {
        SIMD2(cos(latitude * .pi / 180) * 111_320, 110_574)
    }

    private static func length(_ v: SIMD2<Double>) -> Double { (v.x * v.x + v.y * v.y).squareRoot() }
}
