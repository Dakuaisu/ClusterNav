import SwiftUI
import UniformTypeIdentifiers

/// The diagnostics log as a text file. Its events have no room for places, names or keys.
struct DiagnosticFile: Transferable {
    let text: String

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .plainText) { Data($0.text.utf8) }.suggestedFileName("ClusterNav-log.txt")
    }
}
