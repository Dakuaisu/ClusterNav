import Foundation

/// A bend in the road itself that would need a heavy lean at the rider's speed. Taken from the
/// map's line only: it knows nothing of gravel, camber or bends the map leaves out.
public struct SharpBend: Sendable, Equatable {
    public let isLeft: Bool
    public let isHairpin: Bool
    public let distanceMetres: Int
    /// Needs so much lean that it is worth saying aloud.
    public let isHeavy: Bool
    /// Where it is on the route, which tells one bend from the next.
    public let along: Double

    public init(isLeft: Bool, isHairpin: Bool, distanceMetres: Int, isHeavy: Bool, along: Double) {
        self.isLeft = isLeft
        self.isHairpin = isHairpin
        self.distanceMetres = distanceMetres
        self.isHeavy = isHeavy
        self.along = along
    }
}

struct RoadBend: Equatable {
    let along: Double
    let radius: Double
    /// Degrees through the whole bend, positive to the right.
    let turn: Double

    /// Sideways pull that calls for a lean of about 17 degrees.
    static let comfortable = 0.3 * 9.81
    static let heavy = 0.5 * 9.81
    static let gentleBraking = 2.0
    static let reactionSeconds = 2.0
    static let leastSpeed = 30 / 3.6

    var comfortableSpeed: Double { (Self.comfortable * radius).squareRoot() }
    func isHeavy(at speed: Double) -> Bool { speed * speed / radius >= Self.heavy }

    /// How far before the bend to speak up, or nil when this speed suits it.
    func warningMetres(at speed: Double) -> Double? {
        guard speed >= Self.leastSpeed, speed > comfortableSpeed else { return nil }
        return speed * Self.reactionSeconds + (speed * speed - comfortableSpeed * comfortableSpeed) / (2 * Self.gentleBraking)
    }

    static let tightestWorthKeeping = 90.0
    private static let step = 5.0
    private static let steps = 4
    private static let arm = step * Double(steps)
    private static let junctionMetres = 40.0
    private static let bendMetres = 8.0

    /// Bends tight enough to matter at any legal speed, apart from the turns guidance announces. A roundabout
    /// is one from where the rider enters it.
    static func all(on line: RoutePolyline, junctions: [ClosedRange<Double>]) -> [RoadBend] {
        var found: [RoadBend] = []
        var run: (first: Double, tightest: Double, turn: Double)?
        func close(at end: Double) {
            defer { run = nil }
            guard let run, !junctions.contains(where: { $0.lowerBound < end + junctionMetres && run.first - junctionMetres < $0.upperBound }) else { return }
            let side = run.turn > 0 ? 1.0 : -1
            // A misplaced point swings out and back, leaving the road's direction as it was. So do the two
            // bends of an S, but those take some metres each and lead to another place.
            var turn = side * line.turn(from: run.first - 30, to: end + 30)
            let own = line.turning(from: run.first - 5, to: end + 5, side: side)
            if own.spread >= bendMetres, !line.isBackOnCourse(from: run.first - 35, to: end + 35) { turn = max(turn, own.degrees) }
            guard turn >= 45 else { return }
            found.append(RoadBend(along: run.first, radius: run.tightest, turn: side * turn))
        }
        let places = line.positions(every: step)
        for i in stride(from: steps, through: places.count - 1 - steps, by: 1) {
            let at = Double(i) * step
            var turn = 0.0
            if let into = RoutePolyline.bearing(from: places[i - steps], to: places[i]),
               let out = RoutePolyline.bearing(from: places[i], to: places[i + steps]) { turn = RoutePolyline.turn(from: into, to: out) }
            let radius = abs(turn) > 1 ? arm / (abs(turn) * .pi / 180) : .infinity
            guard radius <= tightestWorthKeeping else {
                if run != nil { close(at: at - step) }
                continue
            }
            if let current = run, current.turn * turn < 0 { close(at: at - step) }
            run = (run?.first ?? at, min(run?.tightest ?? radius, radius), turn)
        }
        if run != nil { close(at: line.length - arm) }
        return found
    }
}

extension GuidanceEngine {
    /// The next sharp bend, once the rider is close enough to it to slow down gently. One that
    /// needs a heavy lean comes before an easier one on the way to it.
    public func sharpBend(speed: Double) -> SharpBend? {
        guard onRouteSince != nil, speed.isFinite else { return nil }
        let close = bends.filter { bend in
            bend.along > progressMetres && bend.warningMetres(at: speed).map { bend.along - progressMetres <= $0 } ?? false
        }
        guard let bend = close.first(where: { $0.isHeavy(at: speed) }) ?? close.first else { return nil }
        return SharpBend(isLeft: bend.turn < 0, isHairpin: abs(bend.turn) >= 120 && bend.radius <= 30,
                         distanceMetres: Int((bend.along - progressMetres).rounded()), isHeavy: bend.isHeavy(at: speed), along: bend.along)
    }
}

extension RoutePolyline {
    /// Change of direction between the stretches of `arm` metres before and after a place.
    func turn(at along: Double, arm: Double) -> Double? {
        guard let into = bearing(from: along - arm, to: along), let out = bearing(from: along, to: along + arm) else { return nil }
        return Self.turn(from: into, to: out)
    }

    func turn(from start: Double, to end: Double, by piece: Double = 15) -> Double {
        // Summed in small pieces: a hairpin can turn by more than half a circle.
        var total = 0.0, last = bearing(from: start, to: start + piece)
        for at in stride(from: start + piece, to: end, by: piece) {
            guard let next = bearing(from: at, to: at + piece) else { continue }
            if let last { total += Self.turn(from: last, to: next) }
            last = next
        }
        return total
    }
}
