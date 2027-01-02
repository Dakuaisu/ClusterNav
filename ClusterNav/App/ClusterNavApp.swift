import SwiftUI
import UIKit

enum RideTheme {
    static let cobalt = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 0.37, green: 0.58, blue: 0.92, alpha: 1)
            : UIColor(red: 0.16, green: 0.32, blue: 0.65, alpha: 1)
    })
    /// Text on cobalt.
    static let onCobalt = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .black : .white })
    /// System orange is too pale for text on a light background.
    static let warning = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? .systemOrange : UIColor(red: 0.69, green: 0.32, blue: 0.0, alpha: 1)
    })
    static let good = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? .systemGreen : UIColor(red: 0.08, green: 0.45, blue: 0.20, alpha: 1)
    })
    /// Dark enough for white text.
    static let red = Color(red: 0.78, green: 0.13, blue: 0.16)
    /// Behind white text on glass, whatever the map below looks like.
    static let overMap = Color.black.opacity(0.64)
    /// App-owned controls: while parked, and while riding with gloves on.
    static let parkedTarget: CGFloat = 44
    static let ridingTarget: CGFloat = 60
    /// Translucent card on a glass panel or the app backdrop.
    static let card = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(white: 1, alpha: 0.08) : UIColor(white: 1, alpha: 0.62)
    })
    static let motion = Animation.spring(response: 0.42, dampingFraction: 0.86)
}

@main
enum ClusterNavMain {
    @MainActor
    static func main() {
        // After a restart iOS can start the app for its Live Activity before the phone was ever unlocked. Settings and
        // files can't be read yet; an app that went on would take them for empty and later save over them.
        // The same holds when iOS starts the app for a finished download. The download waits with the system until the app
        // runs again and asks for it.
        guard StorageLocation.isReadable() else { exit(0) }
        ClusterNavApp.main()
    }
}

/// Makes the model, and with it the map, once UIKit runs. SwiftUI makes the `App` before that, and Nightbeam, a fork of
/// this app, traced crashes on touching the map to one made so early. iOS comes through here without a window too.
@MainActor
final class LaunchDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        _ = AppModel.shared
        RideActions.blockRoad = { AppModel.shared.blockRoadFromLockScreen() }
        RideActions.skipStop = { AppModel.shared.skipFromLockScreen(stop: $0) }
        return true
    }

    /// Offline maps have finished downloading while the app wasn't running, or wasn't in front.
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        // UIKit gives it on the main thread and takes the call there.
        nonisolated(unsafe) let done = completionHandler
        AppModel.shared.packs.transferEvents(for: identifier) { done() }
    }
}

/// Leaves the model to `LaunchDelegate`.
struct ClusterNavApp: App {
    @UIApplicationDelegateAdaptor(LaunchDelegate.self) private var launch

    var body: some Scene {
        WindowGroup { MainView() }
    }
}

private struct MainView: View {
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        RootView(onboarding: model.needsOnboarding)
            .environment(model)
            .background {
                HandlebarKeys(handlebar: model.handlebar, isListening: model.handlebar.wantsKeys)
                    .frame(width: 0, height: 0).accessibilityHidden(true)
            }
            .onOpenURL { model.handleOpenURL($0) }
            // Also at the start: an app can already be active when it is first drawn.
            .onChange(of: scenePhase, initial: true) { _, phase in
                if phase == .background, model.mode == .simulation, model.isRiding { SimulatedRideTime.begin() }
                model.vault.sceneChanged(active: phase == .active, background: phase == .background)
                guard phase == .active else { return }
                SimulatedRideTime.end()
                // Safety first: overdue freshness/clear deadlines are processed before anything new is shown.
                model.foregroundSafetyCheck()
                model.checkShareInbox()
            }
    }
}

/// A simulated ride has no GPS to keep the app running behind the Lock Screen. iOS allows about half
/// a minute there, enough to see the Live Activity count down.
@MainActor
private enum SimulatedRideTime {
    private static var task = UIBackgroundTaskIdentifier.invalid

    static func begin() {
        guard task == .invalid else { return }
        task = UIApplication.shared.beginBackgroundTask(withName: "Simulated ride") { end() }
    }

    static func end() {
        guard task != .invalid else { return }
        UIApplication.shared.endBackgroundTask(task)
        task = .invalid
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var shortcutHandoff = SavedPlaceShortcutHandoff.shared
    @State private var shortcutMessage: String?
    @State private var onboarding: Bool
    /// The introduction has gone. Until then nothing else is shown, or it would take its place.
    @State private var introduced: Bool

    init(onboarding: Bool) {
        _onboarding = State(initialValue: onboarding)
        _introduced = State(initialValue: !onboarding)
    }

    var body: some View {
        tabsWithFeedback
        .sheet(item: openSheet, onDismiss: { model.groupSheetClosed() }) { sheet in
            switch sheet {
            case .destination(let pending): DestinationConfirmation(pending: pending).interactiveDismissDisabled()
            case .group: GroupSheet()
            }
        }
        .alert("Ride shortcut", isPresented: shortcutMessageBinding) {
            Button("OK") { shortcutMessage = nil }
        } message: {
            Text(shortcutMessage ?? "")
        }
        .fullScreenCover(isPresented: $onboarding, onDismiss: {
            introduced = true
            consumeShortcutsIfActive()
        }) {
            OnboardingView {
                onboarding = false
                model.finishOnboarding()
            }
        }
        .fullScreenCover(isPresented: Binding(get: { model.crashWatch.incident != nil }, set: { _ in })) {
            CrashAlertView().environment(model)
        }
        .task {
            consumeShortcutsIfActive()
            updateIdleTimer()
        }
        .onChange(of: scenePhase) { _, _ in
            consumeShortcutsIfActive()
            updateIdleTimer()
        }
        .onChange(of: model.stage) { _, _ in updateIdleTimer() }
        .onChange(of: model.crashWatch.incident?.id) { _, _ in updateIdleTimer() }
        .onChange(of: model.navigationState) { _, _ in updateIdleTimer() }
        .onChange(of: model.guidance?.state) { _, _ in updateIdleTimer() }
        .onChange(of: model.viewingVaultDocument) { _, _ in updateIdleTimer() }
        .onChange(of: shortcutHandoff.pending) { _, _ in consumeShortcutsIfActive() }
        .onChange(of: shortcutHandoff.favourite) { _, _ in consumeShortcutsIfActive() }
        .onChange(of: shortcutHandoff.ride) { _, _ in consumeShortcutsIfActive() }
        .onChange(of: model.spokenPlaces, initial: true) { _, _ in SavedPlaceAppShortcuts.updateAppShortcutParameters() }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .tint(RideTheme.cobalt)
    }

    private var tabs: some View {
        @Bindable var model = model
        let due = model.garage.dueCount(now: model.clock.wallNow)
        return TabView(selection: $model.selectedTab) {
            RideView()
                .tabItem { Label("Ride", systemImage: "location.north.line.fill") }
                .tag(AppModel.Tab.ride)
            BikeView()
                .returnsToRide()
                .tabItem {
                    Label("Bike", systemImage: "antenna.radiowaves.left.and.right")
                        .accessibilityLabel(due == 0 ? "Bike" : "Bike, \(due) service item\(due == 1 ? "" : "s") due or coming up")
                }
                .badge(due)
                .tag(AppModel.Tab.bike)
            NavigationStack { RideHistoryView() }
                .parkedTask("Pull over to look at your rides") { model.selectedTab = .ride }
                .returnsToRide()
                .tabItem { Label("History", systemImage: "clock.arrow.circlepath") }
                .tag(AppModel.Tab.history)
        }
    }

    private var tabsWithFeedback: some View {
        tabs.sensoryFeedback(.success, trigger: arrivalFeedbackState, condition: shouldNotifyArrival)
    }

    private var shortcutMessageBinding: Binding<Bool> {
        Binding(get: { shortcutMessage != nil }, set: { if !$0 { shortcutMessage = nil } })
    }

    private enum ArrivalFeedbackState: Equatable {
        case other, riding, atStop, arrived
    }

    private func shouldNotifyArrival(_ old: ArrivalFeedbackState, _ new: ArrivalFeedbackState) -> Bool {
        scenePhase == .active && old == .riding && (new == .arrived || new == .atStop)
    }

    private var arrivalFeedbackState: ArrivalFeedbackState {
        switch model.stage {
        case .navigating:
            model.navigationState == .arrived || model.guidance?.state == .arrived ? .arrived : .riding
        case .atStop:
            .atStop
        default:
            .other
        }
    }

    private func updateIdleTimer() {
        let navigating: Bool
        if case .navigating = model.stage {
            navigating = model.navigationState != .arrived && model.guidance?.state != .arrived
        } else if model.stage == .freeRide {
            navigating = true
        } else {
            navigating = false
        }
        UIApplication.shared.isIdleTimerDisabled = scenePhase == .active && (navigating || model.viewingVaultDocument || model.crashWatch.incident != nil)
    }

    private func consumeShortcutsIfActive() {
        if let message = shortcutHandoff.consumeIfActive(scenePhase == .active && introduced, model: model).last {
            shortcutMessage = message
        }
    }

    private enum Sheet: Identifiable {
        case destination(AppModel.PendingDestination), group

        var id: String {
            switch self {
            case .destination(let pending): "\(pending.coordinate.latitude),\(pending.coordinate.longitude)"
            case .group: "group"
            }
        }
    }

    /// Shown from any tab: long-press on the map, search, favourites and pasted
    /// coordinates all lead to the same confirmation. Two sheets can't be up at once, so an
    /// invitation that is opened meanwhile comes first, and the destination again afterwards.
    private var openSheet: Binding<Sheet?> {
        Binding(
            get: {
                guard introduced else { return nil }
                if model.showingGroup { return .group }
                if case .confirming(let pending) = model.stage { return .destination(pending) }
                return nil
            },
            set: {
                guard $0 == nil else { return }
                if model.showingGroup { model.showingGroup = false }
                // Also called once the sheet has closed by itself, when a failed request must stay to be read.
                else if case .confirming = model.stage { model.cancelDestination() }
            }
        )
    }
}
