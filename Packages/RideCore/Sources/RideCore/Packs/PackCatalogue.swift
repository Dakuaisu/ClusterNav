import Foundation

/// What this app can do with a pack. The scripts in scripts/packs write the same words.
public enum PackFormat {
    public static let catalogueSchema = 1
    /// The way the map's data is laid out, for which the app's styles are made.
    public static let mapTiles = "protomaps-4"
    public static let mapFile = "pmtiles"
    public static let routingArchive = "tiles-tar"
    /// Changes together with the valhalla-mobile version in project.yml.
    public static let valhallaSeries = "3.9"
}

public enum PackCatalogueProblem: Error, Equatable, Sendable {
    case tooLarge
    case corrupt
    case unknownSchema(Int)
}

/// The list of regions that a host offers. It comes from a server, so nothing in it is taken on trust: a region that breaks
/// a rule is left out, and the rest is kept.
public struct PackCatalogue: Codable, Equatable, Sendable {
    public let schema: Int
    public let generated: String
    public let licence: String
    public let base: URL?
    public let routing: RoutingBuild?
    public let regions: [PackRegion]

    static let mostBytes = 2_000_000, mostRegions = 500

    public static func read(_ data: Data) throws(PackCatalogueProblem) -> PackCatalogue {
        guard data.count <= mostBytes else { throw .tooLarge }
        struct Schema: Decodable { let schema: Int }
        guard let schema = try? JSONDecoder().decode(Schema.self, from: data).schema else { throw .corrupt }
        guard schema == PackFormat.catalogueSchema else { throw .unknownSchema(schema) }
        guard let raw = try? JSONDecoder().decode(Raw.self, from: data), raw.regions.count <= mostRegions else { throw .corrupt }
        var base: URL?
        if let text = raw.base {
            guard text.hasPrefix("https://"), text.hasSuffix("/"), let url = URL(string: text), url.host() != nil else { throw .corrupt }
            base = url
        }
        let routing = raw.routing.flatMap { PackRules.isBuild($0.build) ? $0 : nil }
        var ids: Set<String> = [], files: Set<String> = [], regions: [PackRegion] = []
        for region in raw.regions.compactMap(\.value) {
            guard let checked = region.checked(routing: routing), !ids.contains(checked.id), files.isDisjoint(with: checked.files) else { continue }
            ids.insert(checked.id)
            files.formUnion(checked.files)
            regions.append(checked)
        }
        return PackCatalogue(schema: schema, generated: raw.generated, licence: raw.licence, base: base, routing: routing, regions: regions)
    }

    /// Beside the catalogue, unless it names another place.
    public func address(of file: String, catalogue: URL) -> URL { (base ?? catalogue.deletingLastPathComponent()).appending(path: file) }

    private struct Raw: Decodable {
        let generated: String
        let licence: String
        let base: String?
        let routing: RoutingBuild?
        let regions: [Lenient]
    }

    /// One region that makes no sense doesn't cost the others.
    private struct Lenient: Decodable {
        let value: RawRegion?
        init(from decoder: Decoder) throws { value = try? RawRegion(from: decoder) }
    }

    private struct RawRegion: Decodable {
        struct Map: Decodable {
            let format, build, tiles, file, sha256: String
            let minZoom, maxZoom, bytes: Int
        }
        struct Routing: Decodable {
            let format, file, sha256: String
            let bytes, tiles: Int
            let probe: RoutingPart.Probe
        }
        let id, name, group: String
        let cells: [[Int]]
        let map: Map?
        let routing: Routing?

        func checked(routing build: RoutingBuild?) -> PackRegion? {
            guard PackRules.isID(id), PackRules.isName(name), PackRules.isName(group), let cells = PackCells(runs: cells) else { return nil }
            var region = PackRegion(id: id, name: name, group: group, cells: cells, map: nil, routing: nil, needsNewerApp: false)
            if let map {
                if map.format == PackFormat.mapFile, map.tiles == PackFormat.mapTiles {
                    guard PackRules.isFile(map.file, "pmtiles"), PackRules.isSum(map.sha256), PackRules.isSize(map.bytes), PackRules.isBuild(map.build),
                          0 <= map.minZoom, map.minZoom <= map.maxZoom, map.maxZoom <= 15 else { return nil }
                    region.map = MapPart(build: map.build, minZoom: map.minZoom, maxZoom: map.maxZoom, file: map.file, bytes: map.bytes, sha256: map.sha256)
                } else {
                    region.needsNewerApp = true
                }
            }
            if let routing {
                if routing.format == PackFormat.routingArchive, let build, build.valhalla.hasPrefix(PackFormat.valhallaSeries + ".") {
                    guard PackRules.isFile(routing.file, "tar"), PackRules.isSum(routing.sha256), PackRules.isSize(routing.bytes), routing.tiles > 0,
                          routing.probe.isOnEarth else { return nil }
                    region.routing = RoutingPart(file: routing.file, bytes: routing.bytes, sha256: routing.sha256, tiles: routing.tiles, probe: routing.probe)
                } else {
                    region.needsNewerApp = true
                }
            }
            return region
        }
    }
}

enum PackRules {
    static func isID(_ text: String) -> Bool { text.wholeMatch(of: /[a-z0-9][a-z0-9-]{1,23}/) != nil }
    /// It becomes the name of a file on the phone, so nothing that could lead out of its folder gets through.
    static func isFile(_ text: String, _ kind: String) -> Bool { text.wholeMatch(of: /[a-z0-9][a-z0-9-]{0,59}\.(pmtiles|tar)/)?.1 == kind[...] }
    static func isSum(_ text: String) -> Bool { text.wholeMatch(of: /[0-9a-f]{64}/) != nil }
    static func isBuild(_ text: String) -> Bool { text.wholeMatch(of: /[0-9]{8}[a-z]?/) != nil }
    static func isName(_ text: String) -> Bool { (1...60).contains(text.count) && !text.contains { $0.isNewline } }
    static func isSize(_ bytes: Int) -> Bool { (1...4_000_000_000).contains(bytes) }
}

/// The one build that all routing tiles of a catalogue come from. Tiles of two builds don't fit together.
public struct RoutingBuild: Codable, Equatable, Sendable {
    public let build: String
    public let valhalla: String
    /// The day of the map data, as in 2026-12-27.
    public let data: String

    public init(build: String, valhalla: String, data: String) {
        self.build = build
        self.valhalla = valhalla
        self.data = data
    }
}

public struct PackRegion: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let group: String
    public let cells: PackCells
    public internal(set) var map: MapPart?
    public internal(set) var routing: RoutingPart?
    /// It has a part in a form that this app doesn't know.
    public internal(set) var needsNewerApp: Bool

    var files: Set<String> { Set([map?.file, routing?.file].compactMap { $0 }) }
}

public struct MapPart: Codable, Equatable, Sendable {
    public let build: String
    public let minZoom: Int
    public let maxZoom: Int
    public let file: String
    public let bytes: Int
    public let sha256: String
}

public struct RoutingPart: Codable, Equatable, Sendable {
    public struct Place: Codable, Equatable, Sendable {
        public let lat: Double
        public let lon: Double
        public var coordinate: Coordinate? { Coordinate(latitude: lat, longitude: lon) }
    }
    /// A short route that is known to be in these tiles.
    public struct Probe: Codable, Equatable, Sendable {
        public let from: Place
        public let to: Place
        var isOnEarth: Bool { from.coordinate != nil && to.coordinate != nil }
    }

    public let file: String
    public let bytes: Int
    public let sha256: String
    /// How many there are in the archive.
    public let tiles: Int
    public let probe: Probe
}

/// The quarter-degree cells a region is made of: `[row, first column, last column]`, sorted. They are the finest tiles of
/// the routing engine, and the map is cut along them too, so a place in one of them has both.
public struct PackCells: Codable, Equatable, Sendable {
    static let rows = 720, columns = 1_440, mostRuns = 2_000
    public let runs: [[Int]]

    public init?(runs: [[Int]]) {
        guard (1...Self.mostRuns).contains(runs.count) else { return nil }
        var last = (row: -1, column: -1)
        for run in runs {
            guard run.count == 3, (0..<Self.rows).contains(run[0]), 0 <= run[1], run[1] <= run[2], run[2] < Self.columns,
                  run[0] > last.row || run[0] == last.row && run[1] > last.column else { return nil }
            last = (run[0], run[2])
        }
        self.runs = runs
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        guard let cells = PackCells(runs: try container.decode([[Int]].self)) else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "cells out of range or out of order")
        }
        self = cells
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(runs)
    }

    public func contains(_ place: Coordinate) -> Bool {
        // The pole and the date line belong to the last row and column.
        let row = min(Int((place.latitude + 90) * 4), Self.rows - 1), column = min(Int((place.longitude + 180) * 4), Self.columns - 1)
        return runs.contains { $0[0] == row && ($0[1]...$0[2]).contains(column) }
    }

    public var count: Int { runs.reduce(0) { $0 + $1[2] - $1[1] + 1 } }
    /// The numbers of these cells as tiles of the finest level.
    public var tileIDs: [Int] { runs.flatMap { run in (run[1]...run[2]).map { run[0] * Self.columns + $0 } } }
}
