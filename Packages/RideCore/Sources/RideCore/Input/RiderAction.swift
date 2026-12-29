import Foundation

/// What a handlebar button can do. A call for help and the end of a ride are left out: a glove slips.
public enum RiderAction: String, Codable, CaseIterable, Sendable {
    case repeatInstruction, skipStop, roadBlocked, toggleVoice, recentreMap, zoomIn, zoomOut
    case tellGroupFuel, tellGroupWait, tellGroupPullOver, tellGroupGoOn, tellGroupAllGood

    public var note: GroupMessage.Note? {
        switch self {
        case .tellGroupFuel: .fuel
        case .tellGroupWait: .wait
        case .tellGroupPullOver: .pullOver
        case .tellGroupGoOn: .goOn
        case .tellGroupAllGood: .allGood
        case .repeatInstruction, .skipStop, .roadBlocked, .toggleVoice, .recentreMap, .zoomIn, .zoomOut: nil
        }
    }

    /// Whether holding the button goes on doing it.
    public var mayRepeat: Bool { self == .zoomIn || self == .zoomOut }

    /// For so long the same button does nothing more, as with the buttons on the screen: a glove taps twice.
    /// A zoom takes every tap; it stops at its limit by itself.
    public var guardTime: Duration {
        if mayRepeat { return .zero }
        return self == .skipStop || self == .roadBlocked || note != nil ? .seconds(5) : .milliseconds(1_500)
    }

    public var title: String {
        switch self {
        case .repeatInstruction: "Repeat the direction"
        case .skipStop: "Skip the next stop"
        case .roadBlocked: "Road blocked ahead"
        case .toggleVoice: "Spoken directions on or off"
        case .recentreMap: "Re-centre the map"
        case .zoomIn: "Zoom the map in"
        case .zoomOut: "Zoom the map out"
        case .tellGroupFuel: "Tell the group: stopping for fuel"
        case .tellGroupWait: "Tell the group: wait for me"
        case .tellGroupPullOver: "Tell the group: pulling over"
        case .tellGroupGoOn: "Tell the group: go on without me"
        case .tellGroupAllGood: "Tell the group: all good"
        }
    }
}
