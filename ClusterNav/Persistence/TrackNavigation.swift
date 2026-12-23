import RideCore

struct TrackNavigation: Codable, Equatable, Sendable {
    var state: String
    var sequence: Int?
    var generation: UInt64
    var maneuver: String?
    var stepMetres: Int?
    var roundaboutExit: Int?
    var roundaboutDirection: String?
    var roundaboutAngleDegrees: Double?
    var roundaboutPhase: String?
    var remainingMetres: Int?
    var remainingSeconds: Int?
    var dashboardIntent: String
    var clearReason: String?
    var dashboardIcon: Int?
    var dashboardExit: Int?
    var delivery: String
    var linkReady: Bool

    static func capture(_ snapshot: NavigationSnapshot, intent: DashboardIntent,
                        delivery: DashboardDelivery, linkReady: Bool) -> TrackNavigation? {
        guard let generation = UInt64(exactly: snapshot.generation.value) else { return nil }
        let step = snapshot.step
        let angle = step?.roundaboutAngleDegrees.flatMap { $0.isFinite ? $0 : nil }
        let phase = step?.roundaboutPhase.flatMap { ["entry", "exit"].contains($0) ? $0 : nil }
        let dashboardIntent: String
        let clearReason: String?
        let icon: Int?
        let exit: Int?
        switch intent {
        case .guidance(let fields, _):
            dashboardIntent = "guidance"
            clearReason = nil
            icon = Int(fields.icon)
            exit = fields.roundaboutExit
        case .display:
            // Icon numbers mean something only on a Bajaj dashboard.
            dashboardIntent = "guidance"
            clearReason = nil
            icon = nil
            exit = nil
        case .clear(let reason):
            dashboardIntent = "clear"
            clearReason = reasonName(reason)
            icon = nil
            exit = nil
        }
        return TrackNavigation(state: stateName(snapshot.state), sequence: nonnegative(step?.sequence),
                               generation: generation, maneuver: step?.maneuver.rawValue,
                               stepMetres: nonnegative(step?.distanceMetres),
                               roundaboutExit: nonnegative(step?.roundaboutExit),
                               roundaboutDirection: step?.roundaboutDirection?.rawValue,
                               roundaboutAngleDegrees: angle, roundaboutPhase: phase,
                               remainingMetres: nonnegative(snapshot.remainingMetres),
                               remainingSeconds: nonnegative(snapshot.remainingSeconds),
                               dashboardIntent: dashboardIntent, clearReason: clearReason,
                               dashboardIcon: icon, dashboardExit: exit,
                               delivery: deliveryName(delivery), linkReady: linkReady)
    }

    private static func nonnegative(_ value: Int?) -> Int? {
        value.flatMap { $0 >= 0 ? $0 : nil }
    }

    private static func stateName(_ state: NavigationState) -> String {
        switch state {
        case .idle: "idle"
        case .preview: "preview"
        case .active: "active"
        case .rerouting: "rerouting"
        case .noLocation: "noLocation"
        case .arrived: "arrived"
        case .stopped: "stopped"
        case .failed: "failed"
        }
    }

    private static func reasonName(_ reason: ClearReason) -> String {
        switch reason {
        case .noSession: "noSession"
        case .notGuiding: "notGuiding"
        case .noStep: "noStep"
        case .unsupportedManeuver: "unsupportedManeuver"
        case .missingProgress: "missingProgress"
        case .stale: "stale"
        case .invalidValues: "invalidValues"
        }
    }

    private static func deliveryName(_ delivery: DashboardDelivery) -> String {
        switch delivery {
        case .linkDown: "linkDown"
        case .clearPending: "clearPending"
        case .clearTransportAcknowledged: "clearTransportAcknowledged"
        case .clearHandedOffWithoutResponse: "clearHandedOffWithoutResponse"
        case .guidanceSubmitted: "guidanceSubmitted"
        case .deliveryUncertain: "deliveryUncertain"
        }
    }
}
