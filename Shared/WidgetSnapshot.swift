import Foundation

/// All that the Home Screen and Lock Screen widgets know: no position and no place names.
struct WidgetSnapshot: Codable, Equatable, Sendable {
    var parkedAt: Date?
    /// The bike has connected since, so it may be somewhere else.
    var mayHaveMoved = false
    var hasHome = false
    var hasWork = false

    private static var file: URL? {
        guard let group = Bundle.main.object(forInfoDictionaryKey: "N250AppGroup") as? String, !group.isEmpty else { return nil }
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?
            .appendingPathComponent("widgets.json")
    }

    static func load() -> WidgetSnapshot {
        file.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? WidgetSnapshot()
    }

    func save() {
        guard let file = Self.file, let data = try? JSONEncoder().encode(self) else { return }
        try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
