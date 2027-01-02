import Foundation
import CoreTransferable
import UniformTypeIdentifiers

struct VaultPendingImport: Identifiable, Sendable, Transferable {
    let id = UUID()
    let data: Data
    let contentType: VaultDocument.ContentType

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { file in
            try VaultFileReader.contents(file.file)
        }
    }
}

enum VaultFileReader {
    static func read(_ url: URL) throws -> VaultPendingImport {
        guard url.startAccessingSecurityScopedResource() else { throw VaultError.unavailable }
        defer { url.stopAccessingSecurityScopedResource() }
        var coordinationError: NSError?
        var result: Result<VaultPendingImport, Error> = .failure(VaultError.unavailable)
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { readable in
            result = Result { try contents(readable) }
        }
        if let coordinationError { throw coordinationError }
        return try result.get()
    }

    static func contents(_ url: URL) throws -> VaultPendingImport {
        let values = try FileManager.default.attributesOfItem(atPath: url.path)
        guard values[.type] as? FileAttributeType == .typeRegular else { throw VaultError.unavailable }
        if let size = values[.size] as? Int, size > DocumentVault.maxBytes { throw VaultError.tooLarge }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        guard let data = try file.read(upToCount: DocumentVault.maxBytes + 1), !data.isEmpty else { throw VaultError.unavailable }
        guard data.count <= DocumentVault.maxBytes else { throw VaultError.tooLarge }
        if data.starts(with: "%PDF-".utf8) || url.pathExtension.lowercased() == "pdf" {
            guard VaultPreview.isPDF(data) else { throw VaultError.corrupt }
            return VaultPendingImport(data: data, contentType: .pdf)
        }
        return VaultPendingImport(data: data, contentType: .image)
    }
}
