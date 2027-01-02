import RideCore
import SwiftUI

/// The stops of one trip in riding order: search or pick a saved place, reorder, remove.
struct StopsEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Binding var stops: [RideDestination]
    let destination: Coordinate
    @State private var search = PlaceSearch()
    @State private var comparing: [RideDestination]?
    @State private var order: AppModel.StopOrder?
    @AccessibilityFocusState private var focusedStop: UUID?
    @FocusState private var searchFocused: Bool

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
                    .onMove { offsets, destination in
                        let moved = offsets.first.map { stops[$0] }
                        stops.move(fromOffsets: offsets, toOffset: destination)
                        if let moved { focus(on: moved) }
                    }
                    .onDelete { stops.remove(atOffsets: $0) }
                    if stops.count > 1 { orderRow }
                } header: {
                    let layout = dynamicTypeSize >= .accessibility1
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout())
                    layout {
                        Text("In riding order")
                        if dynamicTypeSize < .accessibility1 { Spacer() }
                        Text("\(stops.count) of \(Itinerary.maxStops) stops")
                            .accessibilityIdentifier("stopCount")
                    }
                } footer: {
                    Text(stops.count == Itinerary.maxStops
                         ? "Remove a stop before adding another. Each leg gets a fresh route when you set off on it."
                         : "Up to \(Itinerary.maxStops) stops. Each leg gets a fresh route when you set off on it.")
                }

                if stops.count < Itinerary.maxStops {
                    Section("Add a stop") {
                        HStack {
                            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                            TextField("Search for a place", text: $search.query)
                                .autocorrectionDisabled()
                                .submitLabel(.search)
                                .focused($searchFocused)
                                .onSubmit { searchFocused = false }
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
                        PlaceSearchStatus(search: search)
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
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Comparing a possible order using road estimates")
                }
                Button("Cancel") { comparing = nil }
                    .accessibilityIdentifier("cancelOrderComparisonButton")
            }
        } else if case .better(let best, let saved) = order {
            VStack(alignment: .leading, spacing: 8) {
                Text("Saves about \(Format.duration(saved.seconds))\(saved.metres >= 100 ? " and \(Format.distance(saved.metres))" : ""), estimated")
                    .font(.headline)
                    .accessibilityIdentifier("orderSaving")
                Text("Current order: \(names(stops))")
                    .font(.subheadline).foregroundStyle(.secondary)
                Text("Possible order: \(names(best))")
                    .font(.subheadline).foregroundStyle(.secondary)
                Button { stops = best } label: { Text("Use this order").prominentLabel() }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("useOrderButton")
                Button("Keep current order") { order = nil }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("keepOrderButton")
            }
        } else {
            Button("Find a shorter order", systemImage: "arrow.triangle.swap") { comparing = stops }
                .accessibilityIdentifier("shorterOrderButton")
            if order == .alreadyBest { Text("No other order is clearly quicker.").font(.footnote).foregroundStyle(.secondary) }
            if case .unknown(let message) = order { Text(message).font(.footnote).foregroundStyle(RideTheme.warning) }
        }
    }

    private func row(_ stop: RideDestination, at index: Int) -> some View {
        let name = stop.label.isEmpty ? "Unnamed place" : stop.label
        return VStack(alignment: .leading, spacing: 4) {
            Text("\(index + 1). \(name)")
                .accessibilityLabel("Stop \(index + 1) of \(stops.count), \(name)")
                .accessibilityIdentifier("stopName-\(index)")
                .accessibilityFocused($focusedStop, equals: stop.id)
            if dynamicTypeSize >= .xxLarge {
                VStack(alignment: .leading, spacing: 4) { controls(for: stop, at: index, name: name) }
            } else {
                HStack(spacing: 8) { controls(for: stop, at: index, name: name) }
            }
        }
        .buttonStyle(.borderless)
    }

    @ViewBuilder private func controls(for stop: RideDestination, at index: Int, name: String) -> some View {
        Button { move(stop, by: -1) } label: {
            controlLabel("Move up")
        }
        .disabled(index == 0)
        .accessibilityLabel("Move \(name) up")
        .accessibilityIdentifier("moveStopUp-\(index)")
        Button { move(stop, by: 1) } label: {
            controlLabel("Move down")
        }
        .disabled(index == stops.count - 1)
        .accessibilityLabel("Move \(name) down")
        .accessibilityIdentifier("moveStopDown-\(index)")
        Button(role: .destructive) { stops.removeAll { $0.id == stop.id } } label: {
            controlLabel("Remove")
        }
        .tint(.red)
        .accessibilityLabel("Remove \(name)")
        .accessibilityIdentifier("removeStop-\(index)")
    }

    private func controlLabel(_ title: String) -> some View {
        Text(title)
            .fixedSize(horizontal: false, vertical: true)
            .frame(minWidth: RideTheme.parkedTarget,
                   maxWidth: dynamicTypeSize >= .xxLarge ? .infinity : nil,
                   minHeight: RideTheme.parkedTarget, alignment: .leading)
    }

    private func names(_ stops: [RideDestination]) -> String {
        stops.map { $0.label.isEmpty ? "Unnamed place" : $0.label }.joined(separator: ", ")
    }

    private func move(_ stop: RideDestination, by amount: Int) {
        guard let index = stops.firstIndex(where: { $0.id == stop.id }), stops.indices.contains(index + amount) else { return }
        stops.swapAt(index, index + amount)
        focus(on: stop)
    }

    private func focus(on stop: RideDestination) {
        focusedStop = nil
        Task { @MainActor in
            await Task.yield()
            if stops.contains(where: { $0.id == stop.id }) { focusedStop = stop.id }
        }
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
