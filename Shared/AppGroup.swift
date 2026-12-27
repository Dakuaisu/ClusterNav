import Foundation

/// The folder that the app shares with its extensions.
enum AppGroup {
    /// Nil when whoever signed the app gave it none.
    static let folder: URL? = found?.folder
    /// Nil also when it isn't the app's alone: places are kept only here.
    static let ownFolder: URL? = found.flatMap { isOwn($0.name) ? $0.folder : nil }

    private static let own = Bundle.main.object(forInfoDictionaryKey: "N250AppGroup") as? String ?? ""

    private static let found: (name: String, folder: URL)? = {
        func folder(_ group: String) -> (name: String, folder: URL)? {
            FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group).map { (group, $0) }
        }
        if !own.isEmpty, let known = folder(own) { return known }
        // AltStore and similar tools sign the app again and rename the group.
        let profile = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision").flatMap { try? Data(contentsOf: $0) }
        return profile.map { names(in: $0, like: own) }?.lazy.compactMap(folder).first
    }()

    private static func isOwn(_ name: String) -> Bool { belongs(name, to: own) }

    /// The group itself, or as a signing tool renames it, with something of its own at the end.
    static func belongs(_ name: String, to own: String) -> Bool { !own.isEmpty && (name == own || name.hasPrefix(own + ".")) }

    /// The App Groups in a provisioning profile, which is a property list inside a signature. The app's own come first,
    /// so that the app and its extensions choose the same one.
    static func names(in profile: Data, like own: String = "") -> [String] {
        guard let start = profile.range(of: Data("<plist".utf8)),
              let end = profile.range(of: Data("</plist>".utf8), in: start.upperBound..<profile.endIndex),
              let plist = try? PropertyListSerialization.propertyList(from: profile[start.lowerBound..<end.upperBound], format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any] else { return [] }
        let all = entitlements["com.apple.security.application-groups"] as? [String] ?? []
        return all.filter { belongs($0, to: own) } + all.filter { !belongs($0, to: own) }
    }

    /// Readable once the phone has been unlocked after a restart, and left out of backups.
    static func write(_ data: Data, to file: URL) throws {
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var file = file
        try? file.setResourceValues(values)
    }
}
