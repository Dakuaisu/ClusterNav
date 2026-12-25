import Foundation

/// All that the Home Screen and Lock Screen widgets know: no position and no place names.
struct WidgetSnapshot: Codable, Equatable, Sendable {
    var parkedAt: Date?
    /// The bike has connected since, so it may be somewhere else.
    var mayHaveMoved = false
    var hasHome = false
    var hasWork = false

    private static var file: URL? {
        func folder(_ group: String) -> URL? { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) }
        let own = Bundle.main.object(forInfoDictionaryKey: "N250AppGroup") as? String ?? ""
        // AltStore and similar tools sign the app again and rename the group.
        let profile = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision")
        return (folder(own) ?? profile.flatMap { try? Data(contentsOf: $0) }.map { groups(in: $0, like: own) }?.lazy.compactMap(folder).first)?
            .appendingPathComponent("widgets.json")
    }

    /// The App Groups in a provisioning profile, which is a property list inside a signature. The app's own come first,
    /// so that the app and its widgets choose the same one.
    static func groups(in profile: Data, like own: String = "") -> [String] {
        guard let start = profile.range(of: Data("<plist".utf8)),
              let end = profile.range(of: Data("</plist>".utf8), in: start.upperBound..<profile.endIndex),
              let plist = try? PropertyListSerialization.propertyList(from: profile[start.lowerBound..<end.upperBound], format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any] else { return [] }
        let all = entitlements["com.apple.security.application-groups"] as? [String] ?? []
        return all.filter { $0.hasPrefix(own) } + all.filter { !$0.hasPrefix(own) }
    }

    static func load() -> WidgetSnapshot {
        file.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? WidgetSnapshot()
    }

    func save() {
        guard let file = Self.file, let data = try? JSONEncoder().encode(self) else { return }
        try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
