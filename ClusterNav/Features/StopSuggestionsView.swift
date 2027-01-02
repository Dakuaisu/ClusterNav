import MapKit
import RideCore
import SwiftUI

/// Fuel or rest stops along the previewed route, least added time first. Results come
/// from Apple Maps and are shown on an Apple map.
struct StopSuggestionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var kind = StopKind.fuel
    var onSelection: (() -> Void)? = nil

    var body: some View {
        List {
            Group {
                Section {
                    Picker("Kind of stop", selection: $kind) {
                        Text("Fuel").tag(StopKind.fuel)
                        Text("Food & rest").tag(StopKind.rest)
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("stopKindPicker")
                } footer: {
                    Text("Asks Apple Maps for places near this route\(model.isRiding ? ", up to 30 km ahead" : ""). \(Self.source(followsSavedLine: followsSavedLine)) Fuel, opening hours and safe access aren't checked.")
                }

                switch model.stopSearch {
                case .idle:
                    Section {
                        Button("Search again") { model.findStops(kind) }
                    }
                case .searching:
                    Section {
                        HStack(spacing: 12) {
                            ProgressView()
                            Text("Looking along the route…")
                        }
                    }
                case .failed(let message):
                    Section {
                        Label(message, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
                            .accessibilityIdentifier("stopSearchError")
                        Button("Try again") { model.findStops(kind) }
                    }
                case .results(_, let stops) where stops.isEmpty:
                    Section {
                        Text("Nothing was found within \(Format.distance(StopPlanner.maxOffRouteMetres)) of this route.")
                            .foregroundStyle(.secondary)
                    }
                case .results(_, let stops):
                    Section {
                        Map(initialPosition: .automatic) {
                            ForEach(stops) { stop in
                                Marker(stop.name, coordinate: CLLocationCoordinate2D(latitude: stop.coordinate.latitude,
                                                                                     longitude: stop.coordinate.longitude))
                            }
                        }
                        .frame(height: 220)
                        .allowsHitTesting(false)
                        .listRowInsets(EdgeInsets())
                        .accessibilityLabel("Map of the suggested stops")
                        ForEach(stops) { stop in
                            Button {
                                model.chooseStop(stop)
                                if let onSelection { onSelection() } else { dismiss() }
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(stop.name).foregroundStyle(Color.primary)
                                    Text(Self.detail(stop))
                                        .font(.caption)
                                        .foregroundStyle(Color.secondary)
                                }
                            }
                            .accessibilityIdentifier("stop-\(stop.name)")
                        }
                    } header: {
                        Text("Least added time first")
                    } footer: {
                        Text("\(Self.source(followsSavedLine: followsSavedLine)) \(model.isRiding ? "Your current route stays until the one to the stop is ready." : "Choosing a stop plans the ride again, to the stop first.")")
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Stops on the way")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { model.findStops(kind) }
        .onChange(of: kind) { _, new in model.findStops(new) }
        .onDisappear { model.cancelStopSearch() }
    }

    static func detail(_ stop: StopSuggestion) -> String {
        let ahead = stop.aheadMetres.map { "\(Format.distance($0)) ahead · " } ?? ""
        return "\(ahead)\(added(stop.addedSeconds)) · \(Format.distance(stop.offRouteMetres)) from the route"
    }

    static func added(_ seconds: Double) -> String {
        seconds < 60 ? "Adds less than 1 min, estimated" : "Adds \(Format.duration(seconds)), estimated"
    }

    private var followsSavedLine: Bool {
        model.isRiding && model.ride?.savedRoute != nil && model.ride?.isFinalLeg == true
    }

    static func source(followsSavedLine: Bool) -> String {
        followsSavedLine
            ? "Added time is an approximation from the distance off the saved line, not an Apple Maps road estimate."
            : "Added times are Apple Maps road estimates for cars."
    }
}
