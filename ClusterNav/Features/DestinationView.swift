import MapKit
import RideCore
import SwiftUI

struct DestinationPicker: View {
    @Environment(AppModel.self) private var model
    @State private var pasted = ""
    @State private var pasteError: String?
    @State private var showCoordinates = false
    @State private var shortcutSetup: ShortcutTarget?
    @FocusState private var searchFocused: Bool
    @FocusState private var pasteFocused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var expandPanel: () -> Void = {}
    var collapsePanel: () -> Void = {}

    var body: some View {
        @Bindable var search = model.search

        Section {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("Where to?", text: $search.query)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .focused($searchFocused)
                    .onSubmit { searchFocused = false }
                    .accessibilityIdentifier("searchField")
                if model.search.isResolving || model.search.isSearching {
                    ProgressView()
                }
                if !model.search.query.isEmpty {
                    Button {
                        model.search.clear()
                    } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                            .frame(width: 44, height: 44, alignment: .trailing)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Clear search")
                }
            }
            .font(.body.weight(.medium))
            .padding(.horizontal, 16)
            .frame(minHeight: 50)
            .background(Color.primary.opacity(0.08), in: Capsule())
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
        .onChange(of: searchFocused) { _, focused in
            if focused {
                showCoordinates = false
                expandPanel()
            }
        }
        .onChange(of: search.query) { old, new in
            guard Self.isPastedLink(new, after: old) else { return }
            search.clear()
            searchFocused = false
            model.handleIncoming(new)
        }

        let isSearching = !search.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        // Results need the room above the keyboard.
        if !isSearching || model.linkMessage != nil {
            Section {
                if !isSearching {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8),
                                             count: dynamicTypeSize >= .accessibility1 ? 1 : 2),
                              alignment: .leading, spacing: 8) {
                        ShortcutButton(title: "Home", systemImage: "house.fill", place: model.places.home) {
                            searchFocused = false
                            expandPanel()
                            shortcutSetup = .home
                        }
                        ShortcutButton(title: "Work", systemImage: "briefcase.fill", place: model.places.work) {
                            searchFocused = false
                            expandPanel()
                            shortcutSetup = .work
                        }
                        Button {
                            expandPanel()
                            searchFocused = false
                            withAnimation(reduceMotion ? nil : .snappy) { showCoordinates.toggle() }
                        } label: {
                            HStack {
                                if dynamicTypeSize < .accessibility1 { Image(systemName: "number") }
                                Text("Coordinates")
                                    .accessibilityLabel("Coordinates or plus code")
                            }
                        }
                        .buttonStyle(PillStyle())
                        .accessibilityIdentifier("coordinatesButton")
                        .accessibilityValue(showCoordinates ? "Expanded" : "Collapsed")
                        .accessibilityHint("Show or hide coordinate entry")
                        Button {
                            searchFocused = false
                            collapsePanel()
                        } label: {
                            HStack {
                                if dynamicTypeSize < .accessibility1 { Image(systemName: "hand.tap") }
                                Text("Pick on map")
                            }
                        }
                        .buttonStyle(PillStyle())
                        .accessibilityIdentifier("mapPickButton")
                        .disabled(model.provider == nil)
                        .accessibilityHint(model.provider == nil ? "Map unavailable" : "Long-press the map to choose a destination")
                    }
                    .sheet(item: $shortcutSetup) { ShortcutSetup(target: $0) }
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                }
                if let message = model.linkMessage {
                    Text(message).font(.footnote).foregroundStyle(RideTheme.warning)
                }
            }
        }

        if showCoordinates {
            Section("Coordinates, plus code or map link") {
                VStack(alignment: .leading, spacing: 8) {
                    PasteButton(payloadType: String.self) { strings in
                        guard let text = strings.first else { return }
                        Task { @MainActor in model.handleIncoming(text) }
                    }
                    .buttonBorderShape(.capsule)
                    .tint(RideTheme.cobalt)
                    .accessibilityIdentifier("pasteLinkButton")
                    HStack {
                        TextField("12.9716, 77.5946 or 7J4VWHC2+VG", text: $pasted)
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .focused($pasteFocused)
                            .onSubmit(usePasted)
                            .accessibilityIdentifier("pasteField")
                        Button(action: usePasted) {
                            Text("Use").frame(minWidth: RideTheme.parkedTarget, minHeight: RideTheme.parkedTarget)
                        }
                        .disabled(pasted.trimmingCharacters(in: .whitespaces).isEmpty)
                        .accessibilityIdentifier("usePastedButton")
                    }
                    .buttonStyle(.borderless)
                    if let pasteError {
                        Text(pasteError)
                            .font(.footnote)
                            .foregroundStyle(.red)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("pasteError")
                    }
                }
            }
        }

        if !search.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            Section {
                if search.query.trimmingCharacters(in: .whitespacesAndNewlines).count < 2 {
                    Text("Enter at least two characters to search.").foregroundStyle(.secondary)
                }
                ForEach(model.search.suggestions) { suggestion in
                    Button {
                        searchFocused = false
                        model.useSearchSuggestion(suggestion)
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "mappin.circle.fill")
                                .font(.title2)
                                .foregroundStyle(.red)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(suggestion.title).foregroundStyle(.primary)
                                if !suggestion.subtitle.isEmpty {
                                    Text(suggestion.subtitle)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(2)
                                }
                            }
                        }
                    }
                    .accessibilityIdentifier("suggestion-\(suggestion.id)")
                }
                PlaceSearchStatus(search: search)
            } footer: {
                Text("Search uses Apple Maps.")
            }
        }

        if search.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            WaitingDestinations()
            FreeRideSection()
            RoundTripSection()

            if !model.places.recents.isEmpty {
                Section("Recent") {
                    ForEach(model.places.recents) { place in
                        Button {
                            model.navigate(to: place)
                        } label: {
                            Label(place.label, systemImage: "clock.arrow.circlepath")
                        }
                        .accessibilityIdentifier("recent-\(place.label)")
                    }
                }
            }

            Section("Favourites") {
                if model.favourites.items.isEmpty {
                    Text("Save a destination when you confirm it, and it shows up here.")
                        .foregroundStyle(.secondary)
                }
                ForEach(model.favourites.items) { FavouriteRow(favourite: $0) }
            }
            if !model.plans.items.isEmpty {
                Section {
                    ForEach(model.plans.items) { plan in
                        HStack {
                            Button {
                                model.usePlan(plan)
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: "point.topleft.down.to.point.bottomright.curvepath.fill")
                                        .foregroundStyle(.tint)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(plan.name).foregroundStyle(Color.primary)
                                        Text(plan.summary).font(.caption).foregroundStyle(Color.secondary)
                                    }
                                    .multilineTextAlignment(.leading)
                                    Spacer(minLength: 0)
                                }
                                .contentShape(Rectangle())
                            }
                            .accessibilityIdentifier("plan-\(plan.name)")
                            RowShareButton(file: SharedGPX(name: plan.name) { GPXExport.plan(plan) })
                        }
                        .buttonStyle(.borderless)
                        .swipeActions {
                            Button("Delete", role: .destructive) { model.deletePlan(plan.id) }
                        }
                    }
                } header: {
                    Text("Ride plans")
                } footer: {
                    Text("A plan keeps the destination, stops and route choices. The route is calculated again from where you are. Sharing sends the places, their names and route preferences; a friend opens the file in ClusterNav.")
                }
            }

            SavedRoutesSection()

            Section {
                EmptyView()
            } footer: {
                Text("Copy a place from Apple Maps, Google Maps or WhatsApp and paste it here, or use Share → ClusterNav.")
            }
        }
    }

    /// Arrived in one piece: a link typed by hand must not be taken while it is still being written.
    static func isPastedLink(_ text: String, after old: String) -> Bool {
        text.count - old.count >= 8 && (text.contains("https://") || text.contains("http://"))
    }

    static func message(for error: DestinationParseError) -> String {
        switch error {
        case .empty: "Enter coordinates or a plus code."
        case .malformed: "Use latitude, longitude in decimal degrees, e.g. 12.9716, 77.5946."
        case .latitudeOutOfRange: "Latitude must be between -90 and 90."
        case .longitudeOutOfRange: "Longitude must be between -180 and 180."
        case .shortPlusCode: "Short plus codes (like 7JCJ+8J Bengaluru) need a town lookup. Paste the full code, e.g. 7J4VWHC2+VG."
        case .invalidPlusCode: "That is not a valid plus code."
        }
    }

    private func usePasted() {
        pasteFocused = false
        if let error = model.proposePasted(pasted) {
            guard MapLinkParser.parse(pasted) != nil else {
                pasteError = Self.message(for: error)
                return
            }
            model.handleIncoming(pasted)
        }
        pasteError = nil
        pasted = ""
    }
}

private enum ShortcutTarget: String, Identifiable {
    case home = "Home"
    case work = "Work"

    var id: String { rawValue }
    var title: String { rawValue }
    var shortcut: AppModel.Shortcut { self == .home ? .home : .work }

    @MainActor
    func currentPlace(in model: AppModel) -> Favourite? {
        self == .home ? model.places.home : model.places.work
    }
}

/// Asks its questions itself: a list shows nothing that is attached to a part scrolled out of sight.
private struct FavouriteRow: View {
    @Environment(AppModel.self) private var model
    let favourite: Favourite
    @State private var renaming = false
    @State private var newLabel = ""
    @State private var replacing: ShortcutTarget?

    var body: some View {
        HStack {
            Button {
                model.propose(favourite.coordinate, label: favourite.label)
            } label: {
                Label(favourite.label, systemImage: "star.fill")
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("favourite-\(favourite.label)")
            RowMenu(name: favourite.label) {
                Button("Rename", systemImage: "pencil", action: rename)
                Button("Set as Home", systemImage: "house") { set(.home) }
                Button("Set as Work", systemImage: "briefcase") { set(.work) }
                Button("Remove from favourites", systemImage: "trash", role: .destructive) {
                    model.deleteFavourite(favourite.id)
                }
            }
        }
        .buttonStyle(.borderless)
        .swipeActions {
            Button("Delete", role: .destructive) { model.deleteFavourite(favourite.id) }
            Button("Rename", action: rename)
        }
        .alert("Rename favourite", isPresented: $renaming) {
            TextField("Name", text: $newLabel)
            Button("Save") { model.renameFavourite(favourite.id, to: newLabel) }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Replace shortcut?", isPresented: Binding(get: { replacing != nil }, set: { if !$0 { replacing = nil } }),
               presenting: replacing) { target in
            Button("Replace \(target.title)", role: .destructive) { save(target) }
            Button("Cancel", role: .cancel) {}
        } message: { target in
            Text("Replace your current \(target.title) shortcut with \(favourite.label)?")
        }
    }

    private func rename() {
        newLabel = favourite.label
        renaming = true
    }

    private func set(_ target: ShortcutTarget) {
        if target.currentPlace(in: model) == nil { save(target) } else { replacing = target }
    }

    private func save(_ target: ShortcutTarget) {
        model.setShortcut(target.shortcut, label: favourite.label, coordinate: favourite.coordinate)
    }
}

private struct ShortcutButton: View {
    @Environment(AppModel.self) private var model
    let title: String
    let systemImage: String
    let place: Favourite?
    let onUnset: () -> Void

    var body: some View {
        Button {
            if let place {
                model.navigate(to: place)
            } else {
                onUnset()
            }
        } label: {
            HStack {
                Image(systemName: systemImage)
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                Text(title)
            }
        }
        .buttonStyle(PillStyle())
        .contextMenu {
            if place != nil {
                Button("Change \(title)", systemImage: "pencil") { onUnset() }
                Button("Remove \(title)", systemImage: "trash", role: .destructive) {
                    model.clearShortcut(title == "Home" ? .home : .work)
                }
            }
        }
        .accessibilityHint(place == nil ? "Set your \(title) shortcut" : "Get routes to \(title)")
        .accessibilityIdentifier("shortcut-\(title)")
    }
}

private struct ShortcutSetup: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var search = PlaceSearch()
    @State private var candidate: Favourite?
    @State private var showReplacement = false
    @FocusState private var searchFocused: Bool

    let target: ShortcutTarget

    var body: some View {
        NavigationStack {
            Group {
                if let candidate {
                    confirmation(for: candidate)
                } else {
                    searchContent
                }
            }
            .navigationTitle(candidate == nil ? "Set \(target.title)" : "Confirm \(target.title)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("cancelShortcutSetupButton")
                }
            }
            .alert("Replace \(target.title)?", isPresented: $showReplacement, presenting: candidate) { place in
                Button("Replace \(target.title)", role: .destructive) { save(place) }
                Button("Cancel", role: .cancel) { }
            } message: { place in
                Text("Replace your current \(target.title) shortcut with \(place.label)?")
            }
        }
        .onAppear { searchFocused = true }
        .onDisappear { search.clear() }
    }

    @ViewBuilder
    private var searchContent: some View {
        @Bindable var search = search
        List {
            Group {
                Section {
                    HStack {
                        TextField("Search for \(target.title)", text: $search.query)
                            .autocorrectionDisabled()
                            .submitLabel(.search)
                            .focused($searchFocused)
                            .onSubmit { searchFocused = false }
                            .accessibilityIdentifier("shortcutSearchField")
                        if search.isResolving {
                            ProgressView()
                        } else if !search.query.isEmpty {
                            Button { search.clear() } label: {
                                Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                                    .frame(width: 44, height: 44, alignment: .trailing)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Clear search")
                        }
                    }
                    ForEach(search.suggestions) { suggestion in
                        Button {
                            search.resolve(suggestion) { coordinate, name in
                                searchFocused = false
                                search.clear()
                                candidate = Favourite(label: name, coordinate: coordinate)
                            }
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(suggestion.title).foregroundStyle(.primary)
                                if !suggestion.subtitle.isEmpty {
                                    Text(suggestion.subtitle)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                        .accessibilityIdentifier("shortcutSuggestion-\(suggestion.id)")
                    }
                    PlaceSearchStatus(search: search)
                } footer: {
                    Text("Search uses Apple Maps. Choose a result to review it before saving.")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
    }

    private func confirmation(for place: Favourite) -> some View {
        let location = CLLocationCoordinate2D(latitude: place.coordinate.latitude, longitude: place.coordinate.longitude)
        return Form {
            Section {
                Map(initialPosition: .region(MKCoordinateRegion(center: location, latitudinalMeters: 900,
                                                                longitudinalMeters: 900))) {
                    Marker(place.label, coordinate: location)
                }
                .frame(height: 200)
                .listRowInsets(EdgeInsets())
                .allowsHitTesting(false)
                .accessibilityLabel("Map showing the shortcut location")
                Text(place.label)
            } footer: {
                Text(String(format: "%.6f, %.6f", place.coordinate.latitude, place.coordinate.longitude))
                    .font(.caption.monospaced())
            }
            Section {
                Button("Save \(target.title)") {
                    if target.currentPlace(in: model) != nil {
                        showReplacement = true
                    } else {
                        save(place)
                    }
                }
                .accessibilityIdentifier("saveShortcutButton")
                Button("Choose a different place") {
                    candidate = nil
                    searchFocused = true
                }
            }
        }
    }

    private func save(_ place: Favourite) {
        model.setShortcut(target.shortcut, label: place.label, coordinate: place.coordinate)
        dismiss()
    }
}

/// Confirmation step shared by every destination source, with the place on an
/// Apple map (required when showing Apple search results).
struct DestinationConfirmation: View {
    @Environment(AppModel.self) private var model
    let pending: AppModel.PendingDestination
    @State private var label: String
    @State private var saveAsFavourite = false
    @State private var shortcut: AppModel.Shortcut?
    @State private var stops: [RideDestination]
    @State private var wasFavourite = false
    @State private var showShortcutReplacement = false

    init(pending: AppModel.PendingDestination) {
        self.pending = pending
        _label = State(initialValue: pending.label)
        _stops = State(initialValue: pending.stops)
    }

    private var location: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: pending.coordinate.latitude, longitude: pending.coordinate.longitude)
    }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        Map(initialPosition: .region(MKCoordinateRegion(center: location, latitudinalMeters: 900,
                                                                        longitudinalMeters: 900))) {
                            Marker(pending.label.isEmpty ? "Destination" : pending.label, coordinate: location)
                        }
                        .frame(height: 200)
                        .listRowInsets(EdgeInsets())
                        .allowsHitTesting(false)
                        .accessibilityLabel("Map showing the destination")

                        TextField("Name (optional)", text: $label)
                            .font(.headline)
                            .accessibilityIdentifier("labelField")
                        Toggle(isOn: $saveAsFavourite) {
                            Text(wasFavourite && saveAsFavourite ? "Saved as favourite" : "Save as favourite")
                            if wasFavourite, !saveAsFavourite { Text("It will be removed from your favourites.") }
                        }
                        .accessibilityIdentifier("saveFavouriteToggle")
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Set as a one-tap shortcut")
                            Picker("Shortcut", selection: $shortcut) {
                                Text("None").tag(AppModel.Shortcut?.none)
                                Text("Home").tag(AppModel.Shortcut?.some(.home))
                                Text("Work").tag(AppModel.Shortcut?.some(.work))
                            }
                            .pickerStyle(.segmented)
                            .accessibilityIdentifier("shortcutPicker")
                        }
                        NavigationLink {
                            StopsEditor(stops: $stops, destination: pending.coordinate)
                        } label: {
                            LabeledContent("Stops on the way", value: stops.isEmpty ? "None" : "\(stops.count)")
                        }
                        .accessibilityIdentifier("stopsLink")
                    } footer: {
                        Text(String(format: "%.6f, %.6f", pending.coordinate.latitude, pending.coordinate.longitude))
                            .font(.caption.monospaced())
                            .accessibilityIdentifier("destinationCoordinate")
                    }

                    Section {
                        EmptyView()
                    } footer: {
                        Text(footer)
                    }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .bottomActions {
                Button {
                    if shortcutAlreadySet {
                        showShortcutReplacement = true
                    } else {
                        confirm()
                    }
                } label: {
                    Text(model.mode == .simulation ? "Use this destination" : "Get routes")
                }
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("confirmDestinationButton")
            }
            .onAppear {
                guard !wasFavourite, model.favourites.matching(pending.coordinate) != nil else { return }
                wasFavourite = true
                saveAsFavourite = true
            }
            .onChange(of: foundLabel) { _, found in
                // The name of a place held on the map arrives a moment later.
                if label.isEmpty { label = found }
            }
            .navigationTitle("Destination")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancelDestination() }
                        .accessibilityIdentifier("cancelDestinationButton")
                }
            }
            .alert("Replace \(shortcutTitle)?", isPresented: $showShortcutReplacement) {
                Button("Replace and continue", role: .destructive) { confirm() }
                Button("Cancel", role: .cancel) { }
            } message: {
                Text("Your current \(shortcutTitle) shortcut will be replaced with this destination.")
            }
        }
    }

    private var foundLabel: String {
        if case .confirming(let current) = model.stage { current.label } else { pending.label }
    }

    private var shortcutAlreadySet: Bool {
        switch shortcut {
        case .some(.home): model.places.home != nil
        case .some(.work): model.places.work != nil
        case .none: false
        }
    }

    private var shortcutTitle: String {
        switch shortcut {
        case .some(.home): "Home"
        case .some(.work): "Work"
        case .none: "shortcut"
        }
    }

    private func confirm() {
        model.confirmDestination(label: label, saveAsFavourite: saveAsFavourite, shortcut: shortcut,
                                 stops: stops)
    }

    private var footer: String {
        switch model.mode {
        case .simulation:
            "Simulation: a synthetic route is replayed. No route request is made."
        case .live:
            "Location finds your position to calculate this route. Asks \(model.provider?.name ?? "the navigation provider") for up to three routes to choose from."
                + (model.onDeviceRouter?.canAnswer == true ? " Without signal, the phone finds them itself where your offline maps reach." : "")
        }
    }
}

/// What became of a search without suggestions, under any place search field.
struct PlaceSearchStatus: View {
    let search: PlaceSearch

    var body: some View {
        if search.isSearching {
            ProgressView("Finding places…").accessibilityIdentifier("placeSearchProgress")
        } else if let error = search.errorMessage {
            Text(error).font(.footnote).foregroundStyle(RideTheme.warning)
            Button("Try again") { search.retry() }.accessibilityIdentifier("retryPlaceSearchButton")
        } else if search.hasCompletedSearch, search.suggestions.isEmpty {
            Text("No places found. Try another name or coordinates.")
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("placeSearchEmpty")
        }
    }
}
