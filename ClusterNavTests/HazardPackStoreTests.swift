import Foundation
import RideCore
import SQLite3
import Testing
@testable import ClusterNav

private final class HazardProtectionSpy: @unchecked Sendable {
    private let lock = NSLock()
    private var recorded: [(String, FileProtectionType)] = []

    func apply(_ url: URL, _ protection: FileProtectionType) throws {
        try FileManager.default.setAttributes([.protectionKey: protection], ofItemAtPath: url.path)
        lock.withLock { recorded.append((url.lastPathComponent, protection)) }
    }

    var calls: [(String, FileProtectionType)] { lock.withLock { recorded } }
}

private final class HazardOpenSpy: @unchecked Sendable {
    private let lock = NSLock()
    private var failInstalled = false

    func failNextInstalledOpen() { lock.withLock { failInstalled = true } }

    func open(_ url: URL) throws -> HazardPack {
        let fail = lock.withLock {
            guard failInstalled && !url.lastPathComponent.hasPrefix(".import-") else { return false }
            failInstalled = false
            return true
        }
        if fail { throw HazardPack.Failure.unreadable }
        return try HazardPack(url: url)
    }
}

@MainActor
struct HazardPackStoreTests {
    @Test func lookupIncludesTheOtherSideOfARegionBoundary() async throws {
        let store = HazardPackStore(directory: TestStorage.directory()), url = try source()
        try change("UPDATE meta SET value='0,-1,1,1' WHERE key='bbox'", in: url)
        _ = try await store.importPack(from: url)
        let rider = try #require(Coordinate(latitude: -0.0001, longitude: 0))
        let box = try #require(HazardBounds(south: -0.001, west: -0.001, north: 0.001, east: 0.02))
        let rows = try await store.hazards(near: rider, in: box)
        #expect(rows.contains { $0.id == 1001 })
    }

    @Test func reopeningRemovesOnlyAbandonedStagingFiles() async throws {
        let root = TestStorage.directory(), folder = root.appending(path: "Hazards")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for name in [".import-\(UUID()).sqlite", ".backup-\(UUID()).sqlite", ".other.sqlite"] {
            try Data().write(to: folder.appending(path: name))
        }
        _ = try await HazardPackStore(directory: root).installedPacks()
        #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path) == [".other.sqlite"])
    }

    private func source() throws -> URL {
        let directory = TestStorage.directory()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appending(path: "source.sqlite")
        try Fixtures.data("hazards.sqlite").write(to: url)
        return url
    }

    private func change(_ statement: String, in url: URL) throws {
        var database: OpaquePointer?
        #expect(sqlite3_open(url.path, &database) == SQLITE_OK)
        defer { sqlite3_close(database) }
        #expect(sqlite3_exec(database, statement, nil, nil, nil) == SQLITE_OK)
    }

    /// Imported packs survive reopening and have the protection needed while the phone is locked.
    @Test func importsAndReopensProtectedData() async throws {
        let root = TestStorage.directory(), spy = HazardProtectionSpy()
        let store = HazardPackStore(directory: root, setProtection: spy.apply)
        let installed = try await store.importPack(from: source())
        #expect(installed.metadata.region == "Fixture" && installed.metadata.count == 9 && installed.bytes > 0)
        let folder = root.appending(path: "Hazards", directoryHint: .isDirectory)
        let file = folder.appending(path: installed.id)
        #expect(spy.calls.contains { $0.0 == "Hazards" && $0.1 == .completeUntilFirstUserAuthentication })
        #expect(spy.calls.contains { $0.0.hasPrefix(".import-") && $0.1 == .completeUntilFirstUserAuthentication })
        #expect(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
        #expect(try file.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
        let reopened = HazardPackStore(directory: root)
        let packs = try await reopened.installedPacks()
        #expect(packs.count == 1 && packs.first?.id == installed.id)
    }

    /// A malformed replacement cannot displace the last good pack.
    @Test func invalidImportLeavesTheInstalledPackAlone() async throws {
        let store = HazardPackStore(directory: TestStorage.directory())
        let original = try await store.importPack(from: source())
        let invalid = try source()
        try change("UPDATE meta SET value='other' WHERE key='format'", in: invalid)
        await #expect(throws: HazardPack.Failure.self) { try await store.importPack(from: invalid) }
        let packs = try await store.installedPacks()
        #expect(packs.count == 1 && packs.first?.id == original.id && packs.first?.metadata.count == 9)
    }

    @Test func oneDamagedPackDoesNotHideTheOthers() async throws {
        let root = TestStorage.directory(), store = HazardPackStore(directory: root)
        let good = try await store.importPack(from: source())
        try Data("damaged".utf8).write(to: root.appending(path: "Hazards/damaged.sqlite"))
        let reopened = HazardPackStore(directory: root)
        #expect(try await reopened.installedPacks().map(\.id) == [good.id])
        #expect(try await reopened.unreadablePacks() == ["damaged.sqlite"])
        try await reopened.removeUnreadable()
        #expect(try await reopened.unreadablePacks().isEmpty)
        #expect(try await reopened.installedPacks().count == 1)
    }

    /// A WAL-mode database may need side files, so it cannot replace a self-contained pack.
    @Test func refusesPacksThatNeedAWal() async throws {
        let store = HazardPackStore(directory: TestStorage.directory()), wal = try source()
        try change("PRAGMA journal_mode=WAL", in: wal)
        await #expect(throws: HazardPack.Failure.self) { try await store.importPack(from: wal) }
        let packs = try await store.installedPacks()
        #expect(packs.isEmpty)
    }

    /// Reimporting a region replaces it rather than leaving two conflicting copies.
    @Test func replacesTheSameRegionAtomically() async throws {
        let root = TestStorage.directory(), store = HazardPackStore(directory: root)
        let original = try await store.importPack(from: source()), newer = try source()
        try change("UPDATE meta SET value='2026-02-01' WHERE key='source_date'", in: newer)
        let replacement = try await store.importPack(from: newer)
        let reopened = HazardPackStore(directory: root), packs = try await reopened.installedPacks()
        #expect(replacement.id == original.id && packs.count == 1 && packs.first?.metadata.sourceDate == "2026-02-01")
    }

    /// A failure after replacement restores the previous file instead of losing it.
    @Test func failedFinalOpenRestoresThePreviousPack() async throws {
        let root = TestStorage.directory(), spy = HazardOpenSpy()
        let store = HazardPackStore(directory: root, openPack: spy.open)
        let original = try await store.importPack(from: source()), newer = try source()
        try change("UPDATE meta SET value='2026-02-01' WHERE key='source_date'", in: newer)
        spy.failNextInstalledOpen()
        await #expect(throws: HazardPack.Failure.self) { try await store.importPack(from: newer) }
        let reopened = HazardPackStore(directory: root), packs = try await reopened.installedPacks()
        #expect(packs.count == 1 && packs.first?.id == original.id && packs.first?.metadata.sourceDate == "2026-01-01")
        let box = try #require(HazardBounds(south: -0.001, west: -0.001, north: 0.001, east: 0.02))
        let rider = try #require(Coordinate(latitude: 0, longitude: 0))
        let rows = try await store.hazards(near: rider, in: box)
        #expect(Set(rows.map(\.id)) == [1001, 1002])
    }

    /// A link must not leave an imported pack pointing outside protected storage.
    @Test func refusesSymbolicLinks() async throws {
        let store = HazardPackStore(directory: TestStorage.directory()), original = try source()
        let link = original.deletingLastPathComponent().appending(path: "link.sqlite")
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: original)
        await #expect(throws: HazardPack.Failure.self) { try await store.importPack(from: link) }
    }

    /// Packs outside the rider's region do not contribute nearby warnings.
    @Test func queriesOnlyPacksCoveringTheRider() async throws {
        let root = TestStorage.directory(), store = HazardPackStore(directory: root)
        _ = try await store.importPack(from: source())
        let other = try source()
        try change("UPDATE meta SET value='Other' WHERE key='region'; UPDATE meta SET value='10,10,20,20' WHERE key='bbox'", in: other)
        _ = try await store.importPack(from: other)
        let box = try #require(HazardBounds(south: -0.001, west: -0.001, north: 0.001, east: 0.02))
        let covered = try #require(Coordinate(latitude: 0, longitude: 0))
        let outside = try #require(Coordinate(latitude: 30, longitude: 30))
        let reopened = HazardPackStore(directory: root)
        let afterReopen = try await reopened.hazards(near: covered, in: box)
        #expect(Set(afterReopen.map(\.id)) == [1001, 1002])
        let rows = try await store.hazards(near: covered, in: box)
        let absent = try await store.hazards(near: outside, in: box)
        #expect(Set(rows.map(\.id)) == [1001, 1002] && absent.isEmpty)
    }

    /// Deletion removes the file and makes its alerts unavailable immediately.
    @Test func removesAnInstalledPack() async throws {
        let root = TestStorage.directory(), store = HazardPackStore(directory: root)
        let pack = try await store.importPack(from: source())
        try await store.remove(id: pack.id)
        let packs = try await store.installedPacks()
        #expect(packs.isEmpty)
        #expect(!FileManager.default.fileExists(atPath: root.appending(path: "Hazards/\(pack.id)").path))
    }
}
