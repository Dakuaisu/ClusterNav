import Foundation

/// The style of the offline map for one pack. Everything it names is in the app or in the pack.
enum OfflineMapStyle {
    static func template(dark: Bool) -> String? {
        try? String(contentsOf: Bundle.main.bundleURL.appending(path: "MapAssets/styles/ride-\(dark ? "dark" : "light").json"), encoding: .utf8)
    }

    /// The pack's address is text and stays text. iOS 17 drops the second colon of pmtiles://file:// when it is made into a URL.
    /// Made anew for each map, because the app's folder has another name after an update.
    static func json(template: String, pack: URL) -> String? {
        let json = template.replacing("{{PACK}}", with: pack.absoluteString)
        guard let style = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any], let sources = style["sources"] as? [String: Any],
              let address = (sources["protomaps"] as? [String: Any])?["url"] as? String, address.hasPrefix("pmtiles://file:///") else { return nil }
        return json
    }
}
