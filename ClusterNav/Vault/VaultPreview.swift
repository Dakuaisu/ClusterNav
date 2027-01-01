import Foundation
import PDFKit
import UIKit

@MainActor
enum VaultPreview {
    case pdf(PDFDocument)
    case image(UIImage)

    static func isPDF(_ data: Data) -> Bool { PDFDocument(data: data).map { !$0.isLocked } ?? false }

    /// An image is unpacked before it is shown, which otherwise happens on the main thread.
    static func prepare(_ data: Data, contentType: VaultDocument.ContentType) async -> VaultPreview? {
        guard case .image(let image)? = make(data, contentType: contentType) else { return make(data, contentType: contentType) }
        return .image(await image.byPreparingForDisplay() ?? image)
    }

    static func make(_ data: Data, contentType: VaultDocument.ContentType) -> VaultPreview? {
        switch contentType {
        case .pdf:
            guard let document = PDFDocument(data: data), !document.isLocked else { return nil }
            return .pdf(document)
        case .image:
            guard let image = UIImage(data: data) else { return nil }
            return .image(image)
        }
    }
}
