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
                Text(problem).font(.footnote).foregroundStyle(.orange)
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
            Text("Follows the line in the file. Turns are worked out from its shape, so there are no road names. Sharing sends the whole line, which may begin at your home; the menu can leave out both ends.")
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
            RowShareButton(file: SharedGPX(name: route.name) { [model] in model.routeFile(route.id, withoutEnds: false) })
            RowMenu(name: route.name) {
                if route.generated == true {
                    Button("Keep this round trip", systemImage: "bookmark") { model.routes.keepGenerated(route.id) }
                        .accessibilityIdentifier("keepRoundTrip-\(route.id)")
                }
                Button("Ride it in reverse", systemImage: "arrow.uturn.backward") {
                    model.rideRoute(SavedRouteRef(id: route.id, reversed: true))
                }
                if route.canShareWithoutEnds {
                    let file = SharedGPX(name: route.name) { [model] in model.routeFile(route.id, withoutEnds: true) }
                    ShareLink(item: file, preview: file.preview) {
                        Label("Share without at least 500 m at each end", systemImage: "square.and.arrow.up")
                    }
                }
                Button("Rename", systemImage: "pencil") {
                    newName = route.name
                    renaming = true
                }
                Button("Remove", systemImage: "trash", role: .destructive) { model.deleteRoute(route.id) }
            }
        }
        .buttonStyle(.borderless)
        .swipeActions { Button("Remove", role: .destructive) { model.deleteRoute(route.id) } }
        .alert("Rename route", isPresented: $renaming) {
            TextField("Name", text: $newName)
            Button("Save") { model.routes.rename(route.id, to: newName) }
            Button("Cancel", role: .cancel) {}
        }
    }
}
