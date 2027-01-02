import CryptoKit
import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

private final class VaultWriteSpy: @unchecked Sendable {
    private let lock = NSLock()
    private let forbidden: [Data]
    private var writes: [(URL, Data.WritingOptions)] = []
    private var exclusions: [URL] = []
    private var failsIndex = false
    init(forbidden: [Data]) { self.forbidden = forbidden }

    func write(_ data: Data, to url: URL, options: Data.WritingOptions) throws {
        guard !forbidden.contains(where: { data.range(of: $0) != nil }) else { throw CocoaError(.fileWriteUnknown) }
        lock.lock(); writes.append((url, options)); let fail = failsIndex && url.lastPathComponent == "index.sealed"; lock.unlock()
        if fail { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: options)
    }
    func exclude(_ url: URL) { lock.lock(); exclusions.append(url); lock.unlock() }
    func failIndexWrites(_ fail: Bool) { lock.lock(); failsIndex = fail; lock.unlock() }
    var recordedWrites: [(URL, Data.WritingOptions)] { lock.lock(); defer { lock.unlock() }; return writes }
    var excluded: [URL] { lock.lock(); defer { lock.unlock() }; return exclusions }
}

private actor PausedVaultKeys: VaultKeyStore {
    nonisolated var biometricState: VaultBiometricState { .unknown }
    private var held: CheckedContinuation<SymmetricKey, Never>?
    private var started: CheckedContinuation<Void, Never>?
    var hasRequest: Bool { held != nil }
    private(set) var didReturnKey = false
    func exists() async throws -> Bool { false }
    func key(reason: String) async throws -> SymmetricKey {
        defer { didReturnKey = true }
        if held != nil { return SymmetricKey(size: .bits256) }
        return await withCheckedContinuation { continuation in
            held = continuation
            started?.resume()
            started = nil
        }
    }
    func delete() async throws {}
    func rebind(reason: String) async throws {}
    func waitForRequest() async {
        if held != nil { return }
        await withCheckedContinuation { started = $0 }
    }
    func release() { held?.resume(returning: SymmetricKey(size: .bits256)); held = nil }
}

@MainActor
private final class PausedVaultRebind: VaultKeyStore {
    nonisolated var biometricState: VaultBiometricState { .unknown }
    private let stored = SymmetricKey(size: .bits256)
    private var held: CheckedContinuation<Void, Never>?
    var requested: Bool { held != nil }
    private(set) var replied = false

    func exists() async throws -> Bool { true }
    func key(reason: String) async throws -> SymmetricKey { stored }
    func delete() async throws {}
    func rebind(reason: String) async throws {
        await withCheckedContinuation { held = $0 }
        replied = true
    }
    func succeed() { held?.resume(); held = nil }
}

private actor PausedVaultDeletion: VaultKeyStore {
    nonisolated var biometricState: VaultBiometricState { .unknown }
    private var stored: SymmetricKey?
    private var held: CheckedContinuation<Void, Never>?
    private var started: CheckedContinuation<Void, Never>?
    func exists() async throws -> Bool { stored != nil }
    func key(reason: String) async throws -> SymmetricKey {
        if let stored { return stored }
        let key = SymmetricKey(size: .bits256)
        stored = key
        return key
    }
    func delete() async throws {
        await withCheckedContinuation { continuation in
            held = continuation
            started?.resume()
            started = nil
        }
        stored = nil
    }
    func rebind(reason: String) async throws {}
    func waitForDeletion() async {
        if held != nil { return }
        await withCheckedContinuation { started = $0 }
    }
    func release() { held?.resume(); held = nil }
}

@MainActor
struct DocumentVaultTests {
    @Test func orphanCleanupFailureDoesNotHideReadableDocuments() async throws {
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers())
        try #require(await vault.unlock(reason: "Open documents"))
        try await vault.add(secret, kind: .other, title: "Valid", expiry: nil, contentType: .pdf, now: now)
        vault.lock()
        try Data([0]).write(to: vault.folder.appendingPathComponent("orphan.sealed"))
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: vault.folder.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: vault.folder.path) }
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(vault.documents.first?.title == "Valid" && vault.problem != nil)
    }

    @Test func twoUnlocksCannotReplaceTheFirstPrompt() async throws {
        let keys = PausedVaultKeys(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        let first = Task { await vault.unlock(reason: "First") }
        await keys.waitForRequest()
        #expect(!(await vault.unlock(reason: "Second")))
        await keys.release()
        #expect(await first.value)
    }

    @Test func captureLocksAndPreventsReopeningUntilCaptureStops() async throws {
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers())
        try #require(await vault.unlock(reason: "Open documents"))
        vault.captureChanged(true)
        #expect(vault.state != .unlocked && vault.documents.isEmpty)
        #expect(!(await vault.unlock(reason: "Recorded")))
        vault.captureChanged(false)
        #expect(await vault.unlock(reason: "Open documents"))
    }

    private let storage = TestStorage.directory()
    private let secret = Data("private-test-document-never-written-unsealed".utf8)
    private let now = Date(timeIntervalSince1970: 1_700_000_000)

    private func timers() -> ManualRideTimers { ManualRideTimers(clock: ManualClock()) }

    /// Documents are written sealed, opened from memory and forgotten on lock.
    @Test func documentLifecycleUsesOnlyProtectedSealedWrites() async throws {
        let title = "Private policy title"
        let keys = FakeVaultKeyStore(), spy = VaultWriteSpy(forbidden: [secret, Data(title.utf8)]), timer = timers()
        let io = RecordIO.vault(write: { try spy.write($0, to: $1, options: $2) }, excludeFromBackup: { spy.exclude($0) })
        let vault = DocumentVault(directory: storage, keys: keys, timers: timer, io: io)
        #expect(vault.state == .empty)
        #expect(await vault.unlock(reason: "Open documents"))
        let document = try await vault.add(secret, kind: .insurance, title: title, expiry: nil, contentType: .pdf, now: now)
        #expect(vault.documents.map(\.id) == [document.id])
        #expect(try vault.open(document.id) == secret)
        #expect(spy.recordedWrites.count == 3 && spy.recordedWrites.allSatisfy { $0.1.contains(.atomic) && $0.1.contains(.completeFileProtection) })
        #expect(spy.recordedWrites.map { $0.0.lastPathComponent } == ["index.sealed", document.id.uuidString.lowercased() + ".sealed", "index.sealed"])
        #expect(spy.excluded.contains(vault.folder) && spy.excluded.contains { $0.lastPathComponent == "index.sealed" })
        #expect(spy.excluded.contains { $0.lastPathComponent == document.id.uuidString.lowercased() + ".sealed" })
        vault.lock()
        #expect(vault.state == .locked && vault.documents.isEmpty)
        #expect(throws: VaultError.locked) { try vault.open(document.id) }
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(try vault.open(document.id) == secret)
        try vault.delete(document.id)
        #expect(vault.documents.isEmpty)
        let file = vault.folder.appendingPathComponent(document.id.uuidString.lowercased() + ".sealed")
        #expect(!FileManager.default.fileExists(atPath: file.path))
        try await vault.deleteAll()
        let existsAfterDelete = try await keys.exists()
        #expect(vault.state == .empty && !existsAfterDelete)
    }

    /// An encrypted file not named by the authenticated index is removed on unlock.
    @Test func orphanedSealedFilesAreRemoved() async throws {
        let keys = FakeVaultKeyStore(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        let id = UUID(), key = try await keys.key(reason: "Open documents")
        let sealed = try VaultCrypto.seal(Data("orphan".utf8), using: key, id: id, purpose: .file)
        let orphan = vault.folder.appendingPathComponent(id.uuidString.lowercased() + ".sealed")
        let malformed = vault.folder.appendingPathComponent("orphan.sealed")
        try RecordIO.vault.write(sealed, orphan)
        try RecordIO.vault.write(sealed, malformed)
        vault.lock()
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(!FileManager.default.fileExists(atPath: orphan.path) && !FileManager.default.fileExists(atPath: malformed.path)
                && vault.documents.count == 1)
    }

    /// Cut off between the two, a first document without a list would shut the vault for good.
    @Test func theListIsThereBeforeTheFirstDocument() async throws {
        let spy = VaultWriteSpy(forbidden: [secret])
        let io = RecordIO(write: { try spy.write($0, to: $1, options: [.atomic]) }, excludeFromBackup: { spy.exclude($0) })
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers(), io: io)
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        #expect(spy.recordedWrites.first?.0.lastPathComponent == "index.sealed")
    }

    @Test func aDamagedListCanBeDiscarded() async throws {
        let keys = FakeVaultKeyStore(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        vault.lock()
        try Data("damaged".utf8).write(to: vault.folder.appendingPathComponent("index.sealed"))
        #expect(!(await vault.unlock(reason: "Open documents")))
        #expect(vault.state == .locked && vault.canDeleteAll && vault.problem?.contains("damaged") == true)
        try await vault.deleteAll()
        #expect(vault.state == .empty)
        #expect(await vault.unlock(reason: "Open documents"))
    }

    /// Losing the key must not create a replacement over existing sealed files.
    @Test func missingKeyIsReportedWithoutReplacingIt() async throws {
        let keys = FakeVaultKeyStore(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .registration, title: "RC", expiry: nil, contentType: .pdf, now: now)
        vault.lock()
        try await keys.delete()
        #expect(!(await vault.unlock(reason: "Open documents")))
        let existsAfterLoss = try await keys.exists()
        #expect(vault.state == .keyLost && keys.creationCount == 1 && !existsAfterLoss)
    }

    /// A reopened vault with a lost key keeps the sealed files until explicitly discarded.
    @Test func lostKeyDocumentsCanBeExplicitlyDiscarded() async throws {
        let keys = FakeVaultKeyStore(), first = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await first.unlock(reason: "Open documents"))
        let item = try await first.add(secret, kind: .licence, title: "Private", expiry: nil, contentType: .pdf, now: now)
        first.lock()
        try await keys.delete()
        let reopened = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(!(await reopened.unlock(reason: "Open documents")))
        #expect(reopened.state == .keyLost && reopened.canDeleteAll)
        let file = reopened.folder.appendingPathComponent(item.id.uuidString.lowercased() + ".sealed")
        #expect(FileManager.default.fileExists(atPath: file.path))
        try await reopened.deleteAll()
        #expect(reopened.state == .empty && keys.creationCount == 1)
        #expect(!FileManager.default.fileExists(atPath: file.path))
        #expect(!FileManager.default.fileExists(atPath: reopened.folder.appendingPathComponent("index.sealed").path))
    }

    /// Two minutes without interaction drops the unlocked index and key.
    @Test func inactivityLocksTheVault() async throws {
        let timer = timers(), vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timer)
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .other, title: "Other", expiry: nil, contentType: .pdf, now: now)
        timer.advance(by: .seconds(119))
        #expect(vault.state == .unlocked)
        vault.touch()
        timer.advance(by: .seconds(119))
        #expect(vault.state == .unlocked)
        timer.advance(by: .seconds(1))
        #expect(vault.state == .locked && vault.documents.isEmpty)
    }

    /// Large photos become bounded JPEGs before they are sealed.
    @Test func imagesAreReencodedAtMostThreeThousandPixels() async throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 4_000, height: 100), format: format).image { _ in }
        let input = try #require(image.pngData())
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        let item = try await vault.add(input, kind: .other, title: "Photo", expiry: nil, contentType: .image, now: now)
        let output = try vault.open(item.id)
        let decoded = try #require(UIImage(data: output)?.cgImage)
        #expect(decoded.width == 3_000 && decoded.height <= 3_000 && output.prefix(2) == Data([0xff, 0xd8]))
    }

    /// An unlock that returns after a lock must not expose its key or index.
    @Test func lockingCancelsAnInFlightUnlock() async {
        let keys = PausedVaultKeys(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        let unlocking = Task { await vault.unlock(reason: "Open documents") }
        await keys.waitForRequest()
        vault.lock()
        await keys.release()
        let unlocked = await unlocking.value
        #expect(!unlocked && vault.state == .empty && vault.documents.isEmpty)
    }

    /// A temporary system interruption may end before authentication returns.
    @Test func transientInactivityCanFinishAnUnlockAfterReactivation() async {
        let keys = PausedVaultKeys(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        let unlocking = Task { await vault.unlock(reason: "Open documents") }
        await keys.waitForRequest()
        vault.sceneChanged(active: false, background: false)
        vault.sceneChanged(active: true, background: false)
        await keys.release()
        let unlocked = await unlocking.value
        #expect(unlocked && vault.state == .unlocked)
    }

    @Test func rebindSuccessWhileInactiveKeepsVaultLockedAfterActivation() async throws {
        let keys = PausedVaultRebind(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        try #require(await vault.unlock(reason: "Open documents"))
        let item = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        var result: Bool?
        let rebinding = Task { result = await vault.rebind(reason: "Update Face ID") }
        defer { rebinding.cancel(); keys.succeed(); vault.lock() }
        for _ in 0..<1_000 where !keys.requested { await Task.yield() }
        try #require(keys.requested)
        vault.sceneChanged(active: false, background: false)
        keys.succeed()
        for _ in 0..<1_000 where !keys.replied { await Task.yield() }
        try #require(keys.replied)
        #expect(vault.state == .locked && vault.documents.isEmpty)

        vault.sceneChanged(active: true, background: false)
        for _ in 0..<1_000 where result == nil { await Task.yield() }
        #expect(result == true)
        #expect(vault.state == .locked && vault.documents.isEmpty)
        #expect(throws: VaultError.locked) { try vault.open(item.id) }
    }

    enum UnlockEvent: CaseIterable { case activate, background, lock, neverActive }

    /// Face ID answers before its own animation has gone and the app is active again.
    @Test(arguments: UnlockEvent.allCases)
    func documentsAppearAsSoonAsFaceIDSucceeds(_ event: UnlockEvent) async throws {
        let clock = ManualClock(), manual = ManualRideTimers(clock: clock)
        let keys = PausedVaultKeys(), vault = DocumentVault(directory: storage, keys: keys, timers: manual)
        let unlocking = Task { await vault.unlock(reason: "Open documents") }
        defer { vault.lock() }
        await keys.waitForRequest()
        vault.sceneChanged(active: false, background: false)
        await keys.release()
        #expect(await unlocking.value)
        #expect(vault.state == .unlocked, "without waiting for the app to become active")

        switch event {
        case .activate:
            vault.sceneChanged(active: true, background: false)
            manual.advance(by: .seconds(10))
            #expect(vault.state == .unlocked)
            vault.sceneChanged(active: false, background: false)
        case .background: vault.sceneChanged(active: false, background: true)
        case .lock: vault.lock()
        case .neverActive: manual.advance(by: .seconds(3))
        }
        #expect(vault.state != .unlocked && vault.documents.isEmpty)
    }

    @Test func aDocumentLoadedWhileTheVaultLocksIsNotHandedOver() async throws {
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers())
        try #require(await vault.unlock(reason: "Open documents"))
        let item = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        #expect(try await vault.load(item.id) == secret)
        let loading = Task { try await vault.load(item.id) }
        await Task.yield()
        vault.lock()
        await #expect(throws: VaultError.locked) { try await loading.value }
    }

    /// A background transition invalidates a pending authentication even after returning.
    @Test func backgroundingCancelsAnInFlightUnlock() async {
        let keys = PausedVaultKeys(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        let unlocking = Task { await vault.unlock(reason: "Open documents") }
        await keys.waitForRequest()
        vault.sceneChanged(active: false, background: true)
        vault.sceneChanged(active: true, background: false)
        await keys.release()
        let unlocked = await unlocking.value
        #expect(!unlocked && vault.state == .empty)
    }

    /// A known sealed file remains readable if its UUID filename uses uppercase letters.
    @Test func knownDocumentWithUppercaseFilenameIsNotDiscarded() async throws {
        let keys = FakeVaultKeyStore(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        let item = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        let lower = vault.folder.appendingPathComponent(item.id.uuidString.lowercased() + ".sealed")
        let upper = vault.folder.appendingPathComponent(item.id.uuidString.uppercased() + ".sealed")
        let intermediate = vault.folder.appendingPathComponent("rename.tmp")
        try FileManager.default.moveItem(at: lower, to: intermediate)
        try FileManager.default.moveItem(at: intermediate, to: upper)
        vault.lock()
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(try vault.open(item.id) == secret)
    }

    /// Deleting the key and unlocking must not overlap into an unusable unlocked state.
    @Test func deleteAllPreventsUnlockUntilKeyDeletionFinishes() async throws {
        let keys = PausedVaultDeletion(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try await vault.add(secret, kind: .other, title: "Other", expiry: nil, contentType: .pdf, now: now)
        let deleting = Task { try await vault.deleteAll() }
        await keys.waitForDeletion()
        let unlockedDuringDeletion = await vault.unlock(reason: "Open documents")
        await keys.release()
        try await deleting.value
        #expect(!unlockedDuringDeletion && vault.state == .empty && vault.documents.isEmpty)
    }

    /// Missing document files stay visible as missing rather than disappearing from the index.
    @Test func missingFilesAreMarkedOnUnlock() async throws {
        let keys = FakeVaultKeyStore(), vault = DocumentVault(directory: storage, keys: keys, timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        let item = try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        try FileManager.default.removeItem(at: vault.folder.appendingPathComponent(item.id.uuidString.lowercased() + ".sealed"))
        vault.lock()
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(vault.documents.map(\.id) == [item.id] && vault.missingDocuments.contains(item.id))
        #expect(throws: VaultError.missing) { try vault.open(item.id) }
    }

    /// A failed index replacement leaves the previously saved document intact.
    @Test func failedIndexWriteDoesNotReplaceTheSavedList() async throws {
        let spy = VaultWriteSpy(forbidden: [secret]), keys = FakeVaultKeyStore()
        let io = RecordIO.vault(write: { try spy.write($0, to: $1, options: $2) }, excludeFromBackup: { spy.exclude($0) })
        let vault = DocumentVault(directory: storage, keys: keys, timers: timers(), io: io)
        #expect(await vault.unlock(reason: "Open documents"))
        let first = try await vault.add(secret, kind: .insurance, title: "Insurance", expiry: nil, contentType: .pdf, now: now)
        spy.failIndexWrites(true)
        await #expect(throws: VaultError.unavailable) {
            try await vault.add(secret, kind: .licence, title: "Licence", expiry: nil, contentType: .pdf, now: now)
        }
        spy.failIndexWrites(false)
        vault.lock()
        #expect(await vault.unlock(reason: "Open documents"))
        let opened = try vault.open(first.id)
        #expect(vault.documents.map(\.id) == [first.id] && opened == secret)
        let files = try FileManager.default.contentsOfDirectory(at: vault.folder, includingPropertiesForKeys: nil)
        #expect(files.filter { $0.pathExtension == "sealed" }.count == 2)
    }

    /// The vault refuses a twenty-first document and a document above its size cap.
    @Test func documentCountAndSizeLimitsAreEnforced() async throws {
        let vault = DocumentVault(directory: storage, keys: FakeVaultKeyStore(), timers: timers())
        #expect(await vault.unlock(reason: "Open documents"))
        let oversized = Data(repeating: 0, count: DocumentVault.maxBytes + 1)
        await #expect(throws: VaultError.tooLarge) {
            try await vault.add(oversized, kind: .other, title: "Large", expiry: nil, contentType: .pdf, now: now)
        }
        for _ in 0..<DocumentVault.maxDocuments {
            _ = try await vault.add(secret, kind: .other, title: "Other", expiry: nil, contentType: .pdf, now: now)
        }
        await #expect(throws: VaultError.tooMany) {
            try await vault.add(secret, kind: .other, title: "Extra", expiry: nil, contentType: .pdf, now: now)
        }
        #expect(vault.documents.count == DocumentVault.maxDocuments)
    }
}
