import UIKit

/// Hands a shared link or text from the Share extension to the app through a named
/// pasteboard. It outlives the extension, but not a restart of the phone. The app copies
/// it into its own inbox first and only then clears it.
@MainActor
struct ShareInbox {
    private let name: UIPasteboard.Name
    private static let type = "public.utf8-plain-text"
    private static let capacity = 10

    init(name: String = "com.n250ride.share-inbox") {
        self.name = UIPasteboard.Name(name)
    }

    /// False when the hand-off couldn't be written.
    func put(_ text: String) -> Bool {
        guard !text.isEmpty, let board = UIPasteboard(name: name, create: true) else { return false }
        let current = texts(on: board)
        if current.contains(text) { return true }
        guard current.count < Self.capacity else { return false }
        board.addItems([[Self.type: text]])
        return texts(on: board).contains(text)
    }

    func peek() -> [String] {
        guard let board = UIPasteboard(name: name, create: false) else { return [] }
        return texts(on: board)
    }

    /// Only remove entries the app handled. A full or unwritable inbox is retriable.
    func discard(_ handled: Set<String>) {
        guard !handled.isEmpty, let board = UIPasteboard(name: name, create: false) else { return }
        board.items = board.items.filter { item in
            guard let text = item[Self.type] as? String else { return true }
            return !handled.contains(text)
        }
    }

    private func texts(on board: UIPasteboard) -> [String] {
        board.items.compactMap { $0[Self.type] as? String }.filter { !$0.isEmpty }
    }
}
