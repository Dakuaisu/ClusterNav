import Foundation

/// Files in `ClusterNavTests/Fixtures`.
enum Fixtures {
    private final class Marker {}
    private static let bundle = Bundle(for: Marker.self)
    struct Missing: Error { let name: String }

    static func data(_ name: String) throws -> Data {
        let url = name as NSString
        guard let file = bundle.url(forResource: url.deletingPathExtension, withExtension: url.pathExtension) else { throw Missing(name: name) }
        return try Data(contentsOf: file)
    }

    /// One of the made-up packs of scripts/packs/make-fixture.mjs, or their list.
    static func pack(_ name: String) throws -> URL {
        guard let packs = bundle.url(forResource: "packs", withExtension: nil) else { throw Missing(name: "packs") }
        return packs.appending(path: "v1/\(name)")
    }

    /// A copy of its own for each caller, who may take tiles away.
    static func routingTiles() throws -> URL {
        guard let tiles = bundle.url(forResource: "routing-tiles", withExtension: nil) else { throw Missing(name: "routing-tiles") }
        let copy = FileManager.default.temporaryDirectory.appending(path: "routing-tiles-\(UUID())")
        try FileManager.default.copyItem(at: tiles, to: copy)
        return copy
    }
}
