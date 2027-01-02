import Foundation
import Observation
import OSLog
import RideCore

enum PackStatus: Equatable, Sendable {
    case available
    case downloading(received: Int, of: Int)
    case stopped(received: Int, of: Int)
    case checking
    case installing
    case installed(update: Bool)
    case failed(String)
}

struct InstalledMap: Equatable, Sendable {
    let region: String
    let file: URL
    let minZoom: Int
    let maxZoom: Int
}

enum PackNetwork: Equatable, Sendable { case offline, online, expensive, constrained }

/// Offline maps: what a host offers, what is on its way, and what is installed. It answers the router and the map without
/// a network, and it can be stopped at any moment, because the manifest is saved after the files it names are in place and
/// before the files it no longer names are deleted.
@MainActor
@Observable
final class OfflinePackStore {
    typealias Fetch = @MainActor (_ list: URL, _ answer: @escaping @MainActor (Data?) -> Void) -> Void

    enum ListProblem: Equatable { case unreachable, unreadable, newerApp }

    private(set) var manifest = PackManifest()
    private(set) var catalogue: PackCatalogue?
    /// Why nothing can be done with what is installed.
    private(set) var problem: String?
    private(set) var listProblem: ListProblem?
    private(set) var isFetchingList = false
    var network = PackNetwork.online
    var usesMobileData: Bool {
        didSet {
            defaults.set(usesMobileData, forKey: Self.mobileDataKey)
            if usesMobileData != oldValue { restartWhatHasNotBegun() }
        }
    }

    /// Where the list is. Nil in a build that names no server.
    @ObservationIgnored var catalogueAddress: URL?
    @ObservationIgnored var onMapPacksChange: (() -> Void)?
    /// The map library keeps the beginning of a file it has opened, so one of those is only deleted by the next launch.
    @ObservationIgnored var isMapFileOpen: (URL) -> Bool = { _ in false }
    /// Routing tiles are only changed while no engine reads them. The app puts the router's own way here.
    @ObservationIgnored var changeRoutingTiles: (@escaping @Sendable () -> Void, @escaping @MainActor () -> Void) -> Void

    private enum Busy { case checking, installing }
    private var busy: [String: Busy] = [:]
    private var progress: [String: Int] = [:]
    private var stopped: Set<String> = []
    private var failures: [String: String] = [:]
    /// Files that the transfers were asked for and haven't brought yet.
    @ObservationIgnored private var underWay: Set<String> = []
    @ObservationIgnored private var resumed: Set<String> = []
    /// What of a region has come since its other part was asked for, for the share that is done.
    private var finished: [String: Int] = [:]
    /// What the router is told. Ahead of the manifest for as long as a change takes.
    @ObservationIgnored private var routable: PackManifest
    /// Unpacked for a build that isn't in use yet.
    @ObservationIgnored private var assembled: [String: PackManifest.Routing] = [:]
    /// One at a time: each works out its target from what the one before it left.
    @ObservationIgnored private var routingJobs: [@MainActor () -> Void] = []
    @ObservationIgnored private var isRoutingBusy = false
    @ObservationIgnored private var isBlocked = false
    @ObservationIgnored private var hasStarted = false
    @ObservationIgnored private var whenIdle: [@MainActor () -> Void] = []

    @ObservationIgnored let folder: PackFolder
    @ObservationIgnored private let file: RecordFile<PackManifest>
    @ObservationIgnored private let listFile: RecordFile<PackCatalogue>
    @ObservationIgnored private let transfers: PackTransfers
    @ObservationIgnored private let work: OnDeviceExecutor
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let fetch: Fetch
    /// Nil when it isn't known, and then a download goes ahead.
    @ObservationIgnored private let freeBytes: @MainActor (URL) -> Int64?

    private static let mobileDataKey = "packsUseMobileData"
    private static let log = Logger(subsystem: "com.n250ride", category: "packs")
    static let queue = OnDeviceExecutor.queue("com.n250ride.packs", qos: .utility)

    static let updateFirst = "Update the regions you have first. Routes only work across regions from the same build."
    static let notSaved = "Couldn't save the download on this phone."
    nonisolated private static let damaged = "The download was damaged and has been deleted. Try again."
    nonisolated private static let noMap = "This isn't a map ClusterNav can read. It has been deleted."
    private static let notUnpacked = "The routes for this region couldn't be unpacked. Try again."
    private static let gone = "This file is no longer on the server. Open the list again."

    init(directory: URL, defaults: UserDefaults = .standard, transfers: PackTransfers = NoPackTransfers(), work: OnDeviceExecutor = OfflinePackStore.queue,
         fetch: @escaping Fetch = OfflinePackStore.fetchList, freeBytes: @escaping @MainActor (URL) -> Int64? = OfflinePackStore.room) {
        folder = PackFolder(storage: directory)
        file = RecordFile(directory: folder.root, name: "manifest.json", schemaVersion: 1, maxBytes: 1_000_000)
        listFile = RecordFile(directory: folder.root, name: "catalog.json", schemaVersion: 1, maxBytes: 2_500_000)
        self.transfers = transfers
        self.work = work
        self.defaults = defaults
        self.fetch = fetch
        self.freeBytes = freeBytes
        usesMobileData = defaults.bool(forKey: Self.mobileDataKey)
        routable = PackManifest()
        changeRoutingTiles = { [work] change, done in work.work { change(); work.deliver(done) } }
        read()
        transfers.onProgress = { [weak self] file, received, _ in self?.received(file, Int(received)) }
        transfers.onFinished = { [weak self] in self?.arrived($0, at: $1) }
        transfers.onFailed = { [weak self] in self?.failed($0, $1, $2) }
    }

    private func read() {
        do {
            manifest = try file.load() ?? PackManifest()
            (isBlocked, problem) = (false, nil)
        } catch {
            isBlocked = true
            problem = file.isUnavailable ? "Offline maps can't be opened right now. \(StoreError.triedAgain)" : "Offline maps can't be read. Remove them to download again."
        }
        routable = manifest
        catalogue = (try? listFile.load()) ?? nil
    }

    /// After the first unlock, or when the disk answers again.
    func reopen() {
        guard file.isUnavailable else { return }
        read()
        if !isBlocked, hasStarted { finishWhatWasInterrupted() }
    }

    @discardableResult
    private func save() -> Bool {
        do {
            try? folder.make(folder.root)
            try file.save(manifest)
            return true
        } catch {
            Self.log.error("the list of installed packs was not saved")
            return false
        }
    }

    // MARK: For the router and the map

    /// The first region whose map has this place, by name of its id: near a border the answer stays the same.
    func installedMap(covering place: Coordinate) -> InstalledMap? {
        manifest.regions.lazy.filter { $0.cells.contains(place) }.compactMap { [folder] region in
            region.map.map { InstalledMap(region: region.id, file: folder.map($0.file), minZoom: $0.minZoom, maxZoom: $0.maxZoom) }
        }.first
    }

    // MARK: For the screen

    var isOffered: Bool { catalogueAddress != nil || !manifest.regions.isEmpty || problem != nil }
    var needsRemovingAll: Bool { isBlocked && !file.isUnavailable }
    /// A region that is being fetched for the first time isn't among them until both of its files are here.
    var installed: [PackManifest.Region] {
        manifest.regions.filter { region in
            !manifest.pending.contains { $0.region == region.id && ($0.part == .map ? region.map == nil : region.routing == nil) }
        }.sorted { $0.name < $1.name }
    }
    var installedBytes: Int { manifest.regions.reduce(0) { $0 + $1.bytes } }
    var free: Int64? { freeBytes(folder.root.deletingLastPathComponent()) }

    /// The regions that aren't installed, under the headings that the list gives them.
    var offered: [(group: String, regions: [PackRegion])] {
        let mine = Set(installed.map(\.id))
        let rest = Dictionary(grouping: (catalogue?.regions ?? []).filter { !mine.contains($0.id) }, by: \.group)
        return rest.sorted { $0.key < $1.key }.map { ($0.key, $0.value.sorted { $0.name < $1.name }) }
    }

    func status(of region: String) -> PackStatus {
        if let failure = failures[region] { return .failed(failure) }
        let parts = manifest.pending.filter { $0.region == region }
        if !parts.isEmpty {
            let total = parts.reduce(finished[region] ?? 0) { $0 + $1.bytes }
            if parts.contains(where: { busy[$0.file] == .installing }) { return .installing }
            if parts.contains(where: { busy[$0.file] == .checking }) { return .checking }
            let left = parts.reduce(0) { $0 + ($1.isVerified ? 0 : $1.bytes - min(progress[$1.file] ?? $1.received, $1.bytes)) }
            return stopped.contains(region) ? .stopped(received: total - left, of: total) : .downloading(received: total - left, of: total)
        }
        return manifest.regions.contains { $0.id == region } ? .installed(update: !missing(for: region).isEmpty) : .available
    }

    /// Why nothing may be coming in. iOS doesn't say so itself.
    static func heldBack(_ network: PackNetwork, mobileData: Bool) -> String? {
        switch network {
        case .online: nil
        case .offline: "Waiting for a connection"
        case .constrained: "Waiting. Low Data Mode is on."
        case .expensive: mobileData ? nil : "Waiting for Wi-Fi"
        }
    }

    func heldBack(_ region: String) -> String? {
        let allowed = manifest.pending.first { $0.region == region && !$0.isVerified }?.mobileData ?? usesMobileData
        return Self.heldBack(network, mobileData: allowed)
    }

    // MARK: The list

    static let fetchList: Fetch = { address, answer in
        if address.isFileURL { return answer(try? Data(contentsOf: address)) }
        Task { @MainActor in
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForResource = 20
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            let session = URLSession(configuration: configuration)
            defer { session.finishTasksAndInvalidate() }
            guard let (bytes, response) = try? await session.bytes(from: address), (response as? HTTPURLResponse)?.statusCode == 200 else { return answer(nil) }
            var data = Data()
            do {
                for try await byte in bytes {
                    data.append(byte)
                    // More than any list has; it is refused as too large.
                    if data.count > 2_000_000 { break }
                }
            } catch { return answer(nil) }
            answer(data)
        }
    }

    /// Only while the rider has the list open: the server doesn't hear from anybody else.
    func refreshCatalogue() {
        guard let address = catalogueAddress, !isFetchingList else { return }
        isFetchingList = true
        fetch(address) { [weak self] data in
            guard let self else { return }
            isFetchingList = false
            guard let data else { return listProblem = .unreachable }
            let list: PackCatalogue
            do throws(PackCatalogueProblem) {
                list = try PackCatalogue.read(data)
            } catch {
                return listProblem = if case .unknownSchema = error { .newerApp } else { .unreadable }
            }
            (catalogue, listProblem) = (list, nil)
            // With its mark for backups, before a file makes the folder without one.
            try? folder.make(folder.root)
            try? listFile.replace(with: list)
            dropWhatIsNoLongerOffered(by: list)
        }
    }

    private func dropWhatIsNoLongerOffered(by list: PackCatalogue) {
        let named = Set(list.regions.flatMap { [$0.map?.file, $0.routing?.file] }.compactMap { $0 })
        let old = manifest.pending.filter { !named.contains($0.file) }
        guard !old.isEmpty else { return }
        old.forEach(cancel)
        save()
        // Of a build that was overtaken before it was whole.
        let inUse = manifest.routing?.build
        for build in Set(old.compactMap { $0.part == .routing ? $0.routing?.build : nil }) where build != inUse && !manifest.pending.contains(where: { $0.routing?.build == build && $0.part == .routing }) {
            work.work { [folder] in PackFolder.delete(folder.build(build)) }
        }
    }

    // MARK: Downloading

    /// What the list has for this region and the phone hasn't.
    private func missing(for id: String) -> [PackManifest.Part] {
        guard let source = catalogue?.regions.first(where: { $0.id == id }) else { return [] }
        let mine = manifest.regions.first { $0.id == id }
        var parts: [PackManifest.Part] = []
        if let map = source.map, mine?.map?.file != map.file { parts.append(.map) }
        if source.routing != nil, let build = catalogue?.routing?.build, mine?.routing == nil || manifest.routing?.build != build, canChange(to: build) {
            parts.append(.routing)
        }
        return parts
    }

    /// A newer build replaces the old one as a whole, so it has to have every region that is installed.
    private func canChange(to build: String) -> Bool {
        guard manifest.routing?.build != build else { return true }
        let offered = Set((catalogue?.regions ?? []).filter { $0.routing != nil }.map(\.id))
        return manifest.regions.allSatisfy { $0.routing == nil || offered.contains($0.id) }
    }

    /// Nil when it has begun, or else why it hasn't.
    func download(_ id: String) -> String? {
        guard !isBlocked else { return problem }
        let begun = manifest.pending.filter { $0.region == id && !$0.isVerified && busy[$0.file] == nil && !underWay.contains($0.file) }
        if !begun.isEmpty {
            if let refusal = noRoom(for: begun) { return refusal }
            begun.forEach(begin)
            save()
            return nil
        }
        guard let list = catalogue, let source = list.regions.first(where: { $0.id == id }) else { return Self.gone }
        let build = manifest.routing?.build ?? manifest.pending.first { $0.part == .routing }?.routing?.build
        if source.routing != nil, let build, list.routing?.build != build {
            guard manifest.regions.contains(where: { $0.id == id && $0.routing != nil }) else { return Self.updateFirst }
            if assembled[source.routing?.file ?? ""] != nil { changeBuildIfComplete(); return failures[id] }
        }
        return queue([(source, missing(for: id))])
    }

    var updates: [PackRegion] {
        let mine = Set(installed.map(\.id)), underWay = Set(manifest.pending.map(\.region))
        return (catalogue?.regions ?? []).filter { mine.contains($0.id) && !underWay.contains($0.id) && !missing(for: $0.id).isEmpty }
    }

    var updateBytes: Int { updates.reduce(0) { $0 + size($1, missing(for: $1.id)) } }

    /// Routes change over for all regions together, once the last file has been checked.
    func updateAll() -> String? {
        guard !isBlocked else { return problem }
        return queue(updates.map { ($0, missing(for: $0.id)) })
    }

    private func size(_ source: PackRegion, _ parts: [PackManifest.Part]) -> Int {
        parts.reduce(0) { $0 + (($1 == .map ? source.map?.bytes : source.routing?.bytes) ?? 0) }
    }

    private func queue(_ wanted: [(source: PackRegion, parts: [PackManifest.Part])]) -> String? {
        guard let list = catalogue, let address = catalogueAddress else { return Self.gone }
        var pending: [PackManifest.Pending] = []
        for (source, parts) in wanted {
            for part in parts {
                guard let name = part == .map ? source.map?.file : source.routing?.file, !manifest.pending.contains(where: { $0.file == name }) else { continue }
                pending.append(.init(source: source, part: part, routing: list.routing, address: list.address(of: name, catalogue: address), mobileData: usesMobileData))
            }
        }
        guard !pending.isEmpty else { return nil }
        if let refusal = noRoom(for: pending) { return refusal }
        manifest.pending += pending
        guard save() else {
            manifest.pending.removeAll { entry in pending.contains { $0.file == entry.file } }
            return Self.notSaved
        }
        pending.forEach { failures[$0.region] = nil }
        pending.forEach(begin)
        return nil
    }

    /// What iOS would make free for something the person asked for. The only place where the app asks.
    static func room(at folder: URL) -> Int64? {
        (try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage
    }

    /// An archive and what is unpacked from it are there together for a moment, and the phone needs some air.
    private static let spare = 200_000_000

    private func noRoom(for pending: [PackManifest.Pending]) -> String? {
        let names = Set(pending.map(\.file))
        let others = manifest.pending.filter { !names.contains($0.file) && assembled[$0.file] == nil && (!stopped.contains($0.region) || underWay.contains($0.file) || busy[$0.file] != nil) }
        var needed = Int64(Self.spare)
        for part in pending + others {
            let resuming = part.mobileData == usesMobileData && exists(folder.resume(part.file))
            let received = underWay.contains(part.file) ? progress[part.file] ?? part.received : (resuming ? part.received : 0)
            if !part.isVerified { needed += Int64(max(0, part.bytes - received)) }
            if part.part == .routing { needed += Int64(part.bytes) }
        }
        guard let free, free < needed else { return nil }
        return "Not enough free space. This needs \(Format.bytes(needed)) and \(Format.bytes(free)) is free."
    }

    private func begin(_ part: PackManifest.Pending) {
        stopped.remove(part.region)
        failures[part.region] = nil
        underWay.insert(part.file)
        // Resume data embeds the original request, including its cellular policy.
        let resume = part.mobileData == usesMobileData ? try? Data(contentsOf: folder.resume(part.file)) : nil
        PackFolder.delete(folder.resume(part.file))
        change(part.file) { entry in
            entry.mobileData = usesMobileData
            if resume == nil { entry.received = 0 }
        }
        progress[part.file] = resume == nil ? 0 : part.received
        if resume == nil { resumed.remove(part.file) } else { resumed.insert(part.file) }
        Self.log.info("download of \(part.file, privacy: .public) begins, \(part.bytes) bytes")
        transfers.start(part.file, from: part.address, bytes: Int64(part.bytes), mobileData: usesMobileData, resumeData: resume)
    }

    func stop(_ id: String) {
        stopped.insert(id)
        for part in manifest.pending where part.region == id && !part.isVerified && busy[part.file] == nil {
            underWay.remove(part.file)
            transfers.stop(part.file) { [weak self] data in
                guard let self, stopped.contains(id), entry(part.file)?.mobileData == part.mobileData else { return }
                keep(data, of: part.file)
            }
        }
    }

    private func keep(_ resumeData: Data?, of name: String) {
        // It may have been asked for again in the meantime.
        guard entry(name) != nil, !underWay.contains(name) else { return }
        if let resumeData, (try? folder.make(folder.downloads)) != nil, (try? resumeData.write(to: folder.resume(name), options: .atomic)) != nil {
            try? PackFolder.protect(folder.resume(name))
            change(name) { $0.received = progress[name] ?? 0 }
        } else {
            change(name) { $0.received = 0 }
            progress[name] = 0
        }
        save()
    }

    /// The rule about mobile data is fixed when a download begins. One that has received nothing can begin again under the new one.
    private func restartWhatHasNotBegun() {
        for part in manifest.pending where !part.isVerified && busy[part.file] == nil && !stopped.contains(part.region) && (progress[part.file] ?? part.received) == 0 {
            underWay.remove(part.file)
            transfers.stop(part.file) { [weak self] _ in
                guard let self, let part = entry(part.file), !underWay.contains(part.file), !stopped.contains(part.region), busy[part.file] == nil, !part.isVerified else { return }
                begin(part)
                save()
            }
        }
    }

    // MARK: Transfers

    private func entry(_ name: String) -> PackManifest.Pending? { manifest.pending.first { $0.file == name } }

    private func change(_ name: String, _ change: (inout PackManifest.Pending) -> Void) {
        guard let index = manifest.pending.firstIndex(where: { $0.file == name }) else { return }
        change(&manifest.pending[index])
    }

    private func received(_ name: String, _ bytes: Int) {
        guard entry(name) != nil else { return }
        progress[name] = bytes
    }

    private func arrived(_ name: String, at place: URL) {
        guard let part = entry(name), !part.isVerified, busy[name] == nil else { return PackFolder.delete(place) }
        underWay.remove(name)
        do {
            try folder.move(place, to: folder.download(name))
        } catch {
            return fail(part, Self.notSaved)
        }
        PackFolder.delete(folder.resume(name))
        progress[name] = part.bytes
        check(part)
    }

    private func failed(_ name: String, _ failure: PackTransferFailure, _ resumeData: Data?) {
        guard let part = entry(name), busy[name] == nil, !part.isVerified else { return }
        underWay.remove(name)
        switch failure {
        case .connection:
            // It can go on from where it was.
            keep(resumeData, of: name)
            stopped.insert(part.region)
            failures[part.region] = "The download stopped. Try again when you have a connection."
        case .gone: fail(part, Self.gone)
        case .noSpace: fail(part, Self.notSaved)
        case .refused(let code):
            Self.log.error("the server answered \(code) for \(name, privacy: .public)")
            // GitHub's signed addresses last an hour, and resume data holds the old one.
            if resumed.contains(name) {
                begin(part)
                save()
            } else {
                fail(part, "The download failed. Try again.")
            }
        case .other: fail(part, "The download failed. Try again.")
        }
    }

    /// Nothing of this file is kept. What else was asked for with it goes on.
    private func fail(_ part: PackManifest.Pending, _ message: String) {
        cancel(part)
        failures[part.region] = message
        save()
        settle()
    }

    private func cancel(_ part: PackManifest.Pending) {
        if underWay.remove(part.file) != nil { transfers.stop(part.file) { _ in } }
        manifest.pending.removeAll { $0.file == part.file }
        (progress[part.file], busy[part.file], assembled[part.file]) = (nil, nil, nil)
        if !manifest.pending.contains(where: { $0.region == part.region }) {
            stopped.remove(part.region)
            finished[part.region] = nil
        }
        PackFolder.delete(folder.resume(part.file))
        PackFolder.delete(folder.download(part.file))
    }

    // MARK: Checking and installing

    private func check(_ part: PackManifest.Pending) {
        busy[part.file] = .checking
        work.work { [weak self, folder, work] in
            let flaw = Self.flaw(in: part, at: folder.download(part.file))
            work.deliver { [weak self] in
                guard let self else { return }
                guard entry(part.file) != nil else {
                    PackFolder.delete(folder.download(part.file))
                    return settle()
                }
                busy[part.file] = nil
                if let flaw { return fail(part, flaw) }
                change(part.file) { $0.isVerified = true }
                save()
                install(part)
            }
        }
    }

    nonisolated private static func flaw(in part: PackManifest.Pending, at file: URL) -> String? {
        guard PackFolder.size(file) == part.bytes, (try? FileDigest.sha256(of: file)) == part.sha256 else { return damaged }
        guard part.part == .map, let map = part.source.map else { return nil }
        let handle = try? FileHandle(forReadingFrom: file)
        defer { try? handle?.close() }
        guard let start = try? handle?.read(upToCount: MapPackHeader.length), let header = MapPackHeader(start), header.minZoom == map.minZoom, header.maxZoom == map.maxZoom,
              header.dataEnd <= UInt64(part.bytes) else { return noMap }
        return nil
    }

    private func install(_ part: PackManifest.Pending) {
        busy[part.file] = .installing
        guard part.part == .map else { return routingJob { [weak self] in self?.unpack(part) } }
        work.work { [weak self, folder, work] in
            let isMoved = (try? folder.move(folder.download(part.file), to: folder.map(part.file))) != nil
            work.deliver { [weak self] in
                guard let self else { return }
                guard entry(part.file) != nil else {
                    PackFolder.delete(folder.map(part.file))
                    return settle()
                }
                isMoved ? adoptMap(part) : fail(part, Self.notSaved)
            }
        }
    }

    private func adoptMap(_ part: PackManifest.Pending) {
        guard let map = part.source.map else { return }
        let old = manifest.regions.first { $0.id == part.region }?.map?.file
        manifest.update(part.source) { $0.map = .init(file: map.file, build: map.build, bytes: map.bytes, minZoom: map.minZoom, maxZoom: map.maxZoom) }
        done(part)
        if let old, old != map.file { deleteMap(old) }
        onMapPacksChange?()
    }

    private func done(_ part: PackManifest.Pending) {
        manifest.pending.removeAll { $0.file == part.file }
        (progress[part.file], busy[part.file], assembled[part.file]) = (nil, nil, nil)
        let isLast = !manifest.pending.contains { $0.region == part.region }
        finished[part.region] = isLast ? nil : (finished[part.region] ?? 0) + part.bytes
        if !save() { failures[part.region] = Self.notSaved }
        Self.log.info("\(part.file, privacy: .public) is installed")
        settle()
    }

    private func deleteMap(_ name: String) {
        let place = folder.map(name)
        guard !isMapFileOpen(place) else { return }
        work.work { PackFolder.delete(place) }
    }

    // MARK: Routing tiles

    private func routingJob(_ job: @escaping @MainActor () -> Void) {
        routingJobs.append(job)
        nextRoutingJob()
    }

    private func nextRoutingJob() {
        guard !isRoutingBusy, !routingJobs.isEmpty else { return settle() }
        isRoutingBusy = true
        routingJobs.removeFirst()()
    }

    private func endRoutingJob() {
        isRoutingBusy = false
        nextRoutingJob()
    }

    private func unpack(_ part: PackManifest.Pending) {
        guard entry(part.file) != nil, let build = part.routing?.build else { return endRoutingJob() }
        work.work { [weak self, folder, work] in
            let staged = folder.staging(part.region, build)
            PackFolder.delete(staged)
            let result = Result { () throws -> [TileArchive.Tile] in
                try folder.make(staged)
                return try TileArchive.unpack(folder.download(part.file), into: staged, finish: PackFolder.protect)
            }
            work.deliver { [weak self] in self?.unpacked(part, build, result) }
        }
    }

    private func unpacked(_ part: PackManifest.Pending, _ build: String, _ result: Result<[TileArchive.Tile], Error>) {
        guard entry(part.file) != nil, let routing = part.source.routing, let source = part.routing else {
            work.work { [folder] in PackFolder.delete(folder.staging(part.region, build)) }
            return endRoutingJob()
        }
        guard case .success(let tiles) = result, tiles.count == routing.tiles else {
            work.work { [folder] in PackFolder.delete(folder.staging(part.region, build)) }
            if case .failure(let error) = result { fail(part, error as? TileArchive.Problem == .storage ? Self.notSaved : Self.notUnpacked) } else { fail(part, Self.notUnpacked) }
            return endRoutingJob()
        }
        let installed = PackManifest.Routing(bytes: routing.bytes, tiles: tiles.count, largestTile: tiles.map(\.bytes).max() ?? 0, probe: routing.probe)
        let move: @Sendable () -> Void = { [folder] in try? folder.install(tiles, of: part.region, build) }
        if let mine = manifest.routing, mine.build != build {
            // Nothing reads that build yet.
            work.work { [weak self, work] in
                move()
                work.deliver { [weak self] in self?.assembled(part, build, installed) }
            }
            return
        }
        var target = manifest
        target.routing = source
        target.update(part.source) { $0.routing = installed }
        changeRouting(to: target, move) { [weak self] in
            guard let self else { return }
            if exists(folder.list(part.region, build)), entry(part.file) != nil {
                adoptRouting(part, installed)
            } else {
                routerGoesBack()
                // Given up while its tiles were moved in: they go again.
                if entry(part.file) != nil { fail(part, Self.notSaved) } else { removeRouting(part.region, build) }
            }
            endRoutingJob()
        }
    }

    private func adoptRouting(_ part: PackManifest.Pending, _ installed: PackManifest.Routing) {
        manifest.routing = part.routing
        manifest.update(part.source) { $0.routing = installed }
        routable = manifest
        done(part)
        work.work { [folder] in PackFolder.delete(folder.download(part.file)) }
    }

    private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

    /// The router reads its tiles after the change and asks what they are, so it has to hear the target by then.
    private func changeRouting(to target: PackManifest, _ change: @escaping @Sendable () -> Void, _ done: @escaping @MainActor () -> Void) {
        routable = target
        changeRoutingTiles(change, done)
    }

    private func routerGoesBack() {
        routable = manifest
        changeRoutingTiles({}, {})
    }

    // MARK: A newer build for all regions

    private func assembled(_ part: PackManifest.Pending, _ build: String, _ installed: PackManifest.Routing) {
        if entry(part.file) == nil {
            removeAssembled(part.region, build)
        } else if exists(folder.list(part.region, build)) {
            assembled[part.file] = installed
            busy[part.file] = nil
            changeBuildIfComplete()
        } else {
            fail(part, Self.notSaved)
        }
        endRoutingJob()
    }

    private func changeBuildIfComplete() {
        guard !assembled.isEmpty else { return }
        routingJob { [weak self] in self?.switchBuild() }
    }

    private func switchBuild() {
        guard let old = manifest.routing else { return endRoutingJob() }
        let candidates = manifest.pending.filter { $0.part == .routing && $0.routing?.build != old.build && assembled[$0.file] != nil }
        let needed = Set(manifest.regions.filter { $0.routing != nil }.map(\.id))
        guard let new = candidates.compactMap(\.routing).first(where: { build in
            needed.isSubset(of: candidates.filter { $0.routing == build }.map(\.region))
        }) else { return endRoutingJob() }
        let ready = candidates.filter { $0.routing == new }
        let before = manifest
        manifest.routing = new
        for part in ready { manifest.update(part.source) { $0.routing = assembled[part.file] } }
        manifest.pending.removeAll { entry in ready.contains { $0.file == entry.file } }
        guard save() else {
            manifest = before
            ready.forEach { failures[$0.region] = Self.notSaved }
            return endRoutingJob()
        }
        for part in ready { (progress[part.file], busy[part.file], assembled[part.file]) = (nil, nil, nil) }
        let archives = ready.map { folder.download($0.file) }
        changeRouting(to: manifest, { [folder] in
            PackFolder.delete(folder.build(old.build))
            archives.forEach(PackFolder.delete)
        }) { [weak self] in self?.endRoutingJob() }
        Self.log.info("routes now come from build \(new.build, privacy: .public)")
    }

    // MARK: Removing

    func remove(_ id: String) {
        guard !isBlocked else { return }
        failures[id] = nil
        let region = manifest.regions.first { $0.id == id }, build = manifest.routing?.build
        let before = manifest
        manifest.pending.removeAll { $0.region == id }
        manifest.regions.removeAll { $0.id == id }
        if !manifest.regions.contains(where: { $0.routing != nil }) { manifest.routing = nil }
        guard save() else {
            manifest = before
            failures[id] = Self.notSaved
            return
        }
        for part in before.pending where part.region == id {
            if part.part == .routing, let new = part.routing?.build, new != build, assembled[part.file] != nil { removeAssembled(id, new) }
            cancel(part)
        }
        if let map = region?.map {
            deleteMap(map.file)
            onMapPacksChange?()
        }
        if region?.routing != nil, let build { removeRouting(id, build) }
        changeBuildIfComplete()
        settle()
    }

    /// Of a build that nothing reads yet.
    private func removeAssembled(_ id: String, _ build: String) {
        routingJob { [weak self, folder, work] in
            work.work { [weak self] in
                folder.remove(id, build)
                work.deliver { [weak self] in self?.endRoutingJob() }
            }
        }
    }

    private func removeRouting(_ id: String, _ build: String) {
        routingJob { [weak self] in
            guard let self else { return }
            let before = routable
            changeRouting(to: manifest, { [folder] in folder.remove(id, build) }) { [weak self] in
                guard let self else { return }
                if exists(folder.list(id, build)) {
                    // The tiles are still there and still good. The next launch tries again.
                    routable = before
                    changeRoutingTiles({}, {})
                }
                endRoutingJob()
            }
        }
    }

    /// Also when the manifest can't be read, which is the only way out then.
    func removeAll() {
        manifest.pending.forEach(cancel)
        let maps = manifest.regions.compactMap(\.map?.file)
        do {
            try file.delete()
        } catch {
            problem = "Couldn't remove the offline maps."
            return
        }
        (manifest, isBlocked, problem) = (PackManifest(), false, nil)
        (failures, stopped, progress, busy, assembled, finished) = ([:], [], [:], [:], [:], [:])
        let open = Set(maps.filter { isMapFileOpen(folder.map($0)) })
        work.work { [folder] in
            PackFolder.delete(folder.downloads)
            for name in PackFolder.names(in: folder.maps) where !open.contains(name) { PackFolder.delete(folder.map(name)) }
        }
        routingJob { [weak self] in
            guard let self else { return }
            changeRouting(to: manifest, { [folder] in PackFolder.delete(folder.routing) }) { [weak self] in self?.endRoutingJob() }
        }
        onMapPacksChange?()
    }

    // MARK: Launch

    /// Once, when the router and the map know this store. An empty store costs nothing and wakes nobody.
    func start() {
        guard !hasStarted else { return }
        hasStarted = true
        if !isBlocked { finishWhatWasInterrupted() }
    }

    private enum Found: Sendable { case listed(PackFolder.Listed), onDisk, nothing }

    private func finishWhatWasInterrupted() {
        guard exists(folder.root) else { return }
        let manifest = manifest
        work.work { [weak self, folder, work] in
            Self.sweep(folder, manifest)
            var found: [String: Found] = [:]
            for part in manifest.pending {
                if part.part == .routing, let build = part.routing?.build, let list = folder.readList(part.region, build) {
                    found[part.file] = .listed(list)
                } else if part.part == .map, PackFolder.size(folder.map(part.file)) == part.bytes, part.isVerified {
                    found[part.file] = .onDisk
                } else {
                    found[part.file] = FileManager.default.fileExists(atPath: folder.download(part.file).path) ? .onDisk : .nothing
                }
            }
            let inUse = Set(manifest.regions.filter { $0.routing != nil }.map(\.id)).union(manifest.pending.filter { $0.part == .routing }.map(\.region))
            let leftOver = manifest.routing.map { routing in
                PackFolder.names(in: folder.build(routing.build)).filter { $0.hasSuffix(".list") }.map { String($0.dropLast(5)) }.filter { !inUse.contains($0) }
            } ?? []
            let state = (found, leftOver)
            work.deliver { [weak self] in self?.goOn(state.0, leftOver: state.1) }
        }
    }

    /// Whatever nothing names any more: of a removal, or a download, that was cut short.
    nonisolated private static func sweep(_ folder: PackFolder, _ manifest: PackManifest) {
        let files = Set(manifest.pending.flatMap { [$0.file, $0.file + ".resume"] })
        for name in PackFolder.names(in: folder.downloads) where !files.contains(name) { PackFolder.delete(folder.download(name)) }
        let maps = Set(manifest.regions.compactMap(\.map?.file) + manifest.pending.map(\.file))
        for name in PackFolder.names(in: folder.maps) where !maps.contains(name) { PackFolder.delete(folder.map(name)) }
        let builds = Set([manifest.routing?.build].compactMap { $0 } + manifest.pending.compactMap { $0.part == .routing ? $0.routing?.build : nil })
        for build in PackFolder.names(in: folder.routing) {
            guard builds.contains(build) else { PackFolder.delete(folder.build(build)); continue }
            // Half unpacked. The archive is still there to do it again.
            PackFolder.delete(folder.build(build).appending(path: "staging"))
        }
    }

    private func goOn(_ found: [String: Found], leftOver: [String]) {
        var asked: [PackManifest.Pending] = []
        for part in manifest.pending {
            guard let state = found[part.file], busy[part.file] == nil else { continue }
            switch state {
            case .listed(let list):
                guard let routing = part.source.routing, let build = part.routing?.build else { continue }
                let installed = PackManifest.Routing(bytes: routing.bytes, tiles: list.tiles.count, largestTile: list.largest, probe: routing.probe)
                if manifest.routing == nil || manifest.routing?.build == part.routing?.build {
                    routingJob { [weak self] in
                        guard let self else { return }
                        guard entry(part.file) != nil else { return endRoutingJob() }
                        var target = manifest
                        target.routing = part.routing
                        target.update(part.source) { $0.routing = installed }
                        changeRouting(to: target, {}) { [weak self] in
                            guard let self else { return }
                            if entry(part.file) != nil { adoptRouting(part, installed) }
                            else { removeRouting(part.region, build) }
                            endRoutingJob()
                        }
                    }
                } else {
                    assembled[part.file] = installed
                }
            case .onDisk where part.isVerified:
                part.part == .map && exists(folder.map(part.file)) ? adoptMap(part) : install(part)
            case .onDisk: check(part)
            case .nothing:
                // Its archive is gone, though it was checked: it has to come again.
                change(part.file) { $0.isVerified = false }
                asked.append(part)
            }
        }
        if let build = manifest.routing?.build { leftOver.forEach { removeRouting($0, build) } }
        changeBuildIfComplete()
        transfers.running { [weak self] files in
            guard let self else { return }
            for part in asked where entry(part.file) != nil && busy[part.file] == nil {
                if files.contains(part.file) { underWay.insert(part.file) } else if !underWay.contains(part.file) { stopped.insert(part.region) }
            }
            for name in files where entry(name) == nil { transfers.stop(name) { _ in } }
        }
    }

    // MARK: Events for the system

    /// iOS keeps the app awake until this is answered: when everything that arrived is checked and installed.
    func transferEvents(for session: String, completion: @escaping @MainActor () -> Void) {
        transfers.handleEvents(for: session) { [weak self] in
            guard let self else { return completion() }
            whenIdle.append(completion)
            settle()
        }
    }

    private func settle() {
        guard busy.isEmpty, !isRoutingBusy, routingJobs.isEmpty, !whenIdle.isEmpty else { return }
        let waiting = whenIdle
        whenIdle = []
        waiting.forEach { $0() }
    }
}

extension OfflinePackStore: RoutingPackSource {
    private var routingRegions: [PackManifest.Region] { routable.regions.filter { $0.routing != nil } }

    var routingTiles: RoutingTiles? {
        guard let build = routable.routing?.build, let first = routingRegions.first?.routing, let from = first.probe.from.coordinate, let to = first.probe.to.coordinate else { return nil }
        return RoutingTiles(directory: folder.tiles(build), buildID: build, probe: RouteProbe(from: from, to: to), largestTileBytes: routingRegions.compactMap(\.routing?.largestTile).max() ?? 0)
    }

    func routingCovers(_ place: Coordinate) -> Bool { routingRegions.contains { $0.cells.contains(place) } }
}
