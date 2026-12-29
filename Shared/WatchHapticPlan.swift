enum WatchHaptic: Equatable, Sendable {
    case leftTurn, rightTurn, maneuver, notification, failure, success
}

extension WatchCue {
    func haptic(navigationActive: Bool) -> WatchHaptic? {
        guard navigationActive else { return nil }
        return switch self {
        case .left: .leftTurn
        case .right: .rightTurn
        case .maneuver: .maneuver
        case .sharpBend: .notification
        case .groupSOS: .failure
        case .arrival: .success
        case .weather, .crash, .distance, .stopped: nil
        }
    }
}
