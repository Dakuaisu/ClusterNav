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

    /// How far before the bend to speak up, or nil when this speed suits it.
    func warningMetres(at speed: Double) -> Double? {
        guard speed >= Self.leastSpeed, speed > comfortableSpeed else { return nil }
        return speed * Self.reactionSeconds + (speed * speed - comfortableSpeed * comfortableSpeed) / (2 * Self.gentleBraking)
    }

    static let tightestWorthKeeping = 90.0
    private static let step = 5.0
    private static let arm = 20.0
    private static let junctionMetres = 40.0

    /// Bends tight enough to matter at any legal speed, apart from the turns guidance announces.
    static func all(on line: RoutePolyline, junctions: [Double]) -> [RoadBend] {
        var found: [RoadBend] = []
        var run: (first: Double, tightest: Double, turn: Double)?
        func close(at end: Double) {
            defer { run = nil }
            guard let run, let whole = line.turn(from: run.first - 30, to: end + 30) else { return }
            let middle = (run.first + end) / 2
            // One misplaced point swings out and back, leaving the road's direction as it was.
            guard abs(whole) >= 45, whole * run.turn > 0,
                  !junctions.contains(where: { abs($0 - middle) < junctionMetres + (end - run.first) / 2 }) else { return }
            found.append(RoadBend(along: run.first, radius: run.tightest, turn: whole))
        }
        for at in stride(from: arm, through: line.length - arm, by: step) {
            let turn = line.turn(at: at, arm: arm) ?? 0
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
    /// The next sharp bend, once the rider is close enough to it to slow down gently.
    public func sharpBend(speed: Double) -> SharpBend? {
        guard onRouteSince != nil, speed.isFinite, let bend = bends.first(where: { $0.along > progressMetres }) else { return nil }
        let distance = bend.along - progressMetres
        guard let warning = bend.warningMetres(at: speed), distance <= warning else { return nil }
        return SharpBend(isLeft: bend.turn < 0, isHairpin: abs(bend.turn) >= 120 && bend.radius <= 30,
                         distanceMetres: Int(distance.rounded()), isHeavy: speed * speed / bend.radius >= RoadBend.heavy, along: bend.along)
    }
}

extension RoutePolyline {
    /// Change of direction between the stretches of `arm` metres before and after a place.
    func turn(at along: Double, arm: Double) -> Double? {
        guard let into = bearing(from: along - arm, to: along), let out = bearing(from: along, to: along + arm) else { return nil }
        return Self.turn(from: into, to: out)
    }

    func turn(from start: Double, to end: Double) -> Double? {
        // Summed in small pieces: a hairpin can turn by more than half a circle.
        var total = 0.0, last = bearing(from: start, to: start + 15)
        for at in stride(from: start + 15, to: end, by: 15) {
            guard let next = bearing(from: at, to: at + 15) else { continue }
            if let last { total += Self.turn(from: last, to: next) }
            last = next
        }
        return total
    }
}
