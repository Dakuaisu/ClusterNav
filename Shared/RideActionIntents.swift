import AppIntents

/// Buttons on the Lock Screen and in the Dynamic Island. iOS runs them in the app, and on a
/// locked phone only once it has been unlocked.
@MainActor
enum RideActions {
    /// Set by the app; the widget extension only draws the buttons.
    static var blockRoad: (() -> Void)?
    static var skipStop: ((String) -> Void)?
}

struct BlockRoadButtonIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Road blocked"
    static let isDiscoverable = false

    @MainActor
    func perform() async throws -> some IntentResult {
        RideActions.blockRoad?()
        return .result()
    }
}

struct SkipStopButtonIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Skip this stop"
    static let isDiscoverable = false

    @Parameter(title: "Stop") var stop: String

    init() {}
    init(stop: String) { self.stop = stop }

    @MainActor
    func perform() async throws -> some IntentResult {
        RideActions.skipStop?(stop)
        return .result()
    }
}
