import SwiftUI
import UniformTypeIdentifiers

/// A saved route or plan as a file, made only when it is really shared.
struct SharedGPX: Transferable {
    struct Unreadable: Error {}

    static let type = UTType(importedAs: "com.topografix.gpx", conformingTo: .xml)
    let name: String
    let make: @MainActor @Sendable () -> String?

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: type) { shared in
            guard let text = await shared.make() else { throw Unreadable() }
            return Data(text.utf8)
        }
        .suggestedFileName { $0.fileName }
    }

    var preview: SharePreview<Never, Image> { SharePreview(name, icon: Image(systemName: "map")) }

    var fileName: String {
        let trimming = CharacterSet.whitespaces.union(CharacterSet(charactersIn: "."))
        var plain = name.components(separatedBy: CharacterSet(charactersIn: "/\\:?%*|\"<>").union(.controlCharacters).union(.newlines))
            .joined(separator: " ").trimmingCharacters(in: trimming)
        while plain.lowercased().hasSuffix(".gpx") {
            plain = String(plain.dropLast(4)).trimmingCharacters(in: trimming)
        }
        return (plain.isEmpty ? "Route" : plain) + ".gpx"
    }
}

/// One tap from a list row, the size of the row's menu button.
struct RowShareButton: View {
    let file: SharedGPX

    var body: some View {
        ShareLink(item: file, preview: file.preview) {
            Image(systemName: "square.and.arrow.up")
                .font(.title3)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("Share \(file.name)")
        .accessibilityIdentifier("share-\(file.name)")
    }
}
