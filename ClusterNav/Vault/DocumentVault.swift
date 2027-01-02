import CryptoKit
import Foundation
import Observation
import UIKit

@MainActor
@Observable
final class DocumentVault {
    enum State: Equatable { case empty, locked, unlocked, keyLost }

    private struct Index: Codable {
        let schemaVersion: Int
        var documents: [VaultDocument]
    }

    static let maxDocuments = 20
    nonisolated static let maxBytes = 15 * 1_024 * 1_024
    private static let maxIndexBytes = 128 * 1_024
    private static let idleTime: Duration = .seconds(120)
    private static let activationTime: Duration = .seconds(3)

    let folder: URL
    let reminders: VaultExpiryReminders?
    private(set) var state: State = .empty
    private(set) var unlocking = false
    private(set) var captured = false
    @ObservationIgnored private var captureObserver: NotificationToken?
    private(set) var documents: [VaultDocument] = []
    private(set) var missingDocuments: Set<UUID> = []
    private(set) var problem: String?
    private(set) var deletionNeedsRetry = false
    /// The key opened, and the list of documents didn't.
    private(set) var listIsDamaged = false
    var canDeleteAll: Bool { state == .unlocked || state == .keyLost || deletionNeedsRetry || listIsDamaged }

    @ObservationIgnored private let keys: any VaultKeyStore
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let io: RecordIO
    @ObservationIgnored private let files: FileManager
    @ObservationIgnored private var key: SymmetricKey?
    @ObservationIgnored private var idle: TimerToken?
    @ObservationIgnored private var activationDeadline: TimerToken?
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var hasSealedFiles = false
    @ObservationIgnored private var deleting = false
    @ObservationIgnored private var sceneIsActive = true
    @ObservationIgnored private var pendingActivation: AsyncStream<Void>.Continuation?

    init(directory: URL, keys: any VaultKeyStore, timers: RideTimers, io: RecordIO = .vault,
         files: FileManager = .default, reminders: VaultExpiryReminders? = nil) {
        folder = directory.appendingPathComponent("Vault", isDirectory: true)
        self.reminders = reminders
        self.keys = keys
        self.timers = timers
        self.io = io
        self.files = files
        captureObserver = NotificationToken(UIScreen.capturedDidChangeNotification) { [weak self] _ in
            MainActor.assumeIsolated { self?.refreshCapture() }
        }
        refreshCapture()
        do {
            hasSealedFiles = try !sealedFiles().isEmpty
            state = hasSealedFiles ? .locked : .empty
        } catch {
            hasSealedFiles = true
            state = .locked
            problem = "Documents can't be opened right now."
        }
    }

    private func refreshCapture() {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        captureChanged(scenes.contains { $0.screen.isCaptured })
    }

    func captureChanged(_ active: Bool) {
        captured = active
        if active { lock() }
    }

    func unlock(reason: String) async -> Bool {
        guard !unlocking, !captured, state != .unlocked, !deleting, !deletionNeedsRetry, sceneIsActive, !Task.isCancelled else { return false }
        unlocking = true
        defer { unlocking = false }
        invalidateUnlock()
        listIsDamaged = false
        let attempt = generation
        do {
            let sealed = try sealedFiles()
            hasSealedFiles = !sealed.isEmpty
            let exists = try await keys.exists()
            guard generation == attempt, sceneIsActive, !Task.isCancelled else { return false }
            if !exists, hasSealedFiles {
                state = .keyLost
                problem = "These documents can no longer be opened on this phone."
                return false
            }
            let candidate = try await keys.key(reason: reason)
            guard generation == attempt, !Task.isCancelled else { return false }
            let indexURL = folder.appendingPathComponent("index.sealed")
            let indexExists = sealed.contains { $0.lastPathComponent == indexURL.lastPathComponent }
            let index: Index
            if indexExists {
                let data = try Self.read(indexURL, limit: Self.maxIndexBytes + 28)
                do {
                    let plain = try VaultCrypto.open(data, using: candidate, id: VaultCrypto.indexID, purpose: .index)
                    index = try JSONDecoder().decode(Index.self, from: plain)
                } catch { throw VaultError.corrupt }
                guard index.schemaVersion == 1 else { throw VaultError.unsupportedSchema }
                guard valid(index) else { throw VaultError.corrupt }
            } else if !sealed.isEmpty {
                throw VaultError.corrupt
            } else {
                index = Index(schemaVersion: 1, documents: [])
            }
            let known = Set(index.documents.map(\.id))
            var cleanupFailed = false
            for url in sealed where url.lastPathComponent != "index.sealed" {
                if let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent), known.contains(id) {
                    let canonical = fileURL(id)
                    if url.lastPathComponent != canonical.lastPathComponent, !files.fileExists(atPath: canonical.path) {
                        do { try files.moveItem(at: url, to: canonical) }
                        catch { cleanupFailed = true }
                    }
                    continue
                }
                do { try files.removeItem(at: url) }
                catch { cleanupFailed = true }
            }
            missingDocuments = Set(index.documents.filter { !files.fileExists(atPath: fileURL($0.id).path) }.map(\.id))
            documents = index.documents
            key = candidate
            state = .unlocked
            problem = cleanupFailed ? "Some sealed files couldn't be tidied up. Try unlocking again later." : nil
            refreshExpiryReminders()
            touch()
            // The app stays inactive while the Face ID animation goes away. Waiting for its end
            // would hold the documents back from the rider who has just proved who they are.
            if !sceneIsActive {
                activationDeadline = timers.schedule(after: Self.activationTime) { [weak self] in self?.lock() }
            }
            return true
        } catch {
            guard generation == attempt, !Task.isCancelled else { return false }
            key = nil
            documents = []
            missingDocuments = []
            state = hasSealedFiles ? .locked : .empty
            if case VaultError.corrupt = error {
                listIsDamaged = true
                problem = "The list of documents is damaged, so they can't be opened. You can delete them all and start again."
                return false
            }
            problem = hasSealedFiles ? "Couldn't open the documents. Check the phone's passcode and try again."
                : "Documents need a device passcode. Check that one is set and try again."
            return false
        }
    }

    func lock() {
        clear(preservingPendingUnlock: false)
    }

    func sceneChanged(active: Bool, background: Bool) {
        sceneIsActive = active
        if active {
            refreshCapture()
            activationDeadline?.cancel()
            activationDeadline = nil
            pendingActivation?.yield(())
        }
        else { clear(preservingPendingUnlock: !background && state != .unlocked) }
    }

    private func invalidateUnlock() {
        generation += 1
        pendingActivation?.finish()
        pendingActivation = nil
    }

    private func clear(preservingPendingUnlock: Bool) {
        if !preservingPendingUnlock { invalidateUnlock() }
        idle?.cancel()
        idle = nil
        activationDeadline?.cancel()
        activationDeadline = nil
        key = nil
        documents = []
        missingDocuments = []
        if state != .keyLost { state = hasSealedFiles ? .locked : .empty }
    }

    func touch() {
        guard state == .unlocked else { return }
        idle?.cancel()
        idle = timers.schedule(after: Self.idleTime) { [weak self] in self?.lock() }
    }

    func setExpiryReminders(_ on: Bool) async {
        guard state == .unlocked else { return }
        await reminders?.setEnabled(on)
        if state == .unlocked { refreshExpiryReminders() }
    }

    private func refreshExpiryReminders() {
        reminders?.refresh(documents.filter { !missingDocuments.contains($0.id) })
    }

    func takeBiometricRebindOffer() async -> Bool {
        guard state == .unlocked else { return false }
        let attempt = generation
        if !sceneIsActive {
            let (activations, continuation) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
            pendingActivation = continuation
            for await _ in activations where sceneIsActive { break }
            if generation == attempt { pendingActivation = nil }
        }
        guard generation == attempt, state == .unlocked, sceneIsActive, !Task.isCancelled else { return false }
        do {
            let offer = try await keys.takeBiometricRebindOffer()
            return generation == attempt && state == .unlocked && sceneIsActive && offer
        } catch {
            if generation == attempt { problem = "Couldn't check whether biometric settings changed." }
            return false
        }
    }

    func rebind(reason: String) async -> Bool {
        guard state == .unlocked else { return false }
        let attempt = generation
        do {
            try await keys.rebind(reason: reason)
            return true
        } catch {
            if generation == attempt { problem = "Couldn't finish rebinding the documents. Unlock again to continue." }
            return false
        }
    }

    @discardableResult
    func add(_ data: Data, kind: VaultDocument.Kind, title: String, expiry: Date?,
             contentType: VaultDocument.ContentType, now: Date) async throws -> VaultDocument {
        guard state == .unlocked, let key else { throw VaultError.locked }
        guard documents.count < Self.maxDocuments else { throw VaultError.tooMany }
        guard data.count <= Self.maxBytes else { throw VaultError.tooLarge }
        let attempt = generation, id = UUID()
        let (sealed, size) = try await Task.detached(priority: .userInitiated) {
            let plain = contentType == .image ? try VaultImage.jpeg(data) : data
            guard !plain.isEmpty, plain.count <= Self.maxBytes else { throw VaultError.tooLarge }
            return (try VaultCrypto.seal(plain, using: key, id: id, purpose: .file), plain.count)
        }.value
        guard generation == attempt, state == .unlocked, !Task.isCancelled else { throw VaultError.locked }
        guard documents.count < Self.maxDocuments else { throw VaultError.tooMany }
        let name = String(title.trimmingCharacters(in: .whitespacesAndNewlines).prefix(120))
        let document = VaultDocument(id: id, kind: kind, title: name.isEmpty ? kind.title : name,
                                     expiry: expiry, added: now, contentType: contentType, size: size)
        try prepareFolder()
        let url = fileURL(document.id)
        do {
            // Cut off after a first document without a list, the vault couldn't be opened again.
            if !files.fileExists(atPath: folder.appendingPathComponent("index.sealed").path) { try writeIndex([], key: key) }
            try io.write(sealed, url)
            try io.excludeFromBackup(url)
            try writeIndex(documents + [document], key: key)
        } catch {
            try? files.removeItem(at: url)
            throw VaultError.unavailable
        }
        documents.append(document)
        hasSealedFiles = true
        refreshExpiryReminders()
        return document
    }

    func open(_ id: UUID) throws -> Data {
        guard state == .unlocked, let key else { throw VaultError.locked }
        guard let document = documents.first(where: { $0.id == id }), !missingDocuments.contains(id) else { throw VaultError.missing }
        let sealed = try Self.read(fileURL(id), limit: Self.maxBytes + 28)
        do {
            let plain = try VaultCrypto.open(sealed, using: key, id: id, purpose: .file)
            guard plain.count == document.size else { throw VaultError.corrupt }
            touch()
            return plain
        } catch {
            throw VaultError.corrupt
        }
    }

    /// Read and decrypted away from the main thread, which would otherwise stand still for a large scan.
    func load(_ id: UUID) async throws -> Data {
        guard state == .unlocked, let key else { throw VaultError.locked }
        guard let document = documents.first(where: { $0.id == id }), !missingDocuments.contains(id) else { throw VaultError.missing }
        let attempt = generation, url = fileURL(id)
        let plain = try await Task.detached(priority: .userInitiated) {
            let sealed = try Self.read(url, limit: Self.maxBytes + 28)
            guard let plain = try? VaultCrypto.open(sealed, using: key, id: id, purpose: .file),
                  plain.count == document.size else { throw VaultError.corrupt }
            return plain
        }.value
        guard generation == attempt, state == .unlocked else { throw VaultError.locked }
        return plain
    }

    func delete(_ id: UUID) throws {
        guard state == .unlocked, let key else { throw VaultError.locked }
        guard documents.contains(where: { $0.id == id }) else { throw VaultError.missing }
        let remaining = documents.filter { $0.id != id }
        try writeIndex(remaining, key: key)
        documents = remaining
        missingDocuments.remove(id)
        refreshExpiryReminders()
        let url = fileURL(id)
        if files.fileExists(atPath: url.path) {
            do { try files.removeItem(at: url) }
            catch { problem = "The document was removed from the list, but its sealed file couldn't be removed."; throw VaultError.unavailable }
        }
        touch()
    }

    func update(_ id: UUID, kind: VaultDocument.Kind, title: String, expiry: Date?) throws {
        guard state == .unlocked, let key else { throw VaultError.locked }
        guard let index = documents.firstIndex(where: { $0.id == id }) else { throw VaultError.missing }
        var updated = documents
        let name = String(title.trimmingCharacters(in: .whitespacesAndNewlines).prefix(120))
        updated[index].kind = kind
        updated[index].title = name.isEmpty ? kind.title : name
        updated[index].expiry = expiry
        do { try writeIndex(updated, key: key) }
        catch { throw VaultError.unavailable }
        documents = updated
        refreshExpiryReminders()
        touch()
    }

    func deleteAll() async throws {
        guard !deleting else { throw VaultError.unavailable }
        deleting = true
        defer { deleting = false }
        lock()
        do {
            let sealed = try sealedFiles()
            for url in sealed where url.lastPathComponent != "index.sealed" { try files.removeItem(at: url) }
            await reminders?.cancelAll()
            try await keys.delete()
            if let index = sealed.first(where: { $0.lastPathComponent == "index.sealed" }) { try files.removeItem(at: index) }
            hasSealedFiles = false
            deletionNeedsRetry = false
            listIsDamaged = false
            state = .empty
            problem = nil
        } catch {
            deletionNeedsRetry = true
            problem = "Couldn't remove all documents and their key. Try again."
            throw VaultError.unavailable
        }
    }

    private func valid(_ index: Index) -> Bool {
        let ids = Set(index.documents.map(\.id))
        return index.documents.count <= Self.maxDocuments && ids.count == index.documents.count &&
            index.documents.allSatisfy { $0.size > 0 && $0.size <= Self.maxBytes && $0.title.count <= 120 }
    }

    private func sealedFiles() throws -> [URL] {
        do {
            return try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil).filter { $0.pathExtension == "sealed" }
        } catch {
            if RecordFile<[String]>.isMissing(error) { return [] }
            throw VaultError.unavailable
        }
    }

    private func fileURL(_ id: UUID) -> URL {
        folder.appendingPathComponent(id.uuidString.lowercased() + ".sealed")
    }

    nonisolated private static func read(_ url: URL, limit: Int) throws -> Data {
        do {
            let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
            guard let size = attributes[.size] as? Int, size <= limit else { throw VaultError.tooLarge }
            let data = try Data(contentsOf: url)
            guard data.count <= limit else { throw VaultError.tooLarge }
            return data
        } catch let error as VaultError {
            throw error
        } catch {
            throw VaultError.unavailable
        }
    }

    private func prepareFolder() throws {
        try files.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.complete])
        try files.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: folder.path)
        try io.excludeFromBackup(folder)
    }

    private func writeIndex(_ documents: [VaultDocument], key: SymmetricKey) throws {
        let plain = try JSONEncoder().encode(Index(schemaVersion: 1, documents: documents))
        guard plain.count <= Self.maxIndexBytes else { throw VaultError.tooLarge }
        let sealed = try VaultCrypto.seal(plain, using: key, id: VaultCrypto.indexID, purpose: .index)
        let url = folder.appendingPathComponent("index.sealed")
        try io.write(sealed, url)
        do { try io.excludeFromBackup(url) }
        catch { problem = "The vault folder is excluded from backups, but the index couldn't be marked separately." }
    }
}
