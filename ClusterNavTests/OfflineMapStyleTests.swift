import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct OfflineMapStyleTests {
    private let pack = URL(filePath: "/x/Application Support/ClusterNav/Packs/goa-1.pmtiles")

    private func style(dark: Bool) throws -> [String: Any] {
        let template = try #require(OfflineMapStyle.template(dark: dark))
        let json = try #require(OfflineMapStyle.json(template: template, pack: pack))
        return try #require(try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
    }

    /// Every text in it, however deep.
    private func texts(_ value: Any) -> [String] {
        switch value {
        case let text as String: [text]
        case let list as [Any]: list.flatMap(texts)
        case let map as [String: Any]: map.values.flatMap(texts)
        default: []
        }
    }

    /// The names of fonts, also where an expression chooses between them.
    private func faces(_ font: Any) -> [String] {
        guard let list = font as? [Any], list.first as? String != "get" else { return [] }
        if list.first as? String == "literal" { return list.dropFirst().flatMap(texts) }
        return list as? [String] ?? list.flatMap(faces)
    }

    private func layers(dark: Bool) throws -> [[String: Any]] { try #require(try style(dark: dark)["layers"] as? [[String: Any]]) }

    @Test func theStyleNamesThePackAsTextWithItsSpaceEncoded() throws {
        for dark in [true, false] {
            let sources = try #require(try style(dark: dark)["sources"] as? [String: [String: Any]])
            #expect(sources.count == 1 && sources["protomaps"]?["url"] as? String == "pmtiles://file:///x/Application%20Support/ClusterNav/Packs/goa-1.pmtiles")
        }
    }

    @Test func everyAddressInTheStyleIsOnThePhone() throws {
        for dark in [true, false] {
            let addresses = texts(try style(dark: dark)).filter { $0.contains("://") }
            #expect(addresses.count == 3 && addresses.allSatisfy { $0.hasPrefix("asset://") || $0.hasPrefix("pmtiles://file:///") }, "\(addresses)")
        }
    }

    @Test func everyFontAndIconTheStyleNamesIsInTheApp() throws {
        let assets = Bundle.main.bundleURL.appending(path: "MapAssets")
        func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: assets.appending(path: path).path) }
        for dark in [true, false] {
            let faces = Set(try layers(dark: dark).compactMap { ($0["layout"] as? [String: Any])?["text-font"] }.flatMap(faces))
            #expect(faces.count == 3 && faces.allSatisfy { face in ["0-255", "7680-7935", "8192-8447"].allSatisfy { exists("fonts/\(face)/\($0).pbf") } }, "\(faces)")
            for kind in [".json", ".png", "@2x.json", "@2x.png"] { #expect(exists("sprites/v4/\(dark ? "dark" : "light")\(kind)"), "\(kind)") }
        }
    }

    @Test func aBrokenTemplateGivesNoStyle() {
        for template in ["{", "{}", #"{"sources":{}}"#, #"{"sources":{"protomaps":{"url":"https://example.org/{{PACK}}"}}}"#, #"{"sources":{"protomaps":{"url":"pmtiles://https://example.org"}}}"#] {
            #expect(OfflineMapStyle.json(template: template, pack: pack) == nil, "\(template)")
        }
    }

    /// Larger names and roads, and nothing a rider doesn't need.
    @Test func theStylesKeepTheirHandlebarRules() throws {
        let dropped = ["address_label", "pois", "buildings", "boundaries_country", "landcover", "landuse_hospital", "landuse_industrial", "landuse_school", "landuse_zoo", "landuse_pedestrian"]
        for dark in [true, false] {
            let layers = try layers(dark: dark), ids = layers.compactMap { $0["id"] as? String }
            #expect(ids.count == 61 && Set(ids).isDisjoint(with: dropped) && ids.contains("roads_labels_major"))
            let major = try #require(layers.first { $0["id"] as? String == "roads_labels_major" }), minor = try #require(layers.first { $0["id"] as? String == "roads_labels_minor" })
            #expect((major["layout"] as? [String: Any])?["text-size"] as? Double == 16.8 && minor["minzoom"] as? Int == 14)
            let text = try #require(OfflineMapStyle.template(dark: dark))
            #expect(!text.contains("pgf:") && !text.contains("Devanagari"))
        }
    }
}
