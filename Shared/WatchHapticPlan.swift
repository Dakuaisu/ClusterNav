import Foundation

enum WatchHaptic: Equatable, Sendable {
    case leftTurn, rightTurn, maneuver, notification, failure, success, crash
}

extension WatchSnapshot {
    func crashHapticIsCurrent(_ incident: UUID, navigationActive: Bool, expectedSession: UUID,
                              currentSession: UUID?, expectedRide: UUID?, at now: Date) -> Bool {
        navigationActive && currentSession == expectedSession && scope?.session == expectedRide
            && WatchTiming.isFresh(capturedAt, at: now) && crash?.id == incident
    }
}

struct WatchHapticPulse: Equatable, Sendable {
    let haptic: WatchHaptic
    let delay: Duration
}

struct WatchCrashHapticState: Sendable {
    private var recent: [UUID] = []

    mutating func begin(_ incident: UUID) -> Bool {
        guard !recent.contains(incident) else { return false }
        recent.append(incident)
        if recent.count > 32 { recent.removeFirst() }
        return true
    }
}

extension WatchHaptic {
    var pulses: [WatchHapticPulse] {
        if self == .crash {
            return [.init(haptic: .failure, delay: .zero), .init(haptic: .failure, delay: .seconds(1))]
        }
        return [.init(haptic: self, delay: .zero)]
    }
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
        case .crash: .crash
        case .arrival: .success
        case .weather, .distance, .stopped: nil
        }
    }
}
