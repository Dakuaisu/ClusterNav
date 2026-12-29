import Foundation
import PDFKit
import UIKit

@MainActor
enum VaultPreview {
    case pdf(PDFDocument)
    case image(UIImage)

    static func isPDF(_ data: Data) -> Bool { PDFDocument(data: data) != nil }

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
