/// How the map is held over the rider: near in slow streets and before a turn, further
/// away and looking ahead at speed.
public struct FollowCamera: Sendable, Equatable {
    static let near = 700.0
    static let slow = 30 / 3.6
    static let fast = 80 / 3.6
    static let turnMetres = 250.0

    /// Metres from the ground.
    public private(set) var distance = FollowCamera.near
    /// Degrees from straight down.
    public private(set) var pitch = 0.0
    /// How far in front of the rider the map is centred.
    public private(set) var aheadMetres = 0.0

    public init() {}

    /// A step towards what this speed calls for; small ones, so the map never jumps.
    public mutating func update(speed: Double, metresToTurn: Double?) {
        guard speed.isFinite else { return }
        let share = min(max((speed - Self.slow) / (Self.fast - Self.slow), 0), 1.4)
        let nearTurn = metresToTurn.map { $0 <= Self.turnMetres } ?? false
        let wanted = nearTurn ? Self.near : Self.near + 1_300 * share
        distance += (wanted - distance) * 0.3
        pitch += ((nearTurn ? 0 : 45 * min(share, 1)) - pitch) * 0.3
        aheadMetres = distance * (0.06 + 0.06 * min(share, 1))
    }
}
