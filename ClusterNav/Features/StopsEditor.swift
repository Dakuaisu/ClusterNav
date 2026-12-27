import RideCore
import SwiftUI

/// The stops of one trip in riding order: search or pick a saved place, reorder, remove.
struct StopsEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Binding var stops: [RideDestination]
    let destination: Coordinate
    @State private var search = PlaceSearch()
    @State private var comparing: [RideDestination]?
    @State private var order: AppModel.StopOrder?

    private var savedPlaces: [Favourite] {
        model.stopCandidates.filter { place in
            place.coordinate != destination && !stops.contains { $0.coordinate == place.coordinate }
        }
    }

    var body: some View {
        @Bindable var search = search
        List {
            Group {
                Section {
                    if stops.isEmpty {
                        Text("No stops yet.").foregroundStyle(.secondary)
                    }
                    ForEach(Array(stops.enumerated()), id: \.element.id) { index, stop in
                        row(stop, at: index)
                    }
                    .onMove { stops.move(fromOffsets: $0, toOffset: $1) }
                    .onDelete { stops.remove(atOffsets: $0) }
                    if stops.count > 1 { orderRow }
                } header: {
                    Text("In riding order")
                } footer: {
                    Text("Up to \(Itinerary.maxStops) stops. Each leg gets a fresh route when you set off on it.")
                }

                if stops.count < Itinerary.maxStops {
                    Section("Add a stop") {
                        HStack {
                            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                            TextField("Search for a place", text: $search.query)
                                .autocorrectionDisabled()
                                .submitLabel(.search)
                                .accessibilityIdentifier("stopSearchField")
                            if search.isResolving { ProgressView() }
                        }
                        ForEach(search.suggestions) { suggestion in
                            Button {
                                search.resolve(suggestion) { coordinate, name in
                                    add(RideDestination(coordinate: coordinate, label: name, provenance: .searchResult))
                                    search.clear()
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(suggestion.title).foregroundStyle(Color.primary)
                                    if !suggestion.subtitle.isEmpty {
                                        Text(suggestion.subtitle).font(.caption).foregroundStyle(Color.secondary)
                                    }
                                }
                            }
                        }
                        if let error = search.errorMessage {
                            Text(error).font(.footnote).foregroundStyle(.orange)
                        }
                    }
                    if search.suggestions.isEmpty, !savedPlaces.isEmpty {
                        Section("Saved and recent places") {
                            ForEach(savedPlaces) { place in
                                Button {
                                    add(RideDestination(coordinate: place.coordinate, label: place.label, provenance: .saved))
                                } label: {
                                    Label(place.label, systemImage: "plus.circle.fill")
                                }
                                .accessibilityIdentifier("addStop-\(place.label)")
                            }
                        }
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .animation(reduceMotion ? nil : .snappy, value: stops)
        .navigationTitle("Stops")
        .navigationBarTitleDisplayMode(.inline)
        .onDisappear { search.clear() }
        .onChange(of: stops) { _, _ in
            order = nil
            comparing = nil
        }
        .task(id: comparing) {
            guard let comparing else { return }
            let found = await model.shorterOrder(of: comparing, to: destination)
            guard !Task.isCancelled else { return }
            order = found
            self.comparing = nil
        }
    }

    @ViewBuilder private var orderRow: some View {
        if comparing != nil {
            HStack(spacing: 12) {
                ProgressView()
                Text("Comparing orders…")
            }
        } else if case .better(let best, let saved) = order {
            VStack(alignment: .leading, spacing: 8) {
                Text("Saves \(Format.duration(saved.seconds))\(saved.metres >= 100 ? " and \(Format.distance(saved.metres))" : "")")
                    .font(.headline)
                    .accessibilityIdentifier("orderSaving")
                Text(best.map { $0.label.isEmpty ? "Unnamed place" : $0.label }.joined(separator: ", "))
                    .font(.subheadline).foregroundStyle(.secondary)
                Button { stops = best } label: { Text("Use this order").prominentLabel() }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("useOrderButton")
            }
        } else {
            Button("Find a shorter order", systemImage: "arrow.triangle.swap") { comparing = stops }
                .accessibilityIdentifier("shorterOrderButton")
            if order == .alreadyBest { Text("No other order is clearly quicker.").font(.footnote).foregroundStyle(.secondary) }
            if case .unknown(let message) = order { Text(message).font(.footnote).foregroundStyle(.orange) }
        }
    }

    private func row(_ stop: RideDestination, at index: Int) -> some View {
        let name = stop.label.isEmpty ? "Unnamed place" : stop.label
        return HStack(spacing: 4) {
            Image(systemName: "\(index + 1).circle.fill").font(.title3).foregroundStyle(RideTheme.cobalt)
            Text(name).lineLimit(2).padding(.leading, 8)
            Spacer(minLength: 0)
            if index > 0 {
                Button { moveUp(stop) } label: { icon("arrow.up") }
                    .accessibilityLabel("Move \(name) up")
                    .accessibilityIdentifier("moveStopUp-\(index)")
            }
            Button(role: .destructive) { stops.removeAll { $0.id == stop.id } } label: { icon("minus.circle.fill") }
                .tint(.red)
                .accessibilityLabel("Remove \(name)")
                .accessibilityIdentifier("removeStop-\(index)")
        }
        .buttonStyle(.borderless)
    }

    private func icon(_ symbol: String) -> some View {
        Image(systemName: symbol).frame(width: 44, height: 44).contentShape(Rectangle())
    }

    /// Looked up again: a second quick tap can come from a row that has moved or gone.
    private func moveUp(_ stop: RideDestination) {
        guard let index = stops.firstIndex(where: { $0.id == stop.id }), index > 0 else { return }
        stops.swapAt(index, index - 1)
    }

    private func add(_ stop: RideDestination) {
        guard stops.count < Itinerary.maxStops else { return }
        stops.append(stop)
    }
}

/// Edits the previewed ride's stops; routes are asked for again only on Done.
struct PreviewStopsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State var stops: [RideDestination]
    let destination: Coordinate

    var body: some View {
        NavigationStack {
            StopsEditor(stops: $stops, destination: destination)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") {
                            model.changeStops(stops)
                            dismiss()
                        }
                        .accessibilityIdentifier("stopsDoneButton")
                    }
                }
        }
        .tint(RideTheme.cobalt)
    }
}
