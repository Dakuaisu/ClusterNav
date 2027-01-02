import MapKit
import RideCore
import SwiftUI

/// Where the bike was left, with a walk back to it.
struct ParkedBikeSection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @State private var access: CLAuthorizationStatus?
    @State private var confirmingForget = false

    var body: some View {
        @Bindable var parked = model.parked
        Section {
            if let spot = parked.spot {
                let location = CLLocationCoordinate2D(latitude: spot.coordinate.latitude, longitude: spot.coordinate.longitude)
                Map(initialPosition: .region(MKCoordinateRegion(center: location, latitudinalMeters: 400,
                                                                longitudinalMeters: 400))) {
                    Marker("Your bike", systemImage: BikeSymbol.filled, coordinate: location).tint(RideTheme.cobalt)
                    MapCircle(center: location, radius: spot.accuracy).foregroundStyle(RideTheme.cobalt.opacity(0.15))
                    UserAnnotation()
                }
                .id(spot.savedAt)
                .frame(height: 180)
                .listRowInsets(EdgeInsets())
                // A finger on it scrolls the list. Walk to my bike has a map to look around on.
                .allowsHitTesting(false)
                .accessibilityLabel("Map showing where your bike was left")
                VStack(alignment: .leading, spacing: 2) {
                    TimelineView(.periodic(from: .now, by: 5)) { context in
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Left here \(spot.savedAt.formatted(.relative(presentation: .named)))").font(.headline)
                            Text(detail(spot, at: context.date)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    if spot.connectedSince {
                        Text("The bike has connected since then, so it may have moved.")
                            .font(.caption).foregroundStyle(RideTheme.warning)
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("parkedBikeStatus")
                Button("Walk to my bike", systemImage: "figure.walk") { walk(to: location) }
                    .accessibilityIdentifier("walkToBikeButton")
                Text("Map tiles and walking directions may need a connection.").font(.footnote).foregroundStyle(.secondary)
            } else {
                Text("No parking spot saved.").foregroundStyle(.secondary)
            }
            Button(parked.spot == nil ? "Save where it's parked" : "Update to where I am now", systemImage: "mappin.and.ellipse") {
                model.saveParkedBike()
            }
            .disabled(model.locatingParkedBike || access == .denied || access == .restricted)
            .accessibilityIdentifier("saveParkedBikeButton")
            if access == .denied || access == .restricted {
                Text(model.locationAccessProblem(requirePrecise: false) ?? "Location is unavailable.")
                    .font(.footnote).foregroundStyle(RideTheme.warning)
                if model.locationSettingsUseful, let settings = URL(string: UIApplication.openSettingsURLString) {
                    Button("Open Settings") { openURL(settings) }
                }
            } else if model.locatingParkedBike {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Finding your position…").foregroundStyle(.secondary)
                }
            } else if let problem = parked.problem {
                Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
            }
            if parked.spot != nil {
                Button("Forget this spot", systemImage: "trash", role: .destructive) { confirmingForget = true }
                    .accessibilityIdentifier("forgetParkedBikeButton")
                    .alert("Forget this spot?", isPresented: $confirmingForget) {
                        Button("Forget spot", role: .destructive) { parked.forget() }
                        Button("Cancel", role: .cancel) {}
                    } message: {
                        Text("The saved parking spot will be deleted from this phone.")
                    }
            }
            Toggle("Save automatically", isOn: $parked.automatic)
                .accessibilityIdentifier("parkedBikeToggle")
            // "While Using" gives no position when the bike is switched off with the phone locked.
            if parked.automatic, access == .authorizedWhenInUse {
                Button("Save with the phone locked too", systemImage: "location") {
                    if !model.askForAlwaysParking(), let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                }
                .accessibilityHint("Asks to always allow location")
                .accessibilityIdentifier("parkingAlwaysButton")
            }
        } header: {
            Text("Parked bike")
        } footer: {
            Text(access == .authorizedAlways ? "The latest spot stays on this phone and is replaced by the next spot. Turning off automatic saving does not delete it."
                 : "The latest spot stays on this phone and is replaced by the next spot. Background saving needs Always location. Turning off automatic saving does not delete it.")
        }
        // Both iOS's question and its Settings leave the app for a moment.
        .onChange(of: scenePhase, initial: true) { access = model.locationAuthorization() }
    }

    private func detail(_ spot: ParkedSpot, at now: Date) -> String {
        let accuracy = "Accurate to about \(Format.metres(spot.accuracy.rounded(.up)))"
        guard let here = model.provider?.lastFix?.sample,
              (0..<60).contains(now.timeIntervalSince(here.timestamp)) else { return "Distance unavailable · \(accuracy)" }
        return "About \(Format.distance(here.coordinate.distance(to: spot.coordinate))) away · \(accuracy)"
    }

    private func walk(to location: CLLocationCoordinate2D) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: location))
        item.name = "My bike"
        item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeWalking])
    }
}
