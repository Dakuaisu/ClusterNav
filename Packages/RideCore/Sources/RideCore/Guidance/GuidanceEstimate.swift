import Foundation

/// The next turn while there is no GPS, assuming the rider is still on the route at about
/// the speed they had. For the phone's screen only: it is a guess, and never says "now".
public struct GuidanceEstimate: Sendable, Equatable {
    /// `distanceMetres` is rounded, and meaningless when `isNear`.
    public var step: GuidanceStep
    /// Close enough that the guess can't say how close.
    public var isNear: Bool

    public init(step: GuidanceStep, isNear: Bool) {
        self.step = step
        self.isNear = isNear
    }

    static let startsAfter = 5.0
    static let limit = 60.0
    /// A long tunnel with nothing to do in it.
    static let limitWithoutTurns = 180.0
    static let clearRoadMetres = 1_000.0
    static let minimumSpeed = 3.0

    /// Traffic can slow down unseen, so the doubt grows with the distance guessed.
    static func doubt(afterMetres travelled: Double) -> Double { max(100, travelled * 0.3) }

    static func rounded(_ metres: Double) -> Int {
        let unit = metres < 1_000 ? 100.0 : 500
        return Int(max((metres / unit).rounded(), 1) * unit)
    }

    /// "About 300 metres to the turn: turn left. ..." for one early spoken warning.
    public var spokenWarning: String {
        let what = VoicePromptPlanner.phrase(step, roads: false)
        return isNear ? "No GPS. Watch for your next turn: \(what)."
            : "No GPS. In about \(VoicePromptPlanner.spoken(step.distanceMetres)), \(what). Watch for it."
    }
}

extension GuidanceEngine {
    /// Nil when a guess would be worth nothing: standing still, off the route, too long ago,
    /// or past the point where the rider had to turn.
    public func estimate(at instant: MonotonicInstant, speed: Double) -> GuidanceEstimate? {
        guard let since = onRouteSince, speed.isFinite, speed >= GuidanceEstimate.minimumSpeed else { return nil }
        let elapsed = instant.duration(since: since).seconds
        guard elapsed >= GuidanceEstimate.startsAfter, elapsed <= GuidanceEstimate.limitWithoutTurns else { return nil }
        guard let index = maneuvers.firstIndex(where: { $0.maneuver != .straight && $0.along > progressMetres + 1 }) else { return nil }
        let next = maneuvers[index]
        guard next.maneuver != .unsupported, next.countdownAlong > progressMetres else { return nil }
        let travelled = min(speed, 40) * elapsed
        let gap = next.countdownAlong - progressMetres - travelled
        let doubt = GuidanceEstimate.doubt(afterMetres: travelled)
        guard gap > -doubt, elapsed <= GuidanceEstimate.limit || gap >= GuidanceEstimate.clearRoadMetres else { return nil }
        let step = GuidanceStep(maneuver: next.maneuver, roundaboutExit: next.exitNumber,
                                roundaboutDirection: next.roundaboutDirection,
                                distanceMetres: GuidanceEstimate.rounded(max(gap, 0)), roadText: next.road, sequence: index)
        return GuidanceEstimate(step: step, isNear: gap <= doubt)
    }
}
