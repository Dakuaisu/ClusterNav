import RideCore
import SwiftUI

/// What the buttons of a remote or a dashboard do. While it is open each press is named, so a rider can find out which
/// key a button sends.
struct HandlebarButtonsView: View {
    @Environment(AppModel.self) private var model

    private var handlebar: HandlebarCoordinator { model.handlebar }
    private var dashboardHasButtons: Bool { model.bike.profile.reportsButtons }

    var body: some View {
        @Bindable var handlebar = model.handlebar
        List {
            Group {
                Section {
                    LabeledContent("Last button", value: lastButton)
                        .accessibilityIdentifier("lastHandlebarButton")
                    if let input = handlebar.lastSeen?.input {
                        picker("It does", for: input.button, input.press)
                            .accessibilityIdentifier("lastHandlebarActionPicker")
                    }
                } footer: {
                    Text("Press a button on the remote or the dashboard to see what it sends, then choose what it does. Ride actions are off while this screen is open.")
                }
                Section {
                    ForEach(handlebar.bindings.triggers(dashboard: dashboardHasButtons), id: \.self) { trigger in
                        picker(trigger.button.name + (trigger.press == .long ? ", long press" : ""), for: trigger.button, trigger.press)
                            .accessibilityIdentifier("handlebarAction-\(trigger.button.rawValue)-\(trigger.press.rawValue)")
                    }
                } header: {
                    Text("Buttons")
                } footer: {
                    Text("Road blocked and messages to the group start on long presses, or on keys that remotes send for a long press. Need help and End ride can't be put on a button.")
                }
                if model.bike.rememberedBikeID != nil, dashboardHasButtons {
                    Section {
                        Toggle("Use the dashboard's buttons", isOn: $handlebar.usesDashboardButtons)
                            .accessibilityIdentifier("dashboardButtonsToggle")
                    } footer: {
                        Text(model.bike.profile.id == .openHUD
                             ? "Experimental: nobody has run such a display on a board yet. It tells a short press from a long one by itself."
                             : "Experimental: never tried on a bike. A short press acts about half a second after you let go, because the dashboard doesn't say when a button is released.")
                    }
                }
                Section {
                    Button("Back to the standard buttons") { handlebar.bindings = HandlebarBindings() }
                        .disabled(handlebar.bindings.isStandard)
                        .accessibilityIdentifier("handlebarResetButton")
                } footer: {
                    Text("A remote that works as a Bluetooth keyboard is paired in the iPhone's Settings, under Bluetooth. iOS passes its keys to ClusterNav only while the app is open on the screen and the phone is unlocked. With the phone locked or another app in front, nothing arrives. Buttons do something only during a ride. With spoken directions off there is no spoken answer.")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Handlebar buttons")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { handlebar.isLearning = true }
        .onDisappear { handlebar.isLearning = false }
    }

    private var lastButton: String {
        guard let seen = handlebar.lastSeen else { return "None yet" }
        return [seen.input.button.name, seen.input.press == .long ? "long press" : "short press", seen.at.formatted(date: .omitted, time: .standard)]
            .joined(separator: " · ")
    }

    private func picker(_ title: String, for button: HandlebarButton, _ press: HandlebarPress) -> some View {
        Picker(title, selection: Binding(get: { handlebar.bindings.action(for: button, press) },
                                         set: { handlebar.bindings.set($0, for: button, press) })) {
            Text("Nothing").tag(RiderAction?.none)
            ForEach(RiderAction.allCases, id: \.self) { Text($0.title).tag(RiderAction?.some($0)) }
        }
    }
}
