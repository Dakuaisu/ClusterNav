import AppIntents
import Observation
import RideCore

@MainActor
@Observable
final class SavedPlaceShortcutHandoff {
    static let shared = SavedPlaceShortcutHandoff()

    private(set) var pending: [AppModel.Shortcut] = []

    func enqueue(_ shortcut: AppModel.Shortcut) {
        pending.append(shortcut)
    }

    /// The latest favourite asked for; like the others it waits until the app is in front.
    private(set) var favourite: UUID?

    func enqueue(favourite id: UUID) { favourite = id }

    /// A ride asked for by voice.
    enum Ride: Equatable {
        case home, favourite(UUID), place(Favourite), free
    }
    private(set) var ride: Ride?

    func enqueue(ride: Ride) { self.ride = ride }

    func takeNext() -> AppModel.Shortcut? {
        guard !pending.isEmpty else { return nil }
        return pending.removeFirst()
    }

    func consumeIfActive(_ active: Bool, model: AppModel) -> [String] {
        guard active, !pending.isEmpty || favourite != nil || ride != nil else { return [] }
        model.foregroundSafetyCheck()
        var messages: [String] = []
        while let shortcut = takeNext() {
            if let message = model.previewSavedPlace(shortcut) {
                messages.append(message)
            }
        }
        if let id = favourite {
            favourite = nil
            if let message = model.previewFavourite(id) { messages.append(message) }
        }
        if let ride {
            self.ride = nil
            if let message = model.rideByVoice(ride) { messages.append(message) }
        }
        return messages
    }
}

struct PreviewHomeIntent: AppIntent {
    static let title: LocalizedStringResource = "Preview route home"
    static let description = IntentDescription("Open a route preview to your saved Home. Starting the ride requires a separate tap.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(.home)
        return .result()
    }
}

struct PreviewWorkIntent: AppIntent {
    static let title: LocalizedStringResource = "Preview route to work"
    static let description = IntentDescription("Open a route preview to your saved Work. Starting the ride requires a separate tap.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(.work)
        return .result()
    }
}

/// iOS takes at most ten of these. The previews and the parked bike have none, but stay
/// available as actions in the Shortcuts app.
struct SavedPlaceAppShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: RideHomeIntent(), phrases: [
            "Ride home in \(.applicationName)",
            "Take me home in \(.applicationName)",
            "Take me home with \(.applicationName)"
        ], shortTitle: "Ride home", systemImageName: "house.fill")
        AppShortcut(intent: RideToFavouriteIntent(), phrases: [
            "Ride to \(\.$favourite) in \(.applicationName)",
            "Navigate to \(\.$favourite) in \(.applicationName)",
            "Take me to \(\.$favourite) in \(.applicationName)",
            "Ride to a favourite in \(.applicationName)"
        ], shortTitle: "Ride to a favourite", systemImageName: "star.fill")
        AppShortcut(intent: RideToPlaceIntent(), phrases: [
            "Ride somewhere in \(.applicationName)",
            "Find a place in \(.applicationName)",
            "Navigate with \(.applicationName)"
        ], shortTitle: "Ride somewhere", systemImageName: "magnifyingglass")
        AppShortcut(intent: StartFreeRideIntent(), phrases: [
            "Just ride in \(.applicationName)",
            "Start a free ride in \(.applicationName)"
        ], shortTitle: "Just ride", systemImageName: "road.lanes")
        AppShortcut(intent: ReportBlockedRoadIntent(), phrases: [
            "Road blocked in \(.applicationName)",
            "Detour ahead in \(.applicationName)",
            "The road is blocked in \(.applicationName)"
        ], shortTitle: "Road blocked", systemImageName: "nosign")
        AppShortcut(intent: FindFuelIntent(), phrases: [
            "Find fuel in \(.applicationName)",
            "Find petrol in \(.applicationName)"
        ], shortTitle: "Find fuel", systemImageName: "fuelpump.fill")
        AppShortcut(intent: EndRideIntent(), phrases: [
            "End ride in \(.applicationName)",
            "End my ride in \(.applicationName)",
            "Stop navigation in \(.applicationName)"
        ], shortTitle: "End ride", systemImageName: "stop.fill")
        AppShortcut(intent: RideStatusIntent(), phrases: [
            "How far is left in \(.applicationName)",
            "Ride status in \(.applicationName)"
        ], shortTitle: "Ride status", systemImageName: "gauge.with.dots.needle.67percent")
        AppShortcut(intent: SkipStopIntent(), phrases: [
            "Skip the next stop in \(.applicationName)"
        ], shortTitle: "Skip the next stop", systemImageName: "forward.end.fill")
        AppShortcut(intent: TellGroupIntent(), phrases: [
            "Tell my group \(\.$message) in \(.applicationName)",
            "Message my group in \(.applicationName)"
        ], shortTitle: "Tell my group", systemImageName: "person.2.wave.2.fill")
    }
}
