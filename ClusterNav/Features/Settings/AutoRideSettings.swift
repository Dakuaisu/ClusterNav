import CoreLocation
import SwiftUI

struct AutoRideSettings: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @State private var access: CLAuthorizationStatus?
    @State private var precise = false

    var body: some View {
        Section {
            Toggle("Start when my bike connects", isOn: Binding(get: { model.autoRide.enabled }, set: { on in
                model.autoRide.setEnabled(on)
            }))
            .accessibilityIdentifier("autoRideToggle")
            if model.autoRide.enabled {
                if access != .authorizedAlways || !precise {
                    Label(warning, systemImage: "location.slash")
                        .foregroundStyle(RideTheme.warning)
                    Button(canAsk ? "Allow location always" : "Open Settings", systemImage: "location") {
                        if canAsk, model.askForAlwaysParking() { return }
                        if let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                    }
                    .accessibilityIdentifier("autoRideAlwaysButton")
                }
                if model.bike.rememberedBikeID == nil {
                    Text("Connect your bike once on the Bike tab first.").foregroundStyle(.secondary)
                }
                if !model.recordsRides {
                    Text("Ride history and GPS tracks are off, so these rides won't be saved. Turn them on in History settings.")
                        .foregroundStyle(.secondary)
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                Text("Just ride starts when your bike is connected and you reach about 10 km/h. It ends by itself once the bike has been off and you have stopped for 3 minutes. It stays out of the way while you plan or follow a route.")
                Text("After the bike connects, GPS looks for movement for up to 10 minutes, which uses some battery. In a group, end the ride yourself. Swiping the app closed stops this until you open it again. Not tried on a bike yet.")
            }
        }
        .onChange(of: scenePhase, initial: true) {
            access = model.locationAuthorization()
            precise = model.locationAccuracyAuthorization() == .fullAccuracy
        }
    }

    private var canAsk: Bool { access == .notDetermined || (access == .authorizedWhenInUse && precise) }

    private var warning: String {
        if access == .restricted { return "Location access is restricted on this iPhone." }
        if access == .denied || access == .notDetermined { return "Allow Precise Location to start rides automatically. Choose Always for a locked phone." }
        if !precise { return "Turn on Precise Location to start rides automatically." }
        return "With the phone locked it can't start until location is set to Always."
    }
}
