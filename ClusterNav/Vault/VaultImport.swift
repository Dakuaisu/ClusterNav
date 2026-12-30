import Foundation

struct VaultPendingImport: Identifiable, Sendable {
    let id = UUID()
    let data: Data
    let contentType: VaultDocument.ContentType
}

enum VaultFileReader {
    static func read(_ url: URL) throws -> VaultPendingImport {
        guard url.startAccessingSecurityScopedResource() else { throw VaultError.unavailable }
        defer { url.stopAccessingSecurityScopedResource() }
        let type: VaultDocument.ContentType = url.pathExtension.lowercased() == "pdf" ? .pdf : .image
        var coordinationError: NSError?
        var result: Result<Data, Error> = .failure(VaultError.unavailable)
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { readable in
            result = Result {
                if type == .pdf, let size = try readable.resourceValues(forKeys: [.fileSizeKey]).fileSize,
                   size > DocumentVault.maxBytes { throw VaultError.tooLarge }
                let data = try Data(contentsOf: readable)
                if type == .pdf, data.count > DocumentVault.maxBytes { throw VaultError.tooLarge }
                return data
            }
        }
        if let coordinationError { throw coordinationError }
        return VaultPendingImport(data: try result.get(), contentType: type)
    }
}
