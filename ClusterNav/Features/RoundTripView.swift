import RideCore
import SwiftUI

struct RoundTripSection: View {
    @Environment(AppModel.self) private var model
    @State private var showing = false
    @State private var kilometres = 60
    @State private var direction = LoopDirection.north
    @State private var keep = false

    var body: some View {
        if model.canOfferRoundTrip {
            Section {
                Button { showing = true } label: {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Round trip").foregroundStyle(Color.primary)
                            Text("Find a route back to where you started").font(.caption).foregroundStyle(Color.secondary)
                        }
                    } icon: {
                        Image(systemName: "arrow.triangle.2.circlepath")
                    }
                }
                .accessibilityIdentifier("roundTripButton")
                .sheet(isPresented: $showing) {
                    RoundTripSheet(kilometres: $kilometres, direction: $direction, keep: $keep)
                }
            }
        }
    }
}

private struct RoundTripSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Binding var kilometres: Int
    @Binding var direction: LoopDirection
    @Binding var keep: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Stepper("Distance: \(kilometres) km", value: $kilometres, in: 10...300, step: 10)
                        .accessibilityIdentifier("roundTripDistance")
                    Picker("Direction", selection: $direction) {
                        ForEach(LoopDirection.allCases) { direction in Text(direction.rawValue).tag(direction) }
                    }
                    .accessibilityIdentifier("roundTripDirection")
                } header: {
                    Text("Your ride")
                } footer: {
                    Text("Location finds where your round trip starts. Direction biases where the loop goes, not clockwise or anticlockwise. Distance and time are estimates. A downloaded offline map covering your position is required. An unkept round trip is replaced by the next one.")
                        .accessibilityIdentifier("roundTripExplanation")
                }
                .disabled(model.loop.isSearching)

                Section {
                    if model.loop.isSearching {
                        ProgressView("Finding roads: \(model.loop.completedLegs) legs checked")
                            .accessibilityIdentifier("roundTripProgress")
                    }
                    if let message = model.loop.message {
                        Text(message).font(.footnote).foregroundStyle(RideTheme.warning)
                            .accessibilityIdentifier("roundTripMessage")
                        if model.locationAccessProblem() != nil, model.locationSettingsUseful,
                           let settings = URL(string: UIApplication.openSettingsURLString) {
                            Button("Open Settings") { openURL(settings) }
                        }
                    }
                }

                if !model.loop.candidates.isEmpty {
                    Section {
                        Toggle("Keep this round trip", isOn: $keep)
                            .accessibilityIdentifier("roundTripKeep")
                        ForEach(model.loop.candidates) { candidate in
                            Button {
                                if model.rideRoundTrip(candidate.id, keep: keep) { dismiss() }
                            } label: {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text("\(Format.distance(candidate.rating.distanceMetres)) estimated · \(Format.duration(candidate.route.expectedTravelSeconds)) estimated")
                                        .font(.headline)
                                    Text("Twistiness \(Int(candidate.rating.twistiness.rounded())) · repeated road \(Format.distance(candidate.rating.repeatedMetres))")
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            .disabled(model.loop.isSearching)
                            .accessibilityIdentifier("roundTripCandidate-\(candidate.id)")
                            .accessibilityHint("Preview this route before starting")
                        }
                    } header: {
                        Text("Routes")
                    } footer: {
                        Text("A route you don't keep is replaced by the next round trip. Routes are worked out on this phone from OpenStreetMap data, © OpenStreetMap contributors, and know nothing of traffic.")
                    }
                }
            }
            .rideListStyle()
            .bottomActions {
                if model.loop.isSearching {
                    Button("Stop searching", role: .cancel) { model.loop.cancel() }
                        .frame(maxWidth: .infinity, minHeight: 56)
                        .accessibilityIdentifier("roundTripStopSearch")
                } else {
                    Button("Find round trips", systemImage: "arrow.triangle.2.circlepath") {
                        model.findRoundTrips(kilometres: kilometres, direction: direction)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("roundTripFind")
                }
            }
            .navigationTitle("Round trip")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.accessibilityIdentifier("roundTripCancel")
                }
            }
            .onAppear { model.loop.clear() }
            .onDisappear { model.loop.cancel() }
            .onChange(of: kilometres) { _, _ in model.loop.clear() }
            .onChange(of: direction) { _, _ in model.loop.clear() }
        }
    }
}
