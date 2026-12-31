import UIKit

/// Hands shared links and texts from the Share extension to the app, which copies them into its own inbox first and
/// only then clears them. Each is a file of its own, so neither side can overwrite what the other does meanwhile.
/// Without a folder for the two alone a named pasteboard has to do, which iOS may empty at any time.
@MainActor
struct ShareInbox {
    enum Delivery {
        case kept, onlyForNow
    }

    private let folder: URL?
    private let board: UIPasteboard.Name
    private let now: () -> Date
    private static let type = "public.utf8-plain-text"
    private static let capacity = 10
    /// As long as the app keeps a place that nobody rode to.
    private static let lifetime: TimeInterval = 7 * 24 * 3_600

    init(folder: URL? = AppGroup.ownFolder, board: String = "com.n250ride.share-inbox", now: @escaping () -> Date = { Date() }) {
        self.folder = folder?.appendingPathComponent("shared", isDirectory: true)
        self.board = UIPasteboard.Name(board)
        self.now = now
    }

    /// Nil when it couldn't be handed over.
    func put(_ text: String) -> Delivery? {
        guard !text.isEmpty else { return nil }
        let files = files(), copies = copies()
        if files.contains(where: { $0.text == text }) { return .kept }
        if copies.contains(text) { return .onlyForNow }
        guard files.count + copies.count < Self.capacity else { return nil }
        if write(text) { return .kept }
        return copy(text) ? .onlyForNow : nil
    }

    /// The oldest first.
    func peek() -> [String] { files().map(\.text) + copies() }

    /// Only remove entries the app handled. A full or unwritable inbox is retriable.
    func discard(_ handled: Set<String>) {
        guard !handled.isEmpty else { return }
        for file in files() where handled.contains(file.text) { try? FileManager.default.removeItem(at: file.url) }
        guard let board = UIPasteboard(name: board, create: false) else { return }
        board.items = board.items.filter { item in
            guard let text = item[Self.type] as? String else { return true }
            return !handled.contains(text)
        }
    }

    // MARK: Files

    /// Named after when they were written.
    private func files() -> [(url: URL, text: String)] {
        guard let folder, let urls = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) else { return [] }
        return urls.sorted { $0.lastPathComponent < $1.lastPathComponent }.compactMap { url in
            guard let written = Double(url.lastPathComponent.dropLast(37)) else { return nil }
            guard now().timeIntervalSince1970 - written / 1_000 < Self.lifetime else {
                try? FileManager.default.removeItem(at: url)
                return nil
            }
            return (try? String(contentsOf: url, encoding: .utf8)).map { (url, $0) }
        }
    }

    private func write(_ text: String) -> Bool {
        guard let folder else { return false }
        let file = folder.appendingPathComponent("\(Int(now().timeIntervalSince1970 * 1_000))-\(UUID())")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var directory = folder
        try? directory.setResourceValues(values)
        return (try? AppGroup.write(Data(text.utf8), to: file)) != nil
    }

    // MARK: Pasteboard

    private func copies() -> [String] {
        (UIPasteboard(name: board, create: false)?.items ?? []).compactMap { $0[Self.type] as? String }.filter { !$0.isEmpty }
    }

    private func copy(_ text: String) -> Bool {
        UIPasteboard(name: board, create: true)?.addItems([[Self.type: text]])
        return copies().contains(text)
    }
}
