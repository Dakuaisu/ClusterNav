import Foundation
import RideCore

/// What is installed and what is under way. Everything that is needed to use a region is copied in, so that it works with no
/// list and no host.
struct PackManifest: Codable, Equatable, Sendable {
    struct Map: Codable, Equatable, Sendable {
        let file: String
        let build: String
        let bytes: Int
        let minZoom: Int
        let maxZoom: Int
    }

    struct Routing: Codable, Equatable, Sendable {
        let bytes: Int
        let tiles: Int
        let largestTile: Int
        let probe: RoutingPart.Probe
    }

    struct Region: Codable, Equatable, Sendable, Identifiable {
        let id: String
        var name: String
        var group: String
        var cells: PackCells
        var map: Map?
        var routing: Routing?

        var bytes: Int { (map?.bytes ?? 0) + (routing?.bytes ?? 0) }
    }

    enum Part: String, Codable, Sendable { case map, routing }

    /// One file on its way, with all that the list said about it.
    struct Pending: Codable, Equatable, Sendable {
        let source: PackRegion
        let part: Part
        /// The build that the routing tiles come from.
        let routing: RoutingBuild?
        let address: URL
        var received = 0
        var isVerified = false
        var mobileData: Bool

        var region: String { source.id }
        var file: String { (part == .map ? source.map?.file : source.routing?.file) ?? "" }
        var bytes: Int { (part == .map ? source.map?.bytes : source.routing?.bytes) ?? 0 }
        var sha256: String { (part == .map ? source.map?.sha256 : source.routing?.sha256) ?? "" }
    }

    /// The one build of all installed routing tiles.
    var routing: RoutingBuild?
    var regions: [Region] = []
    var pending: [Pending] = []

    mutating func update(_ source: PackRegion, _ change: (inout Region) -> Void) {
        if !regions.contains(where: { $0.id == source.id }) {
            regions.append(Region(id: source.id, name: source.name, group: source.group, cells: source.cells))
            regions.sort { $0.id < $1.id }
        }
        guard let index = regions.firstIndex(where: { $0.id == source.id }) else { return }
        (regions[index].name, regions[index].group, regions[index].cells) = (source.name, source.group, source.cells)
        change(&regions[index])
    }
}

/// The places of the files under Application Support/ClusterNav/Packs, and what is done to them. Runs on any queue.
struct PackFolder: Sendable {
    let root: URL

    init(storage: URL) { root = storage.appending(path: "Packs", directoryHint: .isDirectory) }

    var downloads: URL { root.appending(path: "downloads", directoryHint: .isDirectory) }
    var maps: URL { root.appending(path: "map", directoryHint: .isDirectory) }
    var routing: URL { root.appending(path: "routing", directoryHint: .isDirectory) }
    func download(_ file: String) -> URL { downloads.appending(path: file) }
    func resume(_ file: String) -> URL { downloads.appending(path: file + ".resume") }
    func map(_ file: String) -> URL { maps.appending(path: file) }
    func build(_ build: String) -> URL { routing.appending(path: build, directoryHint: .isDirectory) }
    func tiles(_ build: String) -> URL { self.build(build).appending(path: "tiles", directoryHint: .isDirectory) }
    func staging(_ region: String, _ build: String) -> URL { self.build(build).appending(path: "staging/\(region)", directoryHint: .isDirectory) }
    /// Its tiles, one to a line. Written last, so it says that they are all there.
    func list(_ region: String, _ build: String) -> URL { self.build(build).appending(path: "\(region).list") }

    /// Readable with the phone locked, as on a ride, and left out of backups: it can all be fetched again.
    static func protect(_ url: URL) throws {
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
        try RecordIO.real.excludeFromBackup(url)
    }

    func make(_ folder: URL) throws {
        for folder in [root, folder] where !FileManager.default.fileExists(atPath: folder.path) {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
                                                    attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            try RecordIO.real.excludeFromBackup(folder)
        }
    }

    static func delete(_ url: URL) {
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        try? FileManager.default.removeItem(at: url)
    }

    static func names(in folder: URL) -> [String] { (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? [] }

    func move(_ file: URL, to place: URL) throws {
        try make(place.deletingLastPathComponent())
        Self.delete(place)
        try FileManager.default.moveItem(at: file, to: place)
        try Self.protect(place)
    }

    // MARK: Routing tiles

    struct Listed: Equatable, Sendable {
        var tiles: [String: Int] = [:]
        var largest: Int { tiles.values.max() ?? 0 }
    }

    func readList(_ region: String, _ build: String) -> Listed? {
        guard let text = try? String(contentsOf: list(region, build), encoding: .utf8), text.last == "\n" else { return nil }
        var listed = Listed()
        for line in text.split(separator: "\n") {
            let parts = line.split(separator: "\t")
            guard parts.count == 2, let bytes = Int(parts[1]), bytes >= 0,
                  parts[0].wholeMatch(of: /[0-2](\/[0-9]{3}){2,3}\.gph/) != nil else { return nil }
            listed.tiles[String(parts[0])] = bytes
        }
        return listed.tiles.isEmpty ? nil : listed
    }

    /// Moves what was unpacked in among the tiles of the other regions. A tile that is there already is the same one: names
    /// and bytes come from one build.
    func install(_ tiles: [TileArchive.Tile], of region: String, _ build: String) throws {
        let staged = staging(region, build), all = self.tiles(build)
        var moved: [URL] = []
        defer {
            moved.forEach(Self.delete)
            Self.delete(staged)
        }
        for tile in tiles {
            let place = all.appending(path: tile.path), from = staged.appending(path: tile.path)
            if Self.size(place) == tile.bytes { continue }
            try make(place.deletingLastPathComponent())
            try FileManager.default.moveItem(at: from, to: place)
            moved.append(place)
        }
        let list = list(region, build)
        try Data(tiles.map { "\($0.path)\t\($0.bytes)\n" }.joined().utf8).write(to: list, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        try? RecordIO.real.excludeFromBackup(list)
        moved.removeAll()
    }

    /// The tiles that no other region of the build needs. The list goes first: without it they count as no region's.
    func remove(_ region: String, _ build: String) {
        guard let mine = readList(region, build),
              let names = try? FileManager.default.contentsOfDirectory(atPath: self.build(build).path) else { return }
        var needed: Set<String> = []
        for name in names where name.hasSuffix(".list") && name != "\(region).list" {
            guard let other = readList(String(name.dropLast(5)), build) else { return }
            needed.formUnion(other.tiles.keys)
        }
        Self.delete(list(region, build))
        guard !FileManager.default.fileExists(atPath: list(region, build).path) else { return }
        if needed.isEmpty { return Self.delete(self.build(build)) }
        for tile in mine.tiles.keys where !needed.contains(tile) { Self.delete(tiles(build).appending(path: tile)) }
    }

    static func size(_ file: URL) -> Int? { (try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? Int }
}
