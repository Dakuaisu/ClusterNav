import Foundation
import PDFKit
import UIKit

@MainActor
enum VaultPreview {
    case pdf(PDFDocument)
    case image(UIImage)

    nonisolated static func isPDF(_ data: Data) -> Bool { readablePDF(data) != nil }

    nonisolated private static func readablePDF(_ data: Data) -> PDFDocument? {
        guard let document = PDFDocument(data: data), !document.isLocked, document.pageCount > 0 else { return nil }
        return document
    }

    /// An image is unpacked before it is shown, which otherwise happens on the main thread.
    static func prepare(_ data: Data, contentType: VaultDocument.ContentType) async -> VaultPreview? {
        let preview = make(data, contentType: contentType)
        guard case .image(let image)? = preview else { return preview }
        return .image(await image.byPreparingForDisplay() ?? image)
    }

    static func make(_ data: Data, contentType: VaultDocument.ContentType) -> VaultPreview? {
        switch contentType {
        case .pdf:
            guard let document = readablePDF(data) else { return nil }
            return .pdf(document)
        case .image:
            guard let image = UIImage(data: data) else { return nil }
            return .image(image)
        }
    }
}
