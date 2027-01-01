import MapKit
import RideCore
import SwiftUI
import UniformTypeIdentifiers

/// GPX routes on the Ride tab: import, ride either way, rename and remove.
struct SavedRoutesSection: View {
    @Environment(AppModel.self) private var model
    @State private var importing = false
    @State private var confirmingDiscard = false

    var body: some View {
        Section {
            ForEach(model.routes.routes) { SavedRouteRow(route: $0) }
            Button("Import a GPX file", systemImage: "square.and.arrow.down") { importing = true }
                .accessibilityIdentifier("importGPXButton")
                .fileImporter(isPresented: $importing, allowedContentTypes: [SharedGPX.type, .xml]) { result in
                    Task { await model.importRoute(from: result) }
                }
            if let message = model.routeMessage, message != model.routes.problem {
                Text(message).font(.footnote).foregroundStyle(.secondary)
                    .accessibilityIdentifier("routeMessage")
            }
            if let problem = model.routes.problem {
                Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                    .accessibilityIdentifier("routesProblem")
            }
            if model.routes.isDiscardable {
                Button("Discard saved routes", role: .destructive) { confirmingDiscard = true }
                    .alert("Discard the saved routes?", isPresented: $confirmingDiscard) {
                        Button("Discard", role: .destructive) { model.routes.discardStored() }
                        Button("Cancel", role: .cancel) {}
                    } message: {
                        Text("They can't be read by this version.")
                    }
            }
        } header: {
            Text("GPX routes")
        } footer: {
            Text("Follows the line in the file. Turns are worked out from its shape, so there are no road names. Review what to include before sharing a route.")
        }
    }

    static func detail(_ route: SavedRoute) -> String {
        var distance = Format.distance(route.distanceMetres)
        if let climb = route.elevation?.ascent, climb >= 50 { distance += " · \(Format.metres(climb)) of climbing" }
        if let count = route.waypoints?.count, count > 0 { distance += " · \(count) \(count == 1 ? "pin" : "pins")" }
        return route.longestGapMetres > 500
            ? "\(distance) · has a \(Format.distance(route.longestGapMetres)) gap with no road shown" : distance
    }
}

/// Asks for a new name itself, for the same reason as `FavouriteRow`.
private struct SavedRouteRow: View {
    @Environment(AppModel.self) private var model
    let route: SavedRoute
    @State private var renaming = false
    @State private var newName = ""
    @State private var reviewingShare = false

    var body: some View {
        HStack {
            Button {
                model.rideRoute(SavedRouteRef(id: route.id))
            } label: {
                HStack(spacing: 12) {
                    Image(systemName: "point.bottomleft.forward.to.point.topright.scurvepath.fill")
                        .foregroundStyle(.tint)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(route.name).foregroundStyle(Color.primary)
                        Text(SavedRoutesSection.detail(route)).font(.caption).foregroundStyle(Color.secondary)
                    }
                    .multilineTextAlignment(.leading)
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .accessibilityIdentifier("route-\(route.name)")
            Button { reviewingShare = true } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.title3)
                    .frame(width: RideTheme.parkedTarget, height: RideTheme.parkedTarget)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("Share \(route.name)")
            .accessibilityIdentifier("share-\(route.name)")
            RowMenu(name: route.name) {
                if route.generated == true {
                    Button("Keep this round trip", systemImage: "bookmark") { model.routes.keepGenerated(route.id) }
                        .accessibilityIdentifier("keepRoundTrip-\(route.id)")
                }
                Button("Ride it in reverse", systemImage: "arrow.uturn.backward") {
                    model.rideRoute(SavedRouteRef(id: route.id, reversed: true))
                }
                Button("Review sharing options", systemImage: "square.and.arrow.up") { reviewingShare = true }
                Button("Rename", systemImage: "pencil") {
                    newName = route.name
                    renaming = true
                }
                Button("Remove", systemImage: "trash", role: .destructive) { model.deleteRoute(route.id) }
            }
        }
        .buttonStyle(.borderless)
        .sheet(isPresented: $reviewingShare) { SavedRouteShareReview(route: route) }
        .swipeActions { Button("Remove", role: .destructive) { model.deleteRoute(route.id) } }
        .alert("Rename route", isPresented: $renaming) {
            TextField("Name", text: $newName)
            Button("Save") { model.routes.rename(route.id, to: newName) }
            Button("Cancel", role: .cancel) {}
        }
    }
}

struct SavedRouteShareReview: View {
    typealias Selection = (points: [Coordinate], gaps: [Int], waypoints: [RouteWaypoint])

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let route: SavedRoute
    @State private(set) var hideEnds: Bool
    @State private var canHideEnds: Bool?
    @State private var preview: Selection?
    @State private var exported: String?
    @State private var routeUnavailable = false

    init(route: SavedRoute) {
        self.route = route
        _hideEnds = State(initialValue: route.canShareWithoutEnds)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("What the file contains") {
                    Text("The GPX contains the route name, line coordinates and included pins. It does not contain recorded ride times or measurements.")
                }
                Section("Choose what to share") {
                    if routeUnavailable {
                        Text("This route can't be read, so it can't be shared.")
                    } else if let canHideEnds {
                        if canHideEnds {
                            Picker("Route", selection: Binding(get: { hideEnds }, set: { choice in
                                hideEnds = choice
                                updatePreview(hidingEnds: choice)
                            })) {
                                Text("Hide at least 500 m around both ends").tag(true)
                                Text("Share the whole route").tag(false)
                            }
                            .pickerStyle(.inline)
                            .accessibilityIdentifier("routeShareChoice")
                        } else {
                            Text("Too little of this route remains to hide both ends. Only the whole route can be shared.")
                        }
                        Text("Hiding the ends does not make the route anonymous. Its name, pins and remaining shape can still reveal places.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    } else {
                        ProgressView("Checking the route…")
                    }
                }
                if let preview {
                    Section("Preview of the file") {
                        Map(initialPosition: .automatic) {
                            ForEach(Array(Self.segments(points: preview.points, gaps: preview.gaps).enumerated()), id: \.offset) { _, segment in
                                if segment.count > 1 {
                                    MapPolyline(coordinates: segment.map(Self.mapCoordinate))
                                        .stroke(RideTheme.cobalt, lineWidth: 4)
                                } else if let point = segment.first {
                                    Marker("Route point", coordinate: Self.mapCoordinate(point))
                                }
                            }
                            ForEach(Array(preview.waypoints.enumerated()), id: \.offset) { _, pin in
                                Marker(pin.title, coordinate: Self.mapCoordinate(pin.at))
                            }
                        }
                        .id(hideEnds)
                        .frame(height: 200)
                        .allowsHitTesting(false)
                        .accessibilityLabel("Map of the route and pins included in the file")
                        Text("\(preview.points.count) route points · \(preview.waypoints.count) \(preview.waypoints.count == 1 ? "pin" : "pins")")
                        ForEach(Array(preview.waypoints.enumerated()), id: \.offset) { _, pin in Text(pin.title) }
                        ShareLink(item: file, preview: file.preview) {
                            Label("Share GPX", systemImage: "square.and.arrow.up")
                        }
                        .accessibilityIdentifier("confirmRouteShare")
                    }
                }
            }
            .rideListStyle()
            .navigationTitle("Share route")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
            .onAppear {
                guard let followed = model.routes.followed(SavedRouteRef(id: route.id)) else {
                    routeUnavailable = true
                    return
                }
                let available = Self.selection(for: followed, hidingEnds: true) != nil
                hideEnds = available
                updatePreview(hidingEnds: available)
                canHideEnds = available
            }
        }
    }

    private var file: SharedGPX {
        let text = exported
        return SharedGPX(name: route.name) { text }
    }

    private func updatePreview(hidingEnds: Bool) {
        guard let followed = model.routes.followed(SavedRouteRef(id: route.id)),
              let selected = Self.selection(for: followed, hidingEnds: hidingEnds) else {
            preview = nil
            exported = nil
            routeUnavailable = true
            return
        }
        exported = GPXExport.route(name: route.name, points: selected.points, gaps: selected.gaps, waypoints: selected.waypoints)
        preview = selected
    }

    static func selection(for route: FollowedRoute, hidingEnds: Bool) -> Selection? {
        if hidingEnds {
            return GPXExport.withoutEnds(route.line.points, gaps: route.line.gaps, waypoints: route.waypoints, of: route.ref.id)
        }
        return (route.line.points, route.line.gaps, route.waypoints)
    }

    static func segments(points: [Coordinate], gaps: [Int]) -> [[Coordinate]] {
        let breaks = Set(gaps)
        var result: [[Coordinate]] = []
        for (index, point) in points.enumerated() {
            if result.isEmpty || breaks.contains(index) { result.append([]) }
            result[result.count - 1].append(point)
        }
        return result
    }

    private static func mapCoordinate(_ point: Coordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)
    }
}
