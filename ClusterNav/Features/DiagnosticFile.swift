import SwiftUI
import UniformTypeIdentifiers

/// The diagnostics log as a text file, made only when it is really shared. Its events have no room for places, names or keys.
struct DiagnosticFile: Transferable {
    let make: @MainActor @Sendable () -> String

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .plainText) { Data(await $0.make().utf8) }.suggestedFileName("ClusterNav-log.txt")
    }
}

/// The ride summaries, made only when they are really shared.
struct SummariesFile: Transferable {
    let make: @MainActor @Sendable () -> String

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .json) { Data(await $0.make().utf8) }.suggestedFileName("ClusterNav-rides.json")
    }
}
