import SwiftUI
import UniformTypeIdentifiers

struct HazardPacksView: View {
    let store: HazardPackStore
    var onChange: () -> Void = {}
    @State private var packs: [InstalledHazardPack] = []
    @State private var importing = false
    @State private var removing: InstalledHazardPack?
    @State private var problem: String?
    @State private var hasUnreadable = false

    var body: some View {
        List {
            rows.listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Road alert data")
        .navigationBarTitleDisplayMode(.inline)
        .task { await refresh() }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            switch result {
            case .success(let url):
                Task {
                    do { _ = try await store.importPack(from: url); onChange(); await refresh() }
                    catch { problem = error.localizedDescription }
                }
            case .failure(let error): problem = error.localizedDescription
            }
        }
        .alert("Remove hazard data?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { pack in
            Button("Remove", role: .destructive) {
                Task {
                    do { try await store.remove(id: pack.id); onChange(); await refresh() }
                    catch { problem = error.localizedDescription }
                }
            }
            Button("Cancel", role: .cancel) { }
        } message: { pack in
            Text("Remove road alert data for \(pack.metadata.region) from this phone? The original file and offline map regions are not removed.")
        }
        .alert("Hazard data", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK", role: .cancel) { }
        } message: { Text(problem ?? "") }
    }

    private var rows: some View {
        Group {
            Section("Installed") {
                if packs.isEmpty {
                    Text("No road alert data installed.").foregroundStyle(.secondary)
                } else {
                    ForEach(packs) { pack in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(pack.metadata.region).font(.headline)
                            Text("\(pack.metadata.sourceDate) · \(pack.metadata.count) places · \(ByteCountFormatter.string(fromByteCount: pack.bytes, countStyle: .file))")
                                .font(.caption).foregroundStyle(.secondary)
                            Button("Remove", role: .destructive) { removing = pack }
                                .accessibilityIdentifier("removeHazardPackButton")
                        }
                    }
                }
            }
            if hasUnreadable {
                Section {
                    Button("Remove unreadable data", role: .destructive) {
                        Task {
                            do { try await store.removeUnreadable(); onChange(); await refresh() }
                            catch { problem = error.localizedDescription }
                        }
                    }
                } footer: {
                    Text("Some hazard data on this phone can't be read. Remove it and import it again.")
                }
            }
            Section {
                Button("Import hazard data") { importing = true }
                    .accessibilityIdentifier("importHazardPackButton")
            } footer: {
                Text("Choose a road alert pack from Files. It is separate from offline map regions. The original stays where it is.")
            }
            Section {
                Text("© OpenStreetMap contributors")
                    .accessibilityIdentifier("hazardAttribution")
                Text("Each pack shows the data's date. Not every speed breaker or camera is mapped.")
                    .font(.footnote).foregroundStyle(.secondary)
                    .accessibilityIdentifier("hazardCoverageNote")
            }
        }
    }

    private func refresh() async {
        do {
            packs = try await store.installedPacks()
            hasUnreadable = try await !store.unreadablePacks().isEmpty
        }
        catch { problem = error.localizedDescription }
    }
}
