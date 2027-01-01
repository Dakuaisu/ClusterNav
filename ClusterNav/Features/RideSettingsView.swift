import SwiftUI

struct RideSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(RideSettingsCategory.allCases) { category in
                        NavigationLink {
                            RideSettingsPage(category: category) { dismiss() }
                        } label: {
                            LabeledContent(category.title, value: summary(category))
                        }
                        .accessibilityIdentifier("settings-\(category.rawValue)")
                    }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .navigationTitle("Ride settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .parkedTask("Pull over to change ride settings") { dismiss() }
    }

    private func summary(_ category: RideSettingsCategory) -> String {
        switch category {
        case .audio:
            model.voiceEnabled ? "On · \(model.voiceStyle.rawValue.capitalized)" : "Off"
        case .routes:
            model.routePreferences.curviness.title
        case .autoRide:
            model.autoRide.enabled ? "On" : "Off"
        case .maps:
            model.packs.problem != nil ? "Maps unavailable" : (model.packs.isOffered ? regionCount : "Road alerts")
        case .safety:
            model.crashWatch.enabled ? "Crash detection on" : "Crash detection off"
        case .display:
            model.zoomsWithSpeed ? "Speed zoom on" : "Speed zoom off"
        case .power:
            model.isHot ? "Phone hot · reduced" : (model.energySaving ? "Energy saving on" : "Energy saving off")
        case .privacy:
            model.recovery.enabled ? "Recovery on" : "Recovery off"
        case .places:
            placesSummary
        case .advanced:
            model.simulationMode ? "Simulation on" : "Simulation off"
        case .help:
            "Policy · licences"
        }
    }

    private var regionCount: String {
        let count = model.packs.installed.count
        return count == 0 ? "No regions" : "\(count) \(count == 1 ? "region" : "regions")"
    }

    private var placesSummary: String {
        let names = [model.places.home == nil ? nil : "Home", model.places.work == nil ? nil : "Work"].compactMap { $0 }
        return names.isEmpty ? "Not set" : names.joined(separator: ", ")
    }
}
