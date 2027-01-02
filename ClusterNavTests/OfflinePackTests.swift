import CryptoKit
import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// Answers for a server. Each test has an address of its own.
final class PackStubProtocol: URLProtocol, @unchecked Sendable {
    struct Answer: Sendable {
        var code = 200
        var body = Data()
        /// The connection breaks after this much.
        var breaksAfter: Int?
        /// Never ends, for one that is stopped.
        var hangs = false
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var answers: [URL: Answer] = [:]
    static func set(_ answer: Answer, for url: URL) { lock.withLock { answers[url] = answer } }

    override class func canInit(with request: URLRequest) -> Bool { request.url.map { url in lock.withLock { answers[url] != nil } } ?? false }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, let answer = Self.lock.withLock({ Self.answers[url] }),
              let response = HTTPURLResponse(url: url, statusCode: answer.code, httpVersion: "HTTP/1.1", headerFields: ["Content-Length": "\(answer.body.count)"]) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: answer.breaksAfter.map { answer.body.prefix($0) } ?? answer.body)
        if answer.hangs { return }
        if answer.breaksAfter != nil {
            client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost))
        } else {
            client?.urlProtocolDidFinishLoading(self)
        }
    }
}

@MainActor
struct PackDownloaderTests {
    private final class Heard {
        var progress: [Int64] = []
        var finished: [String: Data] = [:]
        var failures: [String: PackTransferFailure] = [:]
        var isEmpty: Bool { finished.isEmpty && failures.isEmpty }
    }

    private let downloader: PackDownloader
    private let heard = Heard()

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [PackStubProtocol.self]
        downloader = PackDownloader(configuration: configuration)
        downloader.onProgress = { [heard] _, received, _ in heard.progress.append(received) }
        downloader.onFinished = { [heard] in heard.finished[$0] = try? Data(contentsOf: $1) }
        downloader.onFailed = { [heard] file, failure, _ in heard.failures[file] = failure }
    }

    private func address(_ answer: PackStubProtocol.Answer) -> URL {
        let url = URL(string: "https://packs.test/\(UUID())")!
        PackStubProtocol.set(answer, for: url)
        return url
    }

    private func get(_ answer: PackStubProtocol.Answer) async throws {
        downloader.start("a.tar", from: address(answer), bytes: Int64(answer.body.count), mobileData: true, resumeData: nil)
        for _ in 0..<250 where heard.isEmpty { try await Task.sleep(for: .milliseconds(20)) }
    }

    @Test func aFileArrivesWithItsProgress() async throws {
        let body = Data((0..<300_000).map { UInt8(truncatingIfNeeded: $0) })
        try await get(.init(body: body))
        #expect(heard.finished["a.tar"] == body && heard.failures.isEmpty && heard.progress.last == 300_000)
    }

    @Test(arguments: [(404, PackTransferFailure.gone), (410, .gone), (403, .refused(403)), (500, .refused(500))])
    func aMissingFileIsGoneNotAFinishedDownload(_ code: Int, _ failure: PackTransferFailure) async throws {
        try await get(.init(code: code, body: Data("<html>not here</html>".utf8)))
        #expect(heard.finished.isEmpty && heard.failures == ["a.tar": failure])
    }

    @Test func aBrokenConnectionCanBeCarriedOn() async throws {
        try await get(.init(body: Data(count: 10_000), breaksAfter: 4_000))
        #expect(heard.finished.isEmpty && heard.failures == ["a.tar": .connection])
    }

    @Test func aDownloadStaysOffMobileDataUnlessAllowed() throws {
        let url = try #require(URL(string: "https://packs.test/a.tar"))
        let careful = PackDownloader.request(url, mobileData: false), free = PackDownloader.request(url, mobileData: true)
        #expect(!careful.allowsCellularAccess && !careful.allowsExpensiveNetworkAccess && free.allowsCellularAccess && free.allowsExpensiveNetworkAccess && free.url == url)
    }

    @Test func lowDataModeIsNeverOverridden() throws {
        let url = try #require(URL(string: "https://packs.test/a.tar"))
        #expect([true, false].allSatisfy { !PackDownloader.request(url, mobileData: $0).allowsConstrainedNetworkAccess })
    }

    @Test func aStopIsNotAFailure() async throws {
        downloader.start("a.tar", from: address(.init(body: Data(count: 5_000), hangs: true)), bytes: 5_000, mobileData: true, resumeData: nil)
        try await Task.sleep(for: .milliseconds(200))
        await withCheckedContinuation { done in downloader.stop("a.tar") { _ in done.resume() } }
        try await Task.sleep(for: .milliseconds(200))
        #expect(heard.isEmpty)
        await withCheckedContinuation { done in downloader.stop("never-asked-for.tar") { _ in done.resume() } }
    }

    @Test func aStopBeforeDiscoveryRejectsLateDelivery() throws {
        let task = URLSession.shared.downloadTask(with: address(.init()))
        defer { task.cancel() }
        task.taskDescription = "old.tar"
        downloader.stop("old.tar") { _ in }
        downloader.urlSession(.shared, downloadTask: task, didFinishDownloadingTo: try Fixtures.pack("catalog.json"))
        #expect(heard.isEmpty)
    }

    @Test func tasksFromAnEarlierLaunchAreFoundByTheirFile() async throws {
        for name in ["b.tar", "a.pmtiles"] { downloader.start(name, from: address(.init(body: Data(count: 5_000), hangs: true)), bytes: 5_000, mobileData: true, resumeData: nil) }
        let files = await withCheckedContinuation { done in downloader.running { done.resume(returning: $0) } }
        #expect(files == ["a.pmtiles", "b.tar"])
        files.forEach { downloader.stop($0) { _ in } }
    }

    @Test func theSystemIsAnsweredWhenItsEventsAreOver() {
        var told = 0
        downloader.handleEvents(for: PackDownloader.identifier) { told += 1 }
        #expect(told == 0)
        downloader.urlSessionDidFinishEvents(forBackgroundURLSession: .shared)
        #expect(told == 1)
    }

    @Test func someoneElsesSessionIsAnsweredAtOnce() {
        var told = 0
        downloader.handleEvents(for: "com.example.other") { told += 1 }
        #expect(told == 1)
    }

    @Test func whyADownloadEndedIsToldApart() {
        func failure(_ domain: String, _ code: Int, _ cause: NSError? = nil) -> PackTransferFailure {
            PackDownloader.failure(NSError(domain: domain, code: code, userInfo: cause.map { [NSUnderlyingErrorKey: $0] } ?? [:]))
        }
        #expect(failure(NSURLErrorDomain, NSURLErrorTimedOut) == .connection && failure(NSURLErrorDomain, NSURLErrorNotConnectedToInternet) == .connection)
        #expect(failure(NSURLErrorDomain, NSURLErrorFileDoesNotExist) == .gone && failure("Other", 1) == .other)
        #expect(failure(NSPOSIXErrorDomain, Int(ENOSPC)) == .noSpace && failure(NSURLErrorDomain, NSURLErrorCannotWriteToFile) == .noSpace)
        #expect(failure(NSURLErrorDomain, NSURLErrorUnknown, NSError(domain: NSPOSIXErrorDomain, code: Int(ENOSPC))) == .noSpace)
    }
}

@MainActor
struct OfflinePackStoreTests {
    private let storage = TestStorage.directory()
    private let transfers = FakePackTransfers()
    private let defaults = UserDefaults(suiteName: "packs-\(UUID())")!
    private static let list = URL(string: "https://packs.example.org/v1/catalog.json")!
    private let testland = Coordinate(latitude: 12.97, longitude: 77.59)!, otherland = Coordinate(latitude: 12.97, longitude: 77.80)!
    private let map = "zz-20260101.pmtiles", routes = "zz-r20260101.tar"

    /// What the host answers with, and what the test does between two steps.
    private final class Host {
        var name: String? = "catalog.json"
        var data: Data?
    }
    private let host = Host()

    private func store(offers: Bool = true, work: OnDeviceExecutor = .immediate, transfers: FakePackTransfers? = nil, free: Int64? = nil) -> OfflinePackStore {
        let store = OfflinePackStore(directory: storage, defaults: defaults, transfers: transfers ?? self.transfers, work: work,
                                     fetch: { [host] _, answer in answer(host.data ?? host.name.flatMap { try? Data(contentsOf: Fixtures.pack($0)) }) }, freeBytes: { _ in free })
        if offers { store.catalogueAddress = Self.list }
        store.start()
        if offers { store.refreshCatalogue() }
        return store
    }

    private func install(_ region: String, in store: OfflinePackStore, build: String = "20260101") throws {
        #expect(store.download(region) == nil)
        try transfers.deliver("\(region)-20260101.pmtiles")
        try transfers.deliver("\(region)-r\(build).tar")
    }

    private var root: URL { storage.appending(path: "Packs") }
    private func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: root.appending(path: path).path) }
    private func files() -> [String] {
        (FileManager.default.enumerator(atPath: root.path)?.compactMap { $0 as? String } ?? []).filter { !root.appending(path: $0).hasDirectoryPath && !isFolder($0) }.sorted()
    }
    private func isFolder(_ path: String) -> Bool {
        var folder: ObjCBool = false
        return FileManager.default.fileExists(atPath: root.appending(path: path).path, isDirectory: &folder) && folder.boolValue
    }
    private func put(_ path: String, _ data: Data = Data("x".utf8)) throws {
        let place = root.appending(path: path)
        try FileManager.default.createDirectory(at: place.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: place)
    }
    private func isLeftOut(_ path: String) -> Bool { (try? root.appending(path: path).resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup) == true }

    // MARK: Installing

    @Test func aDownloadedRegionIsCheckedInstalledAndCovered() throws {
        let store = store()
        #expect(store.offered.map(\.group) == ["Test"] && store.offered[0].regions.map(\.name) == ["Otherland", "Testland"] && store.status(of: "zz") == .available)
        #expect(store.routingTiles == nil && !store.routingCovers(testland) && store.installedMap(covering: testland) == nil)
        #expect(store.download("zz") == nil && transfers.files == [map, routes])
        #expect(transfers.starts[0].address.absoluteString == "https://packs.example.org/v1/\(map)" && transfers.starts[1].bytes == 4_096)
        #expect(store.status(of: "zz") == .downloading(received: 0, of: 4_223))
        transfers.onProgress?(routes, 2_000, 4_096)
        #expect(store.status(of: "zz") == .downloading(received: 2_000, of: 4_223))
        try transfers.deliver(map)
        #expect(store.status(of: "zz") == .downloading(received: 2_127, of: 4_223), "the map is there and still counts")
        #expect(store.installedMap(covering: testland)?.region == "zz" && store.routingTiles == nil)
        #expect(store.installed.isEmpty && store.offered[0].regions.map(\.id) == ["zy", "zz"], "it keeps its place in the list until all of it is here")
        try transfers.deliver(routes)
        #expect(store.status(of: "zz") == .installed(update: false) && store.installed.map(\.name) == ["Testland"] && store.installedBytes == 4_223)

        let tiles = try #require(store.routingTiles)
        #expect(tiles.buildID == "20260101" && tiles.directory.path == root.appending(path: "routing/20260101/tiles").path && tiles.largestTileBytes == 17)
        #expect(tiles.probe.from == Coordinate(latitude: 12.875, longitude: 77.625))
        #expect(store.routingCovers(testland) && !store.routingCovers(otherland) && store.installedMap(covering: otherland) == nil)
        #expect(store.installedMap(covering: testland) == InstalledMap(region: "zz", file: root.appending(path: "map/\(map)"), minZoom: 0, maxZoom: 14))
        #expect(files() == ["catalog.json", "manifest.json", "map/\(map)", "routing/20260101/tiles/0/002/314.gph", "routing/20260101/tiles/1/036/977.gph",
                            "routing/20260101/tiles/2/000/592/870.gph", "routing/20260101/zz.list"], "and no download left: \(files())")
        for path in ["", "map/\(map)", "routing/20260101/tiles/2/000/592/870.gph", "routing/20260101/zz.list", "manifest.json", "catalog.json"] { #expect(isLeftOut(path), "\(path)") }
    }

    @Test func aDamagedDownloadIsDeletedAndSaidSo() throws {
        let store = store()
        _ = store.download("zz")
        var damaged = try Data(contentsOf: Fixtures.pack(routes))
        damaged[600] ^= 1
        try transfers.deliver(routes, damaged)
        #expect(store.status(of: "zz") == .failed("The download was damaged and has been deleted. Try again.") && !exists("downloads/\(routes)") && store.routingTiles == nil)
        try transfers.deliver(map)
        #expect(store.installedMap(covering: testland) != nil, "the other part goes on")
        #expect(store.download("zz") == nil && transfers.files == [map, routes, routes], "only what is missing is asked for again")
        try transfers.deliver(routes, Data(contentsOf: Fixtures.pack(routes)).dropLast(1))
        #expect(store.status(of: "zz") == .failed("The download was damaged and has been deleted. Try again."), "too short")
        _ = store.download("zz")
        try transfers.deliver(routes)
        #expect(store.status(of: "zz") == .installed(update: false))
    }

    /// The bytes are what the list says, and still no map.
    @Test func aFileThatIsNotAMapIsNotInstalled() throws {
        let junk = Data(repeating: 7, count: 127)
        var text = String(decoding: try Data(contentsOf: Fixtures.pack("catalog.json")), as: UTF8.self)
        let sum = try #require(try PackCatalogue.read(Data(text.utf8)).regions.first?.map?.sha256)
        text = text.replacing(sum, with: SHA256.hash(data: junk).map { String(format: "%02x", $0) }.joined())
        host.data = Data(text.utf8)
        let store = store()
        _ = store.download("zz")
        try transfers.deliver(map, junk)
        #expect(store.status(of: "zz") == .failed("This isn't a map ClusterNav can read. It has been deleted.") && store.installedMap(covering: testland) == nil && !files().contains { $0.hasSuffix(".pmtiles") })
    }

    /// Checksum and all fit, and yet it holds something else than tiles.
    @Test func anArchiveThatIsNoneIsNotInstalled() throws {
        let junk = Data(repeating: 65, count: 4_096)
        var text = String(decoding: try Data(contentsOf: Fixtures.pack("catalog.json")), as: UTF8.self)
        let sum = try #require(try PackCatalogue.read(Data(text.utf8)).regions.first?.routing?.sha256)
        text = text.replacing(sum, with: SHA256.hash(data: junk).map { String(format: "%02x", $0) }.joined())
        host.data = Data(text.utf8)
        let store = store()
        _ = store.download("zz")
        try transfers.deliver(routes, junk)
        #expect(store.status(of: "zz") == .failed("The routes for this region couldn't be unpacked. Try again.") && store.routingTiles == nil)
        #expect(!files().contains { $0.contains("routing/") || $0.contains("downloads/") }, "\(files())")
    }

    @Test func thereMustBeRoomBeforeADownloadStarts() throws {
        // Both files, the archive's tiles beside it, and 200 MB to spare.
        let needed: Int64 = 127 + 2 * 4_096 + 200_000_000
        let store = store(free: needed - 1)
        #expect(store.download("zz") == "Not enough free space. This needs 200 MB and 200 MB is free." && transfers.starts.isEmpty && store.manifest.pending.isEmpty)
        #expect(self.store(free: 1_000_000).download("zz") == "Not enough free space. This needs 200 MB and 1 MB is free.")
        let enough = self.store(free: needed)
        #expect(enough.download("zz") == nil && transfers.files == [map, routes])
        try transfers.deliver(map)
        try transfers.deliver(routes)
        host.name = "catalog-next.json"
        let full = self.store(transfers: FakePackTransfers(), free: 0)
        #expect(full.updateAll()?.hasPrefix("Not enough free space.") == true && full.manifest.pending.isEmpty, "an update too")
    }

    @Test func anUnknownAmountOfRoomDoesNotStopADownload() {
        #expect(store(free: nil).download("zz") == nil && transfers.files == [map, routes])
        #expect((OfflinePackStore.room(at: storage.deletingLastPathComponent()) ?? 0) > 0, "this device knows")
    }

    @Test func aFinishedDownloadNobodyAskedForIsDeleted() throws {
        let store = store()
        try transfers.deliver("zy-20260101.pmtiles")
        #expect(files() == ["catalog.json"] && store.status(of: "zy") == .available)
        _ = store.download("zz")
        store.remove("zz")
        #expect(transfers.stops == [map, routes])
        try transfers.deliver(map)
        #expect(store.status(of: "zz") == .available && !exists("map/\(map)") && !exists("downloads/\(map)"))
    }

    @Test func eachFailureHasItsWords() {
        for (failure, words) in [(PackTransferFailure.connection, "The download stopped. Try again when you have a connection."), (.gone, "This file is no longer on the server. Open the list again."),
                                 (.noSpace, "Couldn't save the download on this phone."), (.refused(500), "The download failed. Try again."), (.other, "The download failed. Try again.")] {
            let transfers = FakePackTransfers(), store = OfflinePackStore(directory: TestStorage.directory(), defaults: defaults, transfers: transfers, work: .immediate,
                                                                         fetch: { _, answer in answer(try? Data(contentsOf: Fixtures.pack("catalog.json"))) })
            store.catalogueAddress = Self.list
            store.start()
            store.refreshCatalogue()
            _ = store.download("zz")
            transfers.onFailed?(routes, failure, nil)
            #expect(store.status(of: "zz") == .failed(words))
            #expect(store.download("zz") == nil && transfers.files == [map, routes, routes], "\(failure): the map is still coming, so only the other is asked for")
        }
    }

    // MARK: Relaunch

    @Test func whatWasInstalledIsStillThereAfterARelaunch() throws {
        try install("zz", in: store())
        let again = store(offers: false, transfers: FakePackTransfers())
        #expect(again.installed.map(\.id) == ["zz"] && again.routingTiles?.buildID == "20260101" && again.routingCovers(testland))
        #expect(again.installedMap(covering: testland) != nil && again.isOffered && again.status(of: "zz") == .installed(update: false))
    }

    @Test func aStoreWithNothingInItTouchesNothing() {
        let store = store(offers: false)
        #expect(!FileManager.default.fileExists(atPath: root.path) && transfers.asked == 0 && !store.isOffered && store.routingTiles == nil)
    }

    @Test func aMapInUseLeavesTheDiskOnlyAtTheNextStart() throws {
        let first = store()
        try install("zz", in: first)
        let file = try #require(first.installedMap(covering: testland)?.file)
        var changes = 0
        first.isMapFileOpen = { $0 == file }
        first.onMapPacksChange = { changes += 1 }
        first.remove("zz")
        #expect(changes == 1 && first.installedMap(covering: testland) == nil && FileManager.default.fileExists(atPath: file.path))
        _ = store(transfers: FakePackTransfers())
        #expect(!FileManager.default.fileExists(atPath: file.path))
    }

    /// Stopped after its tiles were in place, after its archive was checked, and before either.
    @Test func whatAnInterruptedInstallLeftIsFinishedOrSweptAtTheStart() throws {
        final class Held: @unchecked Sendable { var jobs: [@Sendable () -> Void] = [] }
        for stage in 0..<3 {
            let storage = TestStorage.directory(), transfers = FakePackTransfers(), held = Held()
            func open(_ work: OnDeviceExecutor, _ transfers: FakePackTransfers) -> OfflinePackStore {
                let store = OfflinePackStore(directory: storage, defaults: defaults, transfers: transfers, work: work, fetch: { _, answer in answer(try? Data(contentsOf: Fixtures.pack("catalog.json"))) })
                store.catalogueAddress = Self.list
                store.start()
                store.refreshCatalogue()
                return store
            }
            let slow = OnDeviceExecutor(work: { held.jobs.append($0) }, deliver: { answer in MainActor.assumeIsolated { answer() } }), first = open(slow, transfers)
            held.jobs = []
            _ = first.download("zz")
            try transfers.deliver(routes)
            // Checked with 1, unpacked with 2, moved in with 3: the app is stopped before what comes back is saved.
            for _ in 0..<stage { held.jobs.removeFirst()() }
            if stage == 2 { try PackFolder(storage: storage).install([.init(path: "0/002/314.gph", bytes: 13), .init(path: "1/036/977.gph", bytes: 13), .init(path: "2/000/592/870.gph", bytes: 17)], of: "zz", "20260101") }
            let stray = storage.appending(path: "Packs/map/old.pmtiles")
            try FileManager.default.createDirectory(at: stray.deletingLastPathComponent(), withIntermediateDirectories: true)
            for path in ["map/old.pmtiles", "downloads/old.tar", "routing/20250101/tiles/0/002/314.gph"] {
                let place = storage.appending(path: "Packs/\(path)")
                try FileManager.default.createDirectory(at: place.deletingLastPathComponent(), withIntermediateDirectories: true)
                try Data("x".utf8).write(to: place)
            }
            let again = FakePackTransfers()
            again.earlier = [map, "someone-elses.tar"]
            let second = open(.immediate, again)
            #expect(second.routingTiles?.buildID == "20260101" && second.routingCovers(testland), "stage \(stage)")
            #expect(second.manifest.pending.map(\.file) == [map] && again.starts.isEmpty && again.stops == ["someone-elses.tar"], "stage \(stage): the map is still coming")
            try again.deliver(map)
            #expect(second.status(of: "zz") == .installed(update: false), "stage \(stage)")
            let left = FileManager.default.enumerator(atPath: storage.appending(path: "Packs").path)?.compactMap { $0 as? String } ?? []
            #expect(!left.contains { $0.contains("old") || $0.contains("20250101") || $0.hasPrefix("downloads/") || $0.contains("staging/") }, "stage \(stage): \(left)")
        }
    }

    @Test func aRemovalThatWasCutShortIsFinishedAtTheStart() throws {
        let first = store()
        try install("zz", in: first)
        try install("zy", in: first)
        // Out of the manifest, with its files still there.
        first.changeRoutingTiles = { _, _ in }
        first.remove("zz")
        #expect(exists("routing/20260101/zz.list"))
        let again = store(transfers: FakePackTransfers())
        #expect(!exists("routing/20260101/zz.list") && !exists("routing/20260101/tiles/2/000/592/870.gph") && exists("routing/20260101/tiles/2/000/592/871.gph"))
        #expect(!again.routingCovers(testland) && again.routingCovers(otherland))
    }

    @Test func aDownloadThatNoLongerRunsIsShownAsStopped() throws {
        let first = store()
        _ = first.download("zz")
        transfers.onProgress?(routes, 1_000, 4_096)
        let later = FakePackTransfers(), again = store(transfers: later)
        #expect(later.asked == 1 && again.status(of: "zz") == .stopped(received: 0, of: 4_223))
        _ = again.download("zz")
        #expect(later.files == [map, routes])
    }

    @Test func aManifestFromANewerVersionIsKeptUntilTheRiderRemovesEverything() throws {
        try install("zz", in: store())
        let manifest = root.appending(path: "manifest.json"), newer = Data(#"{"schemaVersion":2,"payload":{}}"#.utf8)
        try newer.write(to: manifest)
        let later = FakePackTransfers(), store = store(transfers: later)
        #expect(store.problem == "Offline maps can't be read. Remove them to download again." && store.needsRemovingAll && store.isOffered && store.routingTiles == nil)
        #expect(store.download("zy") == store.problem && later.starts.isEmpty)
        store.remove("zz")
        #expect(try Data(contentsOf: manifest) == newer && exists("map/\(map)"), "nothing is written or swept until then")
        store.removeAll()
        #expect(store.problem == nil && files() == ["catalog.json"], "\(files())")
        #expect(store.download("zy") == nil)
    }

    // MARK: Regions that share tiles

    @Test func removingARegionKeepsTheTilesItsNeighbourNeeds() throws {
        let store = store()
        try install("zz", in: store)
        try install("zy", in: store)
        #expect(store.routingCovers(testland) && store.routingCovers(otherland))
        store.remove("zz")
        #expect(exists("routing/20260101/tiles/0/002/314.gph") && exists("routing/20260101/tiles/1/036/977.gph") && !exists("routing/20260101/tiles/2/000/592/870.gph"))
        #expect(!store.routingCovers(testland) && store.routingCovers(otherland) && store.routingTiles?.probe.from == Coordinate(latitude: 12.875, longitude: 77.875))
        store.remove("zy")
        #expect(store.routingTiles == nil && files() == ["catalog.json", "manifest.json"], "\(files())")
    }

    @Test func tilesAreOnlyChangedThroughTheRouter() throws {
        final class Router { var changes: [(change: @Sendable () -> Void, done: @MainActor () -> Void)] = [] }
        let router = Router(), store = store()
        store.changeRoutingTiles = { router.changes.append(($0, $1)) }
        try install("zz", in: store)
        #expect(router.changes.count == 1 && !exists("routing/20260101/tiles") && store.status(of: "zz") == .installing)
        #expect(store.routingTiles?.buildID == "20260101" && store.routingCovers(testland), "the router asks right after the change")
        router.changes[0].change()
        #expect(exists("routing/20260101/zz.list") && store.manifest.routing == nil)
        router.changes[0].done()
        #expect(store.manifest.routing?.build == "20260101" && store.status(of: "zz") == .installed(update: false))

        try install("zy", in: store)
        router.changes[1].done()
        #expect(store.status(of: "zy") == .failed("Couldn't save the download on this phone.") && !store.routingCovers(otherland) && store.routingCovers(testland), "nothing was moved in")
        #expect(router.changes.count == 3, "and the router is told again")
        store.remove("zz")
        #expect(!store.routingCovers(testland) && exists("routing/20260101/tiles/2/000/592/870.gph"))
        router.changes[3].done()
        #expect(store.routingCovers(testland), "the tiles couldn't be removed, and they are still good")
    }

    /// The rider changes their mind while the tiles are moved in.
    @Test func aRegionRemovedInTheMiddleOfItsInstallLeavesNothing() throws {
        final class Router { var changes: [(change: @Sendable () -> Void, done: @MainActor () -> Void)] = [] }
        let router = Router(), store = store()
        store.changeRoutingTiles = { router.changes.append(($0, $1)) }
        _ = store.download("zz")
        try transfers.deliver(routes)
        router.changes[0].change()
        store.remove("zz")
        var next = 0
        while next < router.changes.count {
            if next > 0 { router.changes[next].change() }
            router.changes[next].done()
            next += 1
        }
        #expect(store.routingTiles == nil && !store.routingCovers(testland) && store.status(of: "zz") == .available && files() == ["catalog.json", "manifest.json"], "\(files())")
    }

    // MARK: A newer build

    @Test func switchingBuildWaitsForRemovalAndHoldsTheBackgroundSession() throws {
        let store = store()
        try install("zz", in: store)
        try install("zy", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        _ = store.updateAll()
        try transfers.deliver("zz-r20260201.tar")
        var changes: [@MainActor () -> Void] = []
        store.changeRoutingTiles = { change, done in changes.append { change(); done() } }
        store.remove("zy")
        var done = false
        store.transferEvents(for: "packs") { done = true }
        #expect(changes.count == 1 && store.routingTiles?.buildID == "20260101")
        let remove = try #require(changes.first)
        remove()
        #expect(!done && changes.count == 2)
        let swap = try #require(changes.last)
        swap()
        #expect(done && store.routingTiles?.buildID == "20260201" && !exists("routing/20260101"))
    }

    @Test func aBuildUpdateCanResumeAndRetry() throws {
        let store = store()
        try install("zz", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        _ = store.updateAll()
        store.stop("zz")
        #expect(store.download("zz") == nil)
        transfers.onFailed?("zz-r20260201.tar", .other, nil)
        #expect(store.download("zz") == nil)
        #expect(transfers.files.filter { $0 == "zz-r20260201.tar" }.count == 3)
    }

    @Test func pendingFilesAndResumesNeedSpaceToo() {
        let first = store(free: 200_009_000)
        #expect(first.download("zz") == nil)
        #expect(first.download("zy") != nil)
        first.stop("zz")
        let later = FakePackTransfers(), again = store(transfers: later, free: 0)
        #expect(again.download("zz") != nil && later.starts.isEmpty)
    }

    @Test func anEarlierOrphanIsStoppedEvenWithoutPendingFiles() throws {
        try install("zz", in: store())
        let later = FakePackTransfers()
        later.earlier = ["old.tar"]
        _ = store(transfers: later)
        #expect(later.stops == ["old.tar"])
    }

    @Test func aResumeCannotCarryAnEarlierMobileDataPermission() {
        let store = store()
        store.usesMobileData = true
        _ = store.download("zz")
        transfers.resumeData = Data([1])
        store.stop("zz")
        store.usesMobileData = false
        _ = store.download("zz")
        #expect(transfers.starts.suffix(2).allSatisfy { !$0.mobileData && $0.resumeData == nil })
    }

    @Test func stoppingWhileTheMobileRuleChangesStaysStopped() {
        let store = store()
        _ = store.download("zz")
        transfers.delayStops = true
        store.usesMobileData = true
        store.stop("zz")
        transfers.completions.forEach { $0(nil) }
        #expect(transfers.files == [map, routes])
        #expect(store.status(of: "zz") == .stopped(received: 0, of: 4_223))
    }

    @Test func routesChangeBuildOnlyWhenEveryRegionHasTheNewOne() throws {
        let store = store()
        try install("zz", in: store)
        try install("zy", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        #expect(store.status(of: "zz") == .installed(update: true) && store.updates.map(\.id) == ["zz", "zy"] && store.updateBytes == 8_192, "the maps are the same")
        #expect(store.updateAll() == nil && transfers.files.suffix(2) == ["zz-r20260201.tar", "zy-r20260201.tar"])
        try transfers.deliver("zz-r20260201.tar")
        #expect(store.routingTiles?.buildID == "20260101" && store.status(of: "zz") == .downloading(received: 4_096, of: 4_096) && exists("routing/20260201/zz.list"))
        #expect(try String(contentsOf: root.appending(path: "routing/20260101/tiles/2/000/592/870.gph"), encoding: .utf8) == "2/000/592/870.gph", "rides still use the old ones")
        try transfers.deliver("zy-r20260201.tar")
        #expect(store.routingTiles?.buildID == "20260201" && !exists("routing/20260101") && store.routingCovers(testland) && store.routingCovers(otherland))
        #expect(try String(contentsOf: root.appending(path: "routing/20260201/tiles/2/000/592/870.gph"), encoding: .utf8) == "2/000/592/870.gph v2")
        #expect(store.status(of: "zz") == .installed(update: false) && store.updates.isEmpty && !files().contains { $0.hasPrefix("downloads/") })
    }

    /// The app is closed when one of two regions is ready.
    @Test func anUpdateGoesOnAfterARelaunch() throws {
        let first = store()
        try install("zz", in: first)
        try install("zy", in: first)
        host.name = "catalog-next.json"
        first.refreshCatalogue()
        _ = first.updateAll()
        try transfers.deliver("zz-r20260201.tar")
        let later = FakePackTransfers()
        later.earlier = ["zy-r20260201.tar"]
        let again = store(transfers: later)
        #expect(again.routingTiles?.buildID == "20260101" && exists("routing/20260201/zz.list"))
        try later.deliver("zy-r20260201.tar")
        #expect(again.routingTiles?.buildID == "20260201" && !exists("routing/20260101") && again.manifest.pending.isEmpty)
    }

    @Test func aNewRegionWaitsForTheUpdate() throws {
        let store = store()
        try install("zz", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        #expect(store.download("zy") == "Update the regions you have first. Routes only work across regions from the same build." && store.status(of: "zy") == .available)
        _ = store.updateAll()
        #expect(store.download("zy") != nil, "nor while it is under way")
        try transfers.deliver("zz-r20260201.tar")
        #expect(store.download("zy") == nil)
    }

    @Test func removingTheLastRegionThatIsMissingFinishesTheUpdate() throws {
        let store = store()
        try install("zz", in: store)
        try install("zy", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        _ = store.updateAll()
        try transfers.deliver("zz-r20260201.tar")
        store.remove("zy")
        #expect(store.routingTiles?.buildID == "20260201" && store.routingCovers(testland) && !store.routingCovers(otherland) && !exists("routing/20260101"))
    }

    @Test func anUpdateOvertakenByANewerListIsDropped() throws {
        let store = store()
        try install("zz", in: store)
        host.name = "catalog-next.json"
        store.refreshCatalogue()
        _ = store.updateAll()
        let next = String(decoding: try Data(contentsOf: Fixtures.pack("catalog-next.json")), as: UTF8.self)
        host.data = Data(next.replacing("20260201", with: "20260301").utf8)
        store.refreshCatalogue()
        #expect(store.manifest.pending.isEmpty && transfers.stops == ["zz-r20260201.tar"] && !exists("routing/20260201") && store.routingTiles?.buildID == "20260101")
        #expect(store.updates.map(\.id) == ["zz"] && store.updateAll() == nil && transfers.files.last == "zz-r20260301.tar")
    }

    /// Changing over would take its routes away.
    @Test func anUpdateThatLacksAnInstalledRegionKeepsTheOldRoutes() throws {
        let store = store()
        try install("zz", in: store)
        try install("zy", in: store)
        var json = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: Fixtures.pack("catalog-next.json"))) as? [String: Any])
        json["regions"] = (json["regions"] as? [[String: Any]])?.filter { $0["id"] as? String == "zz" }
        host.data = try JSONSerialization.data(withJSONObject: json)
        store.refreshCatalogue()
        #expect(store.updates.isEmpty && store.status(of: "zy") == .installed(update: false) && store.routingCovers(otherland))
    }

    // MARK: The list, and what is shown

    @Test func offlineMapsAreOfferedOnlyWithAHostOrSomethingInstalled() throws {
        #expect(!store(offers: false).isOffered)
        let store = store()
        #expect(store.isOffered)
        try install("zz", in: store)
        let without = self.store(offers: false, transfers: FakePackTransfers())
        #expect(without.isOffered, "so that it can still be removed")
        without.remove("zz")
        #expect(!without.isOffered)
    }

    @Test func aListThatCannotBeHadKeepsTheOldOne() {
        let store = store()
        host.name = nil
        store.refreshCatalogue()
        #expect(store.listProblem == .unreachable && store.catalogue?.regions.count == 2)
        host.data = Data("<html>".utf8)
        store.refreshCatalogue()
        #expect(store.listProblem == .unreadable && store.catalogue?.regions.count == 2)
        host.data = Data(#"{"schema":2}"#.utf8)
        store.refreshCatalogue()
        #expect(store.listProblem == .newerApp && store.catalogue?.regions.count == 2)
        host.name = nil
        host.data = nil
        let again = self.store(transfers: FakePackTransfers())
        #expect(again.catalogue?.regions.count == 2 && again.listProblem == .unreachable, "the last good one is kept on the phone")
        host.name = "catalog.json"
        again.refreshCatalogue()
        #expect(again.listProblem == nil && !again.isFetchingList)
    }

    @Test func aStoppedDownloadCarriesOnFromItsResumeData() {
        let store = store()
        _ = store.download("zz")
        transfers.onProgress?(routes, 1_024, 4_096)
        transfers.resumeData = Data("go on".utf8)
        store.stop("zz")
        #expect(transfers.stops == [map, routes] && store.status(of: "zz") == .stopped(received: 1_024, of: 4_223) && exists("downloads/\(routes).resume"))
        let later = FakePackTransfers(), again = self.store(transfers: later)
        #expect(again.status(of: "zz") == .stopped(received: 1_024, of: 4_223), "also after a relaunch")
        #expect(again.download("zz") == nil && later.starts.map(\.resumeData) == [Data("go on".utf8), Data("go on".utf8)] && again.status(of: "zz") == .downloading(received: 1_024, of: 4_223))
        #expect(!exists("downloads/\(routes).resume"))
        #expect(again.download("zz") == nil && later.starts.count == 2, "a second tap starts nothing twice")
    }

    @Test func aResumedDownloadTheServerRefusesBeginsAgainOnce() throws {
        let store = store()
        _ = store.download("zz")
        try transfers.deliver(map)
        transfers.onProgress?(routes, 1_024, 4_096)
        transfers.resumeData = Data("go on".utf8)
        store.stop("zz")
        _ = store.download("zz")
        #expect(transfers.starts.last?.resumeData == Data("go on".utf8))
        transfers.onFailed?(routes, .refused(403), nil)
        #expect(transfers.files == [map, routes, routes, routes] && transfers.starts.last?.resumeData == nil)
        #expect(store.status(of: "zz") == .downloading(received: 127, of: 4_223))
        transfers.onFailed?(routes, .refused(403), nil)
        #expect(transfers.starts.count == 4 && store.status(of: "zz") == .failed("The download failed. Try again."))
    }

    @Test func allowingMobileDataRestartsOnlyDownloadsThatHaveNotBegun() {
        let store = store()
        #expect(!store.usesMobileData)
        _ = store.download("zz")
        #expect(transfers.starts.allSatisfy { !$0.mobileData })
        transfers.onProgress?(map, 50, 127)
        store.usesMobileData = true
        #expect(transfers.stops == [routes] && transfers.files == [map, routes, routes] && transfers.starts.last?.mobileData == true)
        #expect(self.store(offers: false, transfers: FakePackTransfers()).usesMobileData, "remembered")
    }

    @Test func aDownloadHeldBackByTheNetworkSaysWhy() {
        let store = store()
        #expect(OfflinePackStore.heldBack(.online, mobileData: false) == nil && OfflinePackStore.heldBack(.expensive, mobileData: true) == nil)
        #expect(OfflinePackStore.heldBack(.expensive, mobileData: false) == "Waiting for Wi-Fi" && OfflinePackStore.heldBack(.offline, mobileData: true) == "Waiting for a connection")
        #expect(OfflinePackStore.heldBack(.constrained, mobileData: true) == "Waiting. Low Data Mode is on.")
        _ = store.download("zz")
        transfers.onProgress?(map, 1, 127)
        transfers.onProgress?(routes, 1, 4_096)
        store.usesMobileData = true
        store.network = .expensive
        #expect(store.heldBack("zz") == "Waiting for Wi-Fi", "one that has begun keeps the rule it began with")
        #expect(store.heldBack("zy") == nil)
    }

    @Test func theSystemIsToldOnceEverythingDeliveredIsHandled() throws {
        final class Held: @unchecked Sendable { var jobs: [@Sendable () -> Void] = [] }
        let held = Held(), store = store(work: OnDeviceExecutor(work: { held.jobs.append($0) }, deliver: { answer in MainActor.assumeIsolated { answer() } }))
        _ = store.download("zz")
        try transfers.deliver(map)
        var told = 0
        store.transferEvents(for: "packs") { told += 1 }
        #expect(told == 0, "the map is still being checked")
        while !held.jobs.isEmpty { held.jobs.removeFirst()() }
        #expect(told == 1 && transfers.sessions == ["packs"] && store.installedMap(covering: testland) != nil)
        store.transferEvents(for: "packs") { told += 1 }
        #expect(told == 2, "at once when nothing is going on")
    }

    /// Hashing and unpacking take seconds.
    @Test func workIsDoneAwayFromTheMainThread() async throws {
        let store = store(work: .queue("packs-test", qos: .userInitiated))
        _ = store.download("zz")
        try transfers.deliver(map)
        try transfers.deliver(routes)
        #expect(store.status(of: "zz") == .checking)
        for _ in 0..<200 where store.status(of: "zz") != .installed(update: false) { try await Task.sleep(for: .milliseconds(20)) }
        #expect(store.status(of: "zz") == .installed(update: false) && store.routingCovers(testland))
    }

    @Test func aBuildWithoutAPackHostOffersNoOfflineMaps() {
        let transfers = FakePackTransfers(), timers = ManualRideTimers(clock: ManualClock())
        let packs = OfflinePackStore(directory: TestStorage.directory(), defaults: defaults, transfers: transfers)
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: SpyProvider(), dependencies: .virtual(timers, packs: packs))
        #expect(!model.packs.isOffered && model.packs === packs && transfers.starts.isEmpty && transfers.asked == 0)
    }

    @Test func theModelTellsThePacksAboutTheNetwork() {
        let connectivity = FakeConnectivity(), timers = ManualRideTimers(clock: ManualClock())
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: SpyProvider(), dependencies: .virtual(timers, connectivity: connectivity))
        #expect(model.packs.network == .online)
        connectivity.isExpensive = true
        connectivity.set(true)
        #expect(model.packs.network == .expensive)
        connectivity.isConstrained = true
        connectivity.set(true)
        #expect(model.packs.network == .constrained)
        connectivity.set(false)
        #expect(model.packs.network == .offline)
    }

    // MARK: The words on the screen

    @Test func aRowSaysWhatItHoldsHowBigItIsAndHowOld() throws {
        let store = store()
        try install("zz", in: store)
        var region = try #require(store.installed.first)
        let build = RoutingBuild(build: "20261228", valhalla: "3.9.2", data: "2026-12-27")
        #expect(OfflineMapsView.detail(region, build) == "Map and routes · 4 kB · roads from 27 Dec 2026")
        region.map = nil
        #expect(OfflineMapsView.detail(region, build) == "Routes · 4 kB · roads from 27 Dec 2026")
        region = try #require(store.installed.first)
        region.routing = nil
        #expect(OfflineMapsView.detail(region, build) == "Map · 1 kB · from 1 Jan 2026" && OfflineMapsView.detail(region, nil) == "Map · 1 kB · from 1 Jan 2026")
        #expect(OfflineMapsView.summary([]) == "None" && OfflineMapsView.summary([region]) == "1 region · 1 kB" && OfflineMapsView.summary([region, region]).hasPrefix("2 regions · "))
        #expect(["2026-12-29T06:00:00Z", "20261228", "20261228b", "2026-13-01", "", "now"].map(OfflineMapsView.day) == ["29 Dec 2026", "28 Dec 2026", "28 Dec 2026", nil, nil, nil])
    }

    @Test func aDownloadSaysHowFarItIs() {
        func caption(_ status: PackStatus) -> String? { OfflineMapsView.caption(status, heldBack: nil) }
        #expect(caption(.available) == nil)
        #expect(caption(.installed(update: false)) == "Ready")
        #expect(caption(.installed(update: true)) == "Ready · Update available")
        #expect(caption(.downloading(received: 0, of: 310_000_000)) == "Starting…" && caption(.downloading(received: 127_500_000, of: 310_000_000)) == "41% of 310 MB")
        #expect(caption(.downloading(received: 1, of: 310_000_000)) == "0% of 310 MB" && caption(.downloading(received: 310_000_000, of: 310_000_000)) == "100% of 310 MB")
        #expect(caption(.stopped(received: 127_500_000, of: 310_000_000)) == "Stopped at 41%" && caption(.checking) == "Checking…" && caption(.installing) == "Unpacking…" && caption(.failed("Why")) == "Why")
        #expect(OfflineMapsView.percent(5, of: 0) == 0 && OfflineMapsView.percent(9, of: 5) == 100)
        #expect(OfflineMapsView.requiredSpace(mapBytes: 30_000_000, routingBytes: 40_000_000) == 310_000_000)
        #expect(OfflineMapsView.requiredSpace(mapBytes: 30_000_000, routingBytes: 0) == 230_000_000)
    }

    @Test func aWaitingDownloadNamesWhatItWaitsFor() {
        #expect(OfflineMapsView.caption(.downloading(received: 0, of: 100), heldBack: "Waiting for Wi-Fi") == "Waiting for Wi-Fi")
        #expect(OfflineMapsView.caption(.downloading(received: 41, of: 100), heldBack: "Waiting for Wi-Fi") == "41% · Waiting for Wi-Fi")
        #expect(OfflineMapsView.caption(.stopped(received: 41, of: 100), heldBack: "Waiting for Wi-Fi") == "Stopped at 41%")
    }

    @Test func aListThatIsOldOrMissingSaysSo() {
        func message(_ problem: OfflinePackStore.ListProblem?, made: String? = nil, isFetching: Bool = false) -> String? { OfflineMapsView.listMessage(problem, isFetching: isFetching, made: made) }
        #expect(message(nil) == nil && message(.unreachable, isFetching: true) == nil)
        #expect(message(.unreachable) == "Couldn't get the list of offline maps. Check your connection and try again.")
        #expect(message(.unreadable, made: "2026-12-29T06:00:00Z") == "This list is from 29 Dec 2026. It couldn't be refreshed just now.")
        #expect(message(.newerApp, made: "2026-12-29T06:00:00Z") == "This version of ClusterNav can't read the list of offline maps. Update the app.")
    }

    // MARK: With the real engine

    /// Plain ustar, as scripts/packs/lib/tar.mjs writes it.
    private func archive(of folder: URL) throws -> (data: Data, tiles: Int) {
        let names = (FileManager.default.enumerator(atPath: folder.path)?.compactMap { $0 as? String } ?? []).filter { $0.hasSuffix(".gph") }.sorted()
        var all = Data()
        for name in names {
            let data = try Data(contentsOf: folder.appending(path: name))
            var head = [UInt8](repeating: 0, count: 512)
            func write(_ text: String, _ at: Int) { head.replaceSubrange(at..<at + text.utf8.count, with: Array(text.utf8)) }
            let size = String(data.count, radix: 8)
            write(name, 0)
            write(String(repeating: "0", count: 11 - size.count) + size, 124)
            write("        ", 148)
            write("0", 156)
            let sum = String(head.reduce(0) { $0 + Int($1) }, radix: 8)
            write(String(repeating: "0", count: 6 - sum.count) + sum + "\0 ", 148)
            all += Data(head) + data + Data(count: (512 - data.count % 512) % 512)
        }
        return (all + Data(count: 1_024), names.count)
    }

    @Test(.enabled(if: OnDeviceEngineFactory.make() != nil)) func aRegionInstalledFromAnArchiveCanBeRoutedOn() async throws {
        let tiles = try Fixtures.routingTiles(), packed = try archive(of: tiles)
        try FileManager.default.removeItem(at: tiles)
        let from = ["lat": 36.0282, "lon": 14.2905], to = ["lat": 36.0300, "lon": 14.2795]
        host.data = try JSONSerialization.data(withJSONObject: [
            "schema": 1, "generated": "now", "licence": "-", "routing": ["build": "20261228", "valhalla": "3.9.2", "data": "2026-12-28"],
            "regions": [["id": "gz", "name": "Gozo", "group": "Test", "cells": [[504, 776, 777]],
                         "routing": ["format": "tiles-tar", "file": "gz-r20261228.tar", "bytes": packed.data.count, "tiles": packed.tiles, "probe": ["from": from, "to": to],
                                     "sha256": SHA256.hash(data: packed.data).map { String(format: "%02x", $0) }.joined()]]],
        ] as [String: Any])
        let store = store(), router = OnDeviceRouter(engine: try #require(OnDeviceEngineFactory.make()), packs: store)
        store.changeRoutingTiles = { router.changeTiles($0, completion: $1) }
        #expect(router.state == .empty)
        #expect(store.download("gz") == nil)
        try transfers.deliver("gz-r20261228.tar", packed.data)
        for _ in 0..<250 where store.status(of: "gz") != .installed(update: false) { try await Task.sleep(for: .milliseconds(20)) }
        #expect(store.status(of: "gz") == .installed(update: false) && router.state == .idle)
        let start = try #require(Coordinate(latitude: 36.0440, longitude: 14.2395)), end = try #require(Coordinate(latitude: 36.0378, longitude: 14.2945))
        #expect(router.covers(start, end))
        let client = OnDeviceDirectionsClient(router: router)
        func route() async -> Result<[PlannedCandidate], RouteRequestFailure> {
            await withCheckedContinuation { done in
                client.calculate(DirectionsQuery(origin: start, destination: end, avoidTolls: false, avoidHighways: false, alternatives: false)) { done.resume(returning: $0) }
            }
        }
        #expect(try await !(route().get()).isEmpty && router.state == .ready)
        store.remove("gz")
        for _ in 0..<250 where router.state != .empty { try await Task.sleep(for: .milliseconds(20)) }
        #expect(router.state == .empty && !router.covers(start, end))
        guard case .failure(.noOfflineMap) = await route() else { Issue.record("a route from nothing"); return }
    }
}
