import Foundation

enum StoreError: Error, Equatable {
    /// Before first unlock, or the disk refused: the data is unavailable, not empty.
    case unavailable(String)
    case tooLarge(bytes: Int, limit: Int)
    /// Written by a newer app version; never overwritten without an explicit discard.
    case unknownSchema(Int)
    case corrupt

    /// What the rider is told about data that is only unavailable.
    static let triedAgain = "The app tries again each time you open it."
}

/// File operations a record needs, replaceable in tests to inject failures.
struct RecordIO: Sendable {
    var write: @Sendable (Data, URL) throws -> Void
    var excludeFromBackup: @Sendable (URL) throws -> Void

    static let real = RecordIO(
        write: { data, url in try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) },
        excludeFromBackup: { url in
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            var target = url
            try target.setResourceValues(values)
        })

    static let vault = RecordIO.vault(
        write: { data, url, options in try data.write(to: url, options: options) },
        excludeFromBackup: RecordIO.real.excludeFromBackup)

    static func vault(write: @escaping @Sendable (Data, URL, Data.WritingOptions) throws -> Void,
                      excludeFromBackup: @escaping @Sendable (URL) throws -> Void) -> RecordIO {
        RecordIO(write: { data, url in try write(data, url, [.atomic, .completeFileProtection]) },
                 excludeFromBackup: excludeFromBackup)
    }
}

/// One small versioned record in a file under Application Support: atomic
/// replacement, a size cap, after-first-unlock protection (so a locked phone can
/// still save during a ride) and exclusion from backups. Payloads are never logged.
///
/// An existing file that can't be read (newer schema, damaged, oversized or
/// unavailable) is never overwritten: saves are refused until `delete()` (an
/// explicit discard) succeeds.
@MainActor
final class RecordFile<Payload: Codable> {
    private struct Envelope: Codable {
        let schemaVersion: Int
        let payload: Payload
    }

    private struct Header: Decodable {
        let schemaVersion: Int
    }

    let url: URL
    let schemaVersion: Int
    let maxBytes: Int
    private let fileManager: FileManager
    private let io: RecordIO
    /// Why the existing file must be kept as it is; nil when it was read or is absent.
    private(set) var blocked: StoreError?
    /// It couldn't be opened, which says nothing about what is in it and may be over by now.
    var isUnavailable: Bool {
        if case .unavailable = blocked { true } else { false }
    }
    /// The last save replaced the file but could not exclude it from backups.
    private(set) var backupExclusionFailed = false
    private var checked = false

    init(directory: URL, name: String, schemaVersion: Int, maxBytes: Int, fileManager: FileManager = .default,
         io: RecordIO = .real) {
        url = directory.appendingPathComponent(name)
        self.schemaVersion = schemaVersion
        self.maxBytes = maxBytes
        self.fileManager = fileManager
        self.io = io
    }

    /// The stored payload, nil when there is none.
    func load() throws(StoreError) -> Payload? {
        checked = true
        do {
            let payload = try read()
            blocked = nil
            return payload
        } catch {
            blocked = error
            throw error
        }
    }

    private func read() throws(StoreError) -> Payload? {
        try Self.read(url, schemaVersion: schemaVersion, maxBytes: maxBytes)
    }

    nonisolated static func isMissing(_ error: any Error) -> Bool {
        if case CocoaError.fileReadNoSuchFile = error { return true }
        let error = error as NSError
        let underlying = error.userInfo[NSUnderlyingErrorKey] as? NSError
        return [error, underlying].compactMap { $0 }.contains {
            $0.domain == NSPOSIXErrorDomain && $0.code == Int(ENOENT)
        }
    }

    nonisolated static func read(_ url: URL, schemaVersion: Int, maxBytes: Int) throws(StoreError) -> Payload? {
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? Int ?? 0
        guard size <= maxBytes else { throw .tooLarge(bytes: size, limit: maxBytes) }
        let data: Data
        do {
            data = try Data(contentsOf: url)
        } catch {
            if isMissing(error) { return nil }
            throw .unavailable((error as NSError).domain)
        }
        // It may have grown since, or its size couldn't be told.
        guard data.count <= maxBytes else { throw .tooLarge(bytes: data.count, limit: maxBytes) }
        let decoder = JSONDecoder()
        guard let envelope = try? decoder.decode(Envelope.self, from: data) else {
            // A newer schema may have a completely different payload. Preserve it, don't repair it.
            if let header = try? decoder.decode(Header.self, from: data), header.schemaVersion != schemaVersion {
                throw .unknownSchema(header.schemaVersion)
            }
            throw .corrupt
        }
        guard envelope.schemaVersion == schemaVersion else { throw .unknownSchema(envelope.schemaVersion) }
        return envelope.payload
    }

    func save(_ payload: Payload) throws(StoreError) {
        if !checked { _ = try? load() }
        // The owner must reopen its own state first; rereading only the file could overwrite it with an empty list.
        if let blocked { throw blocked }
        backupExclusionFailed = try Self.write(payload, to: url, schemaVersion: schemaVersion, maxBytes: maxBytes, io: io)
    }

    /// For a record of which only the latest matters: one that can't be read makes room for it.
    func replace(with payload: Payload) throws(StoreError) {
        if blocked != nil { try delete() }
        try save(payload)
    }

    /// The save as a job for another queue, once the existing file is known to be ours
    /// to replace. The caller keeps its jobs in order.
    func backgroundSave() throws(StoreError) -> @Sendable (Payload) throws(StoreError) -> Void where Payload: Sendable {
        if !checked { _ = try? load() }
        if let blocked { throw blocked }
        return { [url, schemaVersion, maxBytes, io] payload throws(StoreError) in
            _ = try Self.write(payload, to: url, schemaVersion: schemaVersion, maxBytes: maxBytes, io: io)
        }
    }

    /// True when the bytes are in place but could not be excluded from backups.
    nonisolated static func write(_ payload: Payload, to url: URL, schemaVersion: Int, maxBytes: Int,
                                  io: RecordIO) throws(StoreError) -> Bool {
        let data: Data
        do {
            data = try JSONEncoder().encode(Envelope(schemaVersion: schemaVersion, payload: payload))
        } catch {
            throw .corrupt
        }
        guard data.count <= maxBytes else { throw .tooLarge(bytes: data.count, limit: maxBytes) }
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try io.write(data, url)
        } catch {
            throw .unavailable((error as NSError).domain)
        }
        // The new bytes are in place: a metadata failure is a warning, not a failed save.
        do {
            try io.excludeFromBackup(url)
            return false
        } catch {
            return true
        }
    }

    /// Removes the record, including one that couldn't be read. Deleting nothing is not an error.
    func delete() throws(StoreError) {
        if fileManager.fileExists(atPath: url.path) {
            do {
                try fileManager.removeItem(at: url)
            } catch {
                throw .unavailable((error as NSError).domain)
            }
        }
        blocked = nil
        checked = true
    }

    var isExcludedFromBackup: Bool {
        (try? url.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup) ?? false
    }
}

extension UserDefaults {
    /// What was stored before stays when the new value can't be encoded.
    func store(_ value: some Encodable, forKey key: String) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        set(data, forKey: key)
    }
}

enum StorageLocation {
    /// Application Support/ClusterNav, created on demand.
    static var standard: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("ClusterNav", isDirectory: true)
    }

    /// False until the phone has been unlocked once after a restart, told by a file protected like all the others.
    static func isReadable(in directory: URL = standard, io: RecordIO = .real) -> Bool {
        let probe = directory.appendingPathComponent("unlocked")
        do {
            _ = try Data(contentsOf: probe)
        } catch let refusal {
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                // Once unlocked it can be replaced, so a damaged one doesn't keep the rider out.
                try io.write(Data([1]), probe)
            } catch CocoaError.fileWriteNoPermission {
                return false
            } catch {
                // Without a file to ask, a phone with no room left says nothing about its lock.
                if (refusal as? CocoaError)?.code == .fileReadNoPermission { return false }
            }
        }
        // Every file is left out by itself too, but only a moment after it was written.
        try? io.excludeFromBackup(directory)
        return true
    }
}
