import MapKit
import RideCore
import SwiftUI

/// Where the bike was left, with a walk back to it.
struct ParkedBikeSection: View {
    @Environment(AppModel.self) private var model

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
                    TimelineView(.everyMinute) { _ in
                        Text("Left here \(spot.savedAt.formatted(.relative(presentation: .named)))").font(.headline)
                    }
                    Text(detail(spot)).font(.caption).foregroundStyle(.secondary)
                    if spot.connectedSince {
                        Text("The bike has connected since then, so it may have moved.")
                            .font(.caption).foregroundStyle(.orange)
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("parkedBikeStatus")
                Button("Walk to my bike", systemImage: "figure.walk") { walk(to: location) }
                    .accessibilityIdentifier("walkToBikeButton")
            }
            Button(parked.spot == nil ? "Save where it's parked" : "Update to where I am now", systemImage: "mappin.and.ellipse") {
                model.saveParkedBike()
            }
            .disabled(model.locatingParkedBike)
            .accessibilityIdentifier("saveParkedBikeButton")
            if model.locatingParkedBike {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Finding your position…").foregroundStyle(.secondary)
                }
            } else if let problem = parked.problem {
                Text(problem).font(.footnote).foregroundStyle(.orange)
            }
            if parked.spot != nil {
                Button("Forget this spot", systemImage: "trash", role: .destructive) { parked.forget() }
                    .accessibilityIdentifier("forgetParkedBikeButton")
            }
            Toggle("Save automatically", isOn: $parked.automatic)
                .accessibilityIdentifier("parkedBikeToggle")
        } header: {
            Text("Parked bike")
        } footer: {
            Text("Saves your position when the bike disconnects during a ride or with the app open. Only the latest spot is kept, on this phone.")
        }
    }

    private func detail(_ spot: ParkedSpot) -> String {
        let accuracy = "Accurate to about \(Format.metres(spot.accuracy.rounded(.up)))"
        guard let here = model.provider?.lastFix?.sample, Date().timeIntervalSince(here.timestamp) < 60 else { return accuracy }
        return "\(Format.distance(here.coordinate.distance(to: spot.coordinate))) away · \(accuracy)"
    }

    private func walk(to location: CLLocationCoordinate2D) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: location))
        item.name = "My bike"
        item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeWalking])
    }
}
