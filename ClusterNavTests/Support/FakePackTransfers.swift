import Foundation
@testable import ClusterNav

/// Fetches nothing: the test says what arrives.
@MainActor
final class FakePackTransfers: PackTransfers {
    struct Start: Equatable {
        let file: String
        let address: URL
        let bytes: Int64
        let mobileData: Bool
        let resumeData: Data?
    }

    var onProgress: ((String, Int64, Int64) -> Void)?
    var onFinished: ((String, URL) -> Void)?
    var onFailed: ((String, PackTransferFailure, Data?) -> Void)?
    private(set) var starts: [Start] = []
    private(set) var stops: [String] = []
    /// What a stopped transfer leaves to go on from.
    var resumeData: Data?
    var delayStops = false
    var completions: [@MainActor (Data?) -> Void] = []
    /// Begun by an earlier launch.
    var earlier: [String] = []
    private(set) var asked = 0
    private(set) var sessions: [String] = []

    var files: [String] { starts.map(\.file) }

    func start(_ file: String, from address: URL, bytes: Int64, mobileData: Bool, resumeData: Data?) {
        starts.append(Start(file: file, address: address, bytes: bytes, mobileData: mobileData, resumeData: resumeData))
    }

    func stop(_ file: String, _ kept: @escaping @MainActor (Data?) -> Void) {
        stops.append(file)
        if delayStops { return completions.append(kept) }
        kept(resumeData)
    }

    func running(_ found: @escaping @MainActor ([String]) -> Void) {
        asked += 1
        found(earlier)
    }

    func handleEvents(for session: String, delivered: @escaping @MainActor () -> Void) {
        sessions.append(session)
        delivered()
    }

    /// The file as the server has it, or with other bytes.
    func deliver(_ file: String, _ data: Data? = nil) throws {
        let place = FileManager.default.temporaryDirectory.appending(path: "download-\(UUID())")
        try (data ?? Data(contentsOf: Fixtures.pack(file))).write(to: place)
        onFinished?(file, place)
        // As the system does.
        try? FileManager.default.removeItem(at: place)
    }
}
