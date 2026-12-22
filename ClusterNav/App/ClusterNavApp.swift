import SwiftUI
import UIKit

enum RideTheme {
    static let cobalt = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 0.37, green: 0.58, blue: 0.92, alpha: 1)
            : UIColor(red: 0.16, green: 0.32, blue: 0.65, alpha: 1)
    })
    /// Translucent card on a glass panel or the app backdrop.
    static let card = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(white: 1, alpha: 0.08) : UIColor(white: 1, alpha: 0.62)
    })
    static let motion = Animation.spring(response: 0.42, dampingFraction: 0.86)
}

@main
struct ClusterNavApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .onOpenURL { model.handleOpenURL($0) }
        }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active else { return }
            // Safety first: overdue freshness/clear deadlines are processed before anything new is shown.
            model.foregroundSafetyCheck()
            model.checkShareInbox()
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var shortcutHandoff = SavedPlaceShortcutHandoff.shared
    @State private var shortcutMessage: String?

    var body: some View {
        @Bindable var model = model
        TabView(selection: $model.selectedTab) {
            RideView()
                .tabItem { Label("Ride", systemImage: "location.north.line.fill") }
                .tag(AppModel.Tab.ride)
            MapTabView()
                .tabItem { Label("Map", systemImage: "map") }
                .tag(AppModel.Tab.map)
            BikeView()
                .tabItem { Label("Bike", systemImage: "antenna.radiowaves.left.and.right") }
                .tag(AppModel.Tab.bike)
            NavigationStack { RideHistoryView() }
                .tabItem { Label("History", systemImage: "clock.arrow.circlepath") }
                .tag(AppModel.Tab.history)
            if model.diagnosticsTabEnabled {
                DiagnosticsView()
                    .tabItem { Label("Diagnostics", systemImage: "wrench.and.screwdriver") }
                    .tag(AppModel.Tab.diagnostics)
            }
        }
        .sheet(item: confirmationBinding) { pending in
            DestinationConfirmation(pending: pending.value)
                .interactiveDismissDisabled()
        }
        .alert("Route preview", isPresented: Binding(
            get: { shortcutMessage != nil },
            set: { if !$0 { shortcutMessage = nil } }
        )) {
            Button("OK") { shortcutMessage = nil }
        } message: {
            Text(shortcutMessage ?? "")
        }
        .task { consumeShortcutsIfActive() }
        .onChange(of: scenePhase) { _, _ in consumeShortcutsIfActive() }
        .onChange(of: shortcutHandoff.pending) { _, _ in consumeShortcutsIfActive() }
    }

    private func consumeShortcutsIfActive() {
        if let message = shortcutHandoff.consumeIfActive(scenePhase == .active, model: model).last {
            shortcutMessage = message
        }
    }

    private struct Identified: Identifiable {
        let value: AppModel.PendingDestination
        var id: String { "\(value.coordinate.latitude),\(value.coordinate.longitude)" }
    }

    /// Shown from any tab: long-press on the Map tab, search, favourites and pasted
    /// coordinates all lead to the same confirmation.
    private var confirmationBinding: Binding<Identified?> {
        Binding(
            get: {
                if case .confirming(let pending) = model.stage { return Identified(value: pending) }
                return nil
            },
            set: { if $0 == nil { model.cancelDestination() } }
        )
    }
}
