import Foundation

/// All that the Home Screen and Lock Screen widgets know: no position and no place names.
struct WidgetSnapshot: Codable, Equatable, Sendable {
    var parkedAt: Date?
    /// The bike has connected since, so it may be somewhere else.
    var mayHaveMoved = false
    var hasHome = false
    var hasWork = false

    static func load(from folder: URL? = AppGroup.folder) -> WidgetSnapshot {
        read(from: folder) ?? WidgetSnapshot()
    }

    static func read(from folder: URL? = AppGroup.folder) -> WidgetSnapshot? {
        file(in: folder).flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(Self.self, from: $0) }
    }

    /// False when the widgets know it already, or can't be told.
    func save(in folder: URL? = AppGroup.folder) -> Bool {
        guard let file = Self.file(in: folder), Self.read(from: folder) != self, let data = try? JSONEncoder().encode(self) else { return false }
        return (try? AppGroup.write(data, to: file)) != nil
    }

    private static func file(in folder: URL?) -> URL? { folder?.appendingPathComponent("widgets.json") }
}
