import Foundation

/// How the map is held over the rider: near in slow streets and before a turn, further
/// away and looking ahead at speed.
public struct FollowCamera: Sendable, Equatable {
    static let near = 700.0
    static let slow = 30 / 3.6
    static let fast = 80 / 3.6
    static let turnMetres = 250.0
    /// How many steps the rider can move it closer or further than the speed calls for.
    public static let biasLimit = 2
    private static let step = 1.5

    /// Metres from the ground.
    public private(set) var distance = FollowCamera.near
    /// Degrees from straight down.
    public private(set) var pitch = 0.0
    /// How far in front of the rider the map is centred.
    public private(set) var aheadMetres = 0.0
    /// The rider's own steps: closer is negative. They hold at every speed.
    public private(set) var bias = 0

    public init(bias: Int = 0) {
        nudge(by: bias)
    }

    /// Shows with the next camera move, not only after some more positions. False when it is already as far as it goes.
    @discardableResult
    public mutating func nudge(by steps: Int) -> Bool {
        let limit = Self.biasLimit
        // Bounded first, so that no number of steps overflows.
        let next = min(max(bias + min(max(steps, -2 * limit), 2 * limit), -limit), limit)
        guard next != bias else { return false }
        let change = pow(Self.step, Double(next - bias))
        distance *= change
        aheadMetres *= change
        bias = next
        return true
    }

    /// A step towards what this speed calls for; small ones, so the map never jumps.
    public mutating func update(speed: Double, metresToTurn: Double?) {
        guard speed.isFinite else { return }
        let share = min(max((speed - Self.slow) / (Self.fast - Self.slow), 0), 1.4)
        let nearTurn = metresToTurn.map { $0 <= Self.turnMetres } ?? false
        let wanted = (nearTurn ? Self.near : Self.near + 1_300 * share) * pow(Self.step, Double(bias))
        distance += (wanted - distance) * 0.3
        pitch += ((nearTurn ? 0 : 45 * min(share, 1)) - pitch) * 0.3
        aheadMetres = distance * (0.06 + 0.06 * min(share, 1))
    }
}
