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
        let own = (Bundle.main.object(forInfoDictionaryKey: "N250AppGroup") as? String).flatMap(folder)
        // AltStore and similar tools sign the app again and rename the group.
        let profile = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision")
        return (own ?? profile.flatMap { try? Data(contentsOf: $0) }.map(groups)?.lazy.compactMap(folder).first)?
            .appendingPathComponent("widgets.json")
    }

    /// The App Groups in a provisioning profile, which is a property list inside a signature.
    static func groups(in profile: Data) -> [String] {
        guard let start = profile.range(of: Data("<plist".utf8)),
              let end = profile.range(of: Data("</plist>".utf8), in: start.upperBound..<profile.endIndex),
              let plist = try? PropertyListSerialization.propertyList(from: profile[start.lowerBound..<end.upperBound], format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any] else { return [] }
        return entitlements["com.apple.security.application-groups"] as? [String] ?? []
    }

    static func load() -> WidgetSnapshot {
        file.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? WidgetSnapshot()
    }

    func save() {
        guard let file = Self.file, let data = try? JSONEncoder().encode(self) else { return }
        try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
