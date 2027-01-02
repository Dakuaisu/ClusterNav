import RideCore
import SwiftUI

/// Regions to download for riding without signal: what each costs, how far it is, and what is on the phone. There is no
/// picture of them, because it would have to draw borders.
struct OfflineMapsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var removing: (id: String, name: String)?
    @State private var removingAll = false
    @State private var refusal: String?
    @State private var free: Int64?

    private var packs: OfflinePackStore { model.packs }

    var body: some View {
        @Bindable var packs = model.packs
        List {
            problems
            if packs.problem == nil, packs.installed.isEmpty {
                Section("On this iPhone") { Text("No offline regions on this iPhone.").foregroundStyle(.secondary) }
                    .listRowBackground(RideTheme.card)
            } else if !packs.installed.isEmpty { installed }
            if packs.problem == nil, !packs.isFetchingList, packs.catalogue != nil, packs.offered.isEmpty, packs.installed.isEmpty {
                Section { Text("No regions are available in this list.").foregroundStyle(.secondary) }
                    .listRowBackground(RideTheme.card)
            }
            ForEach(packs.offered, id: \.group) { group in
                Section(group.group) {
                    ForEach(group.regions) { region in
                        offeredRow(region)
                    }
                }
            }
            Section {
                LabeledContent("Offline maps", value: Format.bytes(Int64(packs.installedBytes))).accessibilityIdentifier("packsUsedLabel")
                if let free { LabeledContent("Free on this iPhone", value: Format.bytes(free)).accessibilityIdentifier("packsFreeLabel") }
                Toggle("Use mobile data", isOn: $packs.usesMobileData).accessibilityIdentifier("packsMobileDataToggle")
            } header: {
                Text("Storage")
            } footer: {
                Text("Downloads use Wi-Fi unless you allow mobile data, and wait while Low Data Mode is on. They carry on with the phone locked. Changing this doesn't affect a download that has already begun. Extra space is needed for unpacking and 200 MB spare. Opening the list tells the host your internet address; downloads also identify the selected region. Offline maps are left out of backups.")
            }
            .listRowBackground(RideTheme.card)
            credit
        }
        .rideListStyle()
        .navigationTitle("Offline maps")
        .navigationBarTitleDisplayMode(.inline)
        .task { packs.refreshCatalogue() }
        .onChange(of: packs.manifest, initial: true) { free = packs.free }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            while !Task.isCancelled {
                free = packs.free
                try? await Task.sleep(for: .seconds(10))
            }
        }
        .alert("Remove all offline maps?", isPresented: $removingAll) {
            Button("Remove all", role: .destructive) { packs.removeAll() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("All offline maps, routes and unfinished downloads are deleted from this iPhone.")
        }
        .alert("Remove \(removing?.name ?? "")?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { region in
            Button("Remove", role: .destructive) { packs.remove(region.id) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Its map and routes are deleted from this iPhone. You can download them again.")
        }
        .alert("Not downloaded", isPresented: Binding(get: { refusal != nil }, set: { if !$0 { refusal = nil } }), presenting: refusal) { _ in
            Button("OK", role: .cancel) {}
        } message: { Text($0) }
    }

    private func refuse(_ message: String?) { refusal = message }

    // MARK: Sections

    @ViewBuilder private var problems: some View {
        if let problem = packs.problem {
            Section {
                Text(problem).foregroundStyle(RideTheme.warning).accessibilityIdentifier("packsProblemLabel")
                if packs.needsRemovingAll {
                    Button("Remove all offline maps", role: .destructive) { removingAll = true }.accessibilityIdentifier("packsRemoveAllButton")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        if packs.catalogueAddress != nil {
            let message = Self.listMessage(packs.listProblem, isFetching: packs.isFetchingList, made: packs.catalogue?.generated)
            if packs.isFetchingList, packs.catalogue == nil {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Getting the list…")
                }
                .listRowBackground(RideTheme.card)
            } else if let message {
                Section {
                    Text(message).foregroundStyle(packs.catalogue == nil ? RideTheme.warning : .secondary).accessibilityIdentifier("packsListLabel")
                    if packs.listProblem != .newerApp {
                        Button("Try again") { packs.refreshCatalogue() }.accessibilityIdentifier("packsRetryListButton")
                    }
                }
                .listRowBackground(RideTheme.card)
            }
        }
    }

    private func offeredRow(_ region: PackRegion) -> some View {
        let partial = packs.manifest.pending.contains { $0.region == region.id }
        let remove: (() -> Void)? = partial ? { removing = (region.id, region.name) } : nil
        return PackRow(id: region.id, name: region.name, bytes: Self.size(region),
                       requiredSpace: Self.requiredSpace(mapBytes: region.map?.bytes ?? 0, routingBytes: region.routing?.bytes ?? 0),
                       needsNewerApp: region.needsNewerApp, refuse: refuse, remove: remove)
    }

    private var installed: some View {
        Section {
            ForEach(packs.installed) { region in
                PackRow(id: region.id, name: region.name, bytes: region.bytes, detail: Self.detail(region, packs.manifest.routing), needsNewerApp: false, refuse: refuse) {
                    removing = (region.id, region.name)
                }
            }
            if !packs.updates.isEmpty {
                Button("Update all · \(Format.bytes(Int64(packs.updateBytes)))", systemImage: "arrow.down.circle") { refuse(packs.updateAll()) }
                    .accessibilityIdentifier("packsUpdateButton")
                    .listRowBackground(RideTheme.card)
            }
        } header: {
            Text("On this iPhone")
        } footer: {
            if !packs.updates.isEmpty {
                Text("Newer maps are on the server. Routes change over for all regions together, once every download has been checked.")
            }
        }
    }

    private var credit: some View {
        Section {
            Text("Map and road data © OpenStreetMap contributors, under the Open Database License.")
            Link("openstreetmap.org/copyright", destination: URL(string: "https://www.openstreetmap.org/copyright")!).accessibilityIdentifier("osmCopyrightLink")
        } footer: {
            if let made = packs.catalogue?.generated, let day = Self.day(made) { Text("List from \(day).") }
        }
        .font(.footnote)
        .listRowBackground(RideTheme.card)
    }

    // MARK: Words

    static func size(_ region: PackRegion) -> Int { (region.map?.bytes ?? 0) + (region.routing?.bytes ?? 0) }

    static func requiredSpace(mapBytes: Int, routingBytes: Int) -> Int64 {
        Int64(mapBytes) + Int64(routingBytes) * 2 + 200_000_000
    }

    /// For Ride settings: "None", or "2 regions · 310 MB".
    static func summary(_ regions: [PackManifest.Region]) -> String {
        guard !regions.isEmpty else { return "None" }
        return "\(regions.count) \(regions.count == 1 ? "region" : "regions") · \(Format.bytes(Int64(regions.reduce(0) { $0 + $1.bytes })))"
    }

    /// "Map and routes · 214 MB · roads from 27 Dec 2026". A map alone says how old it is itself.
    static func detail(_ region: PackManifest.Region, _ routing: RoutingBuild?) -> String {
        let size = Format.bytes(Int64(region.bytes))
        guard region.routing != nil else { return ["Map", size, region.map.flatMap { day($0.build) }.map { "from \($0)" }].compactMap { $0 }.joined(separator: " · ") }
        let roads = routing.flatMap { day($0.data) }.map { "roads from \($0)" }
        return [region.map == nil ? "Routes" : "Map and routes", size, roads].compactMap { $0 }.joined(separator: " · ")
    }

    static func percent(_ received: Int, of total: Int) -> Int { total > 0 ? min(max(received * 100 / total, 0), 100) : 0 }

    /// What a region is doing. Nil when there is nothing to say beside its size.
    static func caption(_ status: PackStatus, heldBack: String?) -> String? {
        switch status {
        case .available: nil
        case .installed(let update): update ? "Ready · Update available" : "Ready"
        case .downloading(0, _): heldBack ?? "Starting…"
        case .downloading(let received, let total): ["\(percent(received, of: total))%", heldBack ?? "of \(Format.bytes(Int64(total)))"].joined(separator: heldBack == nil ? " " : " · ")
        case .stopped(let received, let total): "Stopped at \(percent(received, of: total))%"
        case .checking: "Checking…"
        case .installing: "Unpacking…"
        case .failed(let message): message
        }
    }

    static func listMessage(_ problem: OfflinePackStore.ListProblem?, isFetching: Bool, made: String?) -> String? {
        guard !isFetching, let problem else { return nil }
        if problem == .newerApp { return "This version of ClusterNav can't read the list of offline maps. Update the app." }
        guard let day = made.flatMap(day) else { return "Couldn't get the list of offline maps. Check your connection and try again." }
        return "This list is from \(day). It couldn't be refreshed just now."
    }

    /// From a date as the list writes it, or as a build is named: "2026-12-27", "2026-12-27T06:00:00Z", "20261227".
    static func day(_ text: String) -> String? {
        let digits = text.prefix { $0 != "T" }.filter(\.isNumber)
        guard digits.count == 8, let year = Int(digits.prefix(4)), let month = Int(digits.dropFirst(4).prefix(2)), let day = Int(digits.suffix(2)),
              (1...12).contains(month), (1...31).contains(day) else { return nil }
        return "\(day) \(["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][month - 1]) \(year)"
    }
}

private struct PackRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    let id: String
    let name: String
    let bytes: Int
    /// What of it is on the phone. Nil for a region that isn't.
    var detail: String?
    var requiredSpace: Int64?
    let needsNewerApp: Bool
    let refuse: (String?) -> Void
    var remove: (() -> Void)?

    private var status: PackStatus { model.packs.status(of: id) }

    var body: some View {
        // The largest letters leave no room beside each other.
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 12))
        layout {
            VStack(alignment: .leading, spacing: 4) {
                Text(name)
                if detail != nil || bytes > 0 && (status == .available || isFailed) {
                    note(detail ?? "Download \(Format.bytes(Int64(bytes)))")
                }
                if status == .available, bytes > 0, let requiredSpace {
                    note("Needs \(Format.bytes(requiredSpace)) free, including unpacking and 200 MB spare.")
                }
                if let caption = OfflineMapsView.caption(status, heldBack: model.packs.heldBack(id)) {
                    isFailed ? note(caption).foregroundStyle(RideTheme.warning) : note(caption)
                }
                if needsNewerApp { note("Needs a newer version of ClusterNav.") }
                if case .downloading(let received, let total) = status {
                    let percent = OfflineMapsView.percent(received, of: total)
                    ProgressView(value: Double(percent), total: 100).accessibilityValue("\(percent) percent")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("pack-\(id)")
            button
            if remove != nil { RowMenu(name: name) { Button("Remove", systemImage: "trash", role: .destructive) { remove?() } } }
        }
        .swipeActions {
            if let remove { Button("Remove", role: .destructive) { remove() }.tint(.red) }
        }
        .listRowBackground(RideTheme.card)
    }

    private var isFailed: Bool { if case .failed = status { true } else { false } }

    private func note(_ text: String) -> Text { Text(text).font(.footnote).foregroundStyle(.secondary) }

    @ViewBuilder private var button: some View {
        switch status {
        case .available where bytes > 0: action("Download", "packDownload", "Download \(name)") { refuse(model.packs.download(id)) }
        case .stopped: action("Download", "packDownload", "Download \(name)") { refuse(model.packs.download(id)) }
        case .downloading: action("Stop", "packStop", "Stop downloading \(name)") { model.packs.stop(id) }
        case .failed: action("Try again", "packRetry", "Try \(name) again") { refuse(model.packs.download(id)) }
        case .available, .checking, .installing, .installed: EmptyView()
        }
    }

    private func action(_ title: String, _ identifier: String, _ label: String, perform: @escaping () -> Void) -> some View {
        // Of its own: in a list a plain button would take taps anywhere in the row.
        Button(title, action: perform)
            .buttonStyle(.borderless)
            .frame(minHeight: 44)
            .accessibilityLabel(label)
            .accessibilityIdentifier("\(identifier)-\(id)")
    }
}
