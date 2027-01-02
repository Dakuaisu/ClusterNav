import Darwin
import Foundation
import RideCore

struct InstalledHazardPack: Identifiable, Sendable {
    let id: String
    let metadata: HazardPackMetadata
    let bytes: Int64
}

actor HazardPackStore {
    private struct Entry {
        let item: InstalledHazardPack
        let pack: HazardPack
    }

    private let folder: URL
    private let setProtection: @Sendable (URL, FileProtectionType) throws -> Void
    private let openPack: @Sendable (URL) throws -> HazardPack
    private var entries: [String: Entry]?
    private var unreadable: [String] = []

    init(directory: URL, setProtection: @escaping @Sendable (URL, FileProtectionType) throws -> Void = { url, protection in
        try FileManager.default.setAttributes([.protectionKey: protection], ofItemAtPath: url.path)
    }, openPack: @escaping @Sendable (URL) throws -> HazardPack = { try HazardPack(url: $0) }) {
        folder = directory.appending(path: "Hazards", directoryHint: .isDirectory)
        self.setProtection = setProtection
        self.openPack = openPack
    }

    func installedPacks() throws -> [InstalledHazardPack] {
        try loadIfNeeded()
        return (entries ?? [:]).values.map(\.item).sorted { $0.metadata.region.localizedStandardCompare($1.metadata.region) == .orderedAscending }
    }

    func unreadablePacks() throws -> [String] {
        try loadIfNeeded()
        return unreadable
    }

    func removeUnreadable() throws {
        while let id = unreadable.last {
            try FileManager.default.removeItem(at: folder.appending(path: id))
            unreadable.removeLast()
        }
    }

    func importPack(from source: URL) throws -> InstalledHazardPack {
        try loadIfNeeded()
        let temporary = folder.appending(path: ".import-\(UUID().uuidString).sqlite")
        defer { try? FileManager.default.removeItem(at: temporary) }
        try copyCoordinated(source, to: temporary)
        try protect(temporary)
        let pack = try openPack(temporary)
        let previous = entries?.values.first { $0.item.metadata.region == pack.metadata.region }
        let id = previous?.item.id ?? "\(UUID().uuidString).sqlite"
        let destination = folder.appending(path: id)
        let attributes = try FileManager.default.attributesOfItem(atPath: temporary.path)
        guard let bytes = (attributes[.size] as? NSNumber)?.int64Value else { throw HazardPack.Failure.invalid }
        let backup = previous == nil ? nil : folder.appending(path: ".backup-\(UUID().uuidString).sqlite")
        if let backup { try FileManager.default.linkItem(at: destination, to: backup) }
        guard rename(temporary.path, destination.path) == 0 else {
            let code = errno
            if let backup { try? FileManager.default.removeItem(at: backup) }
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(code))
        }
        do {
            let reopened = try openPack(destination)
            let item = InstalledHazardPack(id: id, metadata: reopened.metadata, bytes: bytes)
            entries?[id] = Entry(item: item, pack: reopened)
            if let backup { try? FileManager.default.removeItem(at: backup) }
            return item
        } catch {
            if let backup, let previous {
                guard rename(backup.path, destination.path) == 0 else {
                    let code = errno
                    entries = nil
                    throw NSError(domain: NSPOSIXErrorDomain, code: Int(code))
                }
                do { entries?[id] = Entry(item: previous.item, pack: try openPack(destination)) }
                catch { entries = nil; throw error }
            } else {
                try? FileManager.default.removeItem(at: destination)
            }
            throw error
        }
    }

    func remove(id: String) throws {
        try loadIfNeeded()
        guard entries?[id] != nil else { return }
        try FileManager.default.removeItem(at: folder.appending(path: id))
        entries?.removeValue(forKey: id)
    }

    func hazards(near rider: Coordinate, in bounds: HazardBounds) async throws -> [HazardRecord] {
        try loadIfNeeded()
        guard bounds.contains(rider) else { return [] }
        let packs = (entries ?? [:]).values.filter { $0.item.metadata.bounds.intersects(bounds) }.map(\.pack)
        var seen: Set<Int64> = []
        var result: [HazardRecord] = []
        for pack in packs {
            for item in try await pack.hazards(in: bounds, near: rider) where seen.insert(item.id).inserted {
                result.append(item)
            }
        }
        return result
    }

    private func loadIfNeeded() throws {
        guard entries == nil else { return }
        let files = FileManager.default
        try files.createDirectory(at: folder, withIntermediateDirectories: true,
                                  attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        try protect(folder)
        var loaded: [String: Entry] = [:], damaged: [String] = []
        let urls = try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        for url in urls where url.pathExtension == "sqlite" {
            let name = url.deletingPathExtension().lastPathComponent
            if name.hasPrefix(".") {
                if let prefix = [".import-", ".backup-"].first(where: { name.hasPrefix($0) }),
                   UUID(uuidString: String(name.dropFirst(prefix.count))) != nil,
                   (try? url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true {
                    try? files.removeItem(at: url)
                }
                continue
            }
            let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            guard values.isRegularFile == true, values.isSymbolicLink != true, let pack = try? openPack(url) else {
                damaged.append(url.lastPathComponent)
                continue
            }
            let attributes = try files.attributesOfItem(atPath: url.path)
            guard let bytes = (attributes[.size] as? NSNumber)?.int64Value else { throw HazardPack.Failure.invalid }
            let item = InstalledHazardPack(id: url.lastPathComponent, metadata: pack.metadata, bytes: bytes)
            loaded[item.id] = Entry(item: item, pack: pack)
        }
        (entries, unreadable) = (loaded, damaged)
    }

    private func protect(_ url: URL) throws {
        try setProtection(url, .completeUntilFirstUserAuthentication)
        var location = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try location.setResourceValues(values)
    }

    private func copyCoordinated(_ source: URL, to destination: URL) throws {
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }
        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator().coordinate(readingItemAt: source, options: [], error: &coordinationError) { url in
            do {
                let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
                guard values.isRegularFile == true, values.isSymbolicLink != true,
                      let size = values.fileSize, size <= HazardPack.maximumBytes else { throw HazardPack.Failure.invalid }
                try FileManager.default.copyItem(at: url, to: destination)
            } catch {
                copyError = error
            }
        }
        if let error = coordinationError ?? copyError { throw error }
    }
}
