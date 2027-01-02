import Foundation
import Testing
@testable import RideCore

/// The made-up regions that scripts/packs/make-fixture.mjs writes.
private enum PackFixture {
    static let folder = Bundle.module.url(forResource: "packs", withExtension: nil)!.appending(path: "v1")
    static func data(_ name: String = "catalog.json") throws -> Data { try Data(contentsOf: folder.appending(path: name)) }
    static func catalogue() throws -> PackCatalogue { try PackCatalogue.read(data()) }

    /// The catalogue with something changed in the first region.
    static func changed(_ change: (inout [String: Any]) -> Void) throws -> PackCatalogue {
        var json = try #require(try JSONSerialization.jsonObject(with: data()) as? [String: Any]), regions = try #require(json["regions"] as? [[String: Any]])
        change(&regions[0])
        json["regions"] = regions
        return try PackCatalogue.read(JSONSerialization.data(withJSONObject: json))
    }

    static func changedList(_ change: (inout [String: Any]) -> Void) throws -> Data {
        var json = try #require(try JSONSerialization.jsonObject(with: data()) as? [String: Any])
        change(&json)
        return try JSONSerialization.data(withJSONObject: json)
    }

    static func temporary() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "packs-\(UUID())")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}

private func set(_ part: String, _ key: String, _ value: Any) -> (inout [String: Any]) -> Void {
    { region in
        var changed = region[part] as? [String: Any] ?? [:]
        changed[key] = value
        region[part] = changed
    }
}

@Suite("Pack catalogue")
struct PackCatalogueTests {
    @Test func theCatalogueThePipelineWritesIsRead() throws {
        let list = try PackFixture.catalogue()
        #expect(list.schema == 1 && list.routing == RoutingBuild(build: "20260101", valhalla: "3.9.2", data: "2026-01-01") && list.licence.contains("OpenStreetMap"))
        #expect(list.regions.map(\.id) == ["zz", "zy"] && list.regions.map(\.name) == ["Testland", "Otherland"] && !list.regions.contains(where: \.needsNewerApp))
        let region = try #require(list.regions.first)
        #expect(region.map?.file == "zz-20260101.pmtiles" && region.map?.maxZoom == 14 && region.map?.bytes == 127)
        #expect(region.routing?.tiles == 3 && region.routing?.probe.from.coordinate == Coordinate(latitude: 12.875, longitude: 77.625))
        #expect(region.cells.count == 1 && region.cells.tileIDs == [592_870])
        #expect(try JSONDecoder().decode(PackCatalogue.self, from: JSONEncoder().encode(list)) == list, "the app keeps a copy")
        #expect(try PackCatalogue.read(PackFixture.data("catalog-next.json")).routing?.build == "20260201")
    }

    @Test func aListFromANewerSchemaIsRefused() throws {
        func problem(_ data: Data) -> PackCatalogueProblem? {
            do { _ = try PackCatalogue.read(data); return nil } catch { return error }
        }
        #expect(problem(try PackFixture.changedList { $0["schema"] = 2 }) == .unknownSchema(2))
        #expect(problem(Data(#"{"schema":7}"#.utf8)) == .unknownSchema(7), "whatever else it holds")
        for bad in ["", "[]", "{}", #"{"schema":1}"#] { #expect(problem(Data(bad.utf8)) == .corrupt, "\(bad)") }
        #expect(problem(Data(count: 2_000_001)) == .tooLarge)
        for base in ["http://example.org/", "https://example.org", "https:///", "file:///"] {
            #expect(problem(try PackFixture.changedList { $0["base"] = base }) == .corrupt, "\(base)")
        }
    }

    @Test(arguments: ["../x.pmtiles", "a/b.pmtiles", ".hidden.pmtiles", "x.zip", "x.tar", "X.pmtiles", "", "x.pmtiles\n", String(repeating: "a", count: 61) + ".pmtiles"])
    func aRegionWithABadFileIsLeftOutAndTheRestKept(_ name: String) throws {
        #expect(try PackFixture.changed(set("map", "file", name)).regions.map(\.id) == ["zy"])
        #expect(try PackFixture.changed(set("routing", "file", name.replacing("pmtiles", with: "tar").replacing("x.tar", with: "x.pmtiles"))).regions.map(\.id) == ["zy"])
    }

    @Test func aRegionWithABadNameIsLeftOutAndTheRestKept() throws {
        let bad: [(String, Any)] = [("id", "ZZ"), ("id", "z"), ("id", "-zz"), ("id", "../zz"), ("id", String(repeating: "z", count: 25)), ("name", ""), ("name", String(repeating: "n", count: 61)),
                                    ("name", "a\nb"), ("group", ""), ("cells", [[Int]]()), ("cells", [[720, 0, 0]]), ("cells", [[1, 5, 4]]), ("cells", [[1, 2, 3], [1, 3, 4]]), ("cells", [[1, 2]]), ("cells", "all")]
        for (key, value) in bad { #expect(try PackFixture.changed { $0[key] = value }.regions.map(\.id) == ["zy"], "\(key): \(value)") }
        for (part, key, value) in [("map", "bytes", 0), ("map", "bytes", 4_000_000_001), ("map", "maxZoom", 16), ("map", "minZoom", 15), ("routing", "tiles", 0)] as [(String, String, Any)] {
            #expect(try PackFixture.changed(set(part, key, value)).regions.map(\.id) == ["zy"], "\(part).\(key): \(value)")
        }
        #expect(try PackFixture.changed(set("routing", "probe", ["from": ["lat": 91, "lon": 0], "to": ["lat": 0, "lon": 0]])).regions.map(\.id) == ["zy"])
        #expect(try PackFixture.changed { $0["id"] = "zy" }.regions.map(\.name) == ["Testland"], "the later of two with one id")
        #expect(try PackFixture.changed(set("map", "file", "zy-20260101.pmtiles")).regions.map(\.id) == ["zz"], "and of two with one file")
    }

    @Test func aChecksumMustBeSixtyFourHexDigits() throws {
        for sum in ["", String(repeating: "a", count: 63), String(repeating: "A", count: 64), String(repeating: "g", count: 64), String(repeating: "a", count: 65)] {
            #expect(try PackFixture.changed(set("routing", "sha256", sum)).regions.map(\.id) == ["zy"], "\(sum)")
        }
    }

    @Test func aPartForANewerAppIsNotOffered() throws {
        let map = try #require(try PackFixture.changed(set("map", "tiles", "protomaps-5")).regions.first)
        #expect(map.id == "zz" && map.map == nil && map.routing != nil && map.needsNewerApp)
        let routing = try #require(try PackFixture.changed(set("routing", "format", "extract-tar")).regions.first)
        #expect(routing.map != nil && routing.routing == nil && routing.needsNewerApp)
        for version in ["4.0.0", "3.90.1", "3.9"] {
            let list = try PackCatalogue.read(PackFixture.changedList { $0["routing"] = ["build": "20260101", "valhalla": version, "data": "2026-01-01"] })
            #expect(list.regions.allSatisfy { $0.routing == nil && $0.map != nil && $0.needsNewerApp }, "\(version)")
        }
    }

    @Test func filesAreFoundBesideTheCatalogueOrAtItsBase() throws {
        let catalogue = try #require(URL(string: "https://packs.example.org/v1/catalog.json"))
        #expect(try PackFixture.catalogue().address(of: "zz-20260101.pmtiles", catalogue: catalogue).absoluteString == "https://packs.example.org/v1/zz-20260101.pmtiles")
        let elsewhere = try PackCatalogue.read(PackFixture.changedList { $0["base"] = "https://example.com/files/r1/" })
        #expect(elsewhere.address(of: "zz-r20260101.tar", catalogue: catalogue).absoluteString == "https://example.com/files/r1/zz-r20260101.tar")
    }

    @Test func aPlaceIsCoveredByItsCellOnly() throws {
        let regions = try PackFixture.catalogue().regions
        func covering(_ latitude: Double, _ longitude: Double) throws -> [String] {
            let place = try #require(Coordinate(latitude: latitude, longitude: longitude))
            return regions.filter { $0.cells.contains(place) }.map(\.id)
        }
        #expect(try covering(12.97, 77.59) == ["zz"] && covering(12.97, 77.80) == ["zy"] && covering(13.30, 77.59).isEmpty)
        #expect(try covering(12.75, 77.5) == ["zz"] && covering(12.97, 77.75) == ["zy"], "a border belongs to the cell north and east of it")
        for (latitude, longitude) in [(90.0, 180.0), (-90, -180), (90, -180), (0, 180)] { #expect(try covering(latitude, longitude).isEmpty) }
        let corner = try #require(PackCells(runs: [[719, 1_439, 1_439]]))
        #expect(corner.contains(Coordinate(latitude: 90, longitude: 180)!))
    }
}

@Suite("Tile archive")
struct TileArchiveTests {
    private let folder: URL

    init() throws { folder = try PackFixture.temporary() }

    /// One member as the scripts write it, with a checksum that fits.
    private func member(_ name: String, _ data: Data = Data("tile".utf8), type: Character = "0", prefix: String = "") -> Data {
        var head = [UInt8](repeating: 0, count: 512)
        func write(_ text: String, _ at: Int) { head.replaceSubrange(at..<at + text.utf8.count, with: Array(text.utf8)) }
        write(String(name.prefix(100)), 0)
        write("0000644", 100)
        write(String(repeating: "0", count: 11 - String(data.count, radix: 8).count) + String(data.count, radix: 8), 124)
        write("        ", 148)
        write(String(type), 156)
        write("ustar", 257)
        write(prefix, 345)
        let sum = String(head.reduce(0) { $0 + Int($1) }, radix: 8)
        write(String(repeating: "0", count: 6 - sum.count) + sum + "\0 ", 148)
        return Data(head) + data + Data(count: (512 - data.count % 512) % 512)
    }

    private func unpack(_ data: Data, finish: (URL) throws -> Void = { _ in }) throws -> Result<[TileArchive.Tile], TileArchive.Problem> {
        let archive = folder.appending(path: "a.tar")
        try data.write(to: archive)
        do { return .success(try TileArchive.unpack(archive, into: folder.appending(path: "tiles"), finish: finish)) } catch { return .failure(error) }
    }

    private func files() -> [String] {
        let all = FileManager.default.enumerator(atPath: folder.appending(path: "tiles").path)?.compactMap { $0 as? String } ?? []
        return all.filter { $0.contains(".") }.sorted()
    }

    @Test func theTilesOfAnArchiveAreUnpackedWhereTheyBelong() throws {
        var finished: [String] = []
        let tiles = try TileArchive.unpack(PackFixture.folder.appending(path: "zz-r20260101.tar"), into: folder.appending(path: "tiles")) { finished.append($0.lastPathComponent) }
        let names = ["0/002/314.gph", "1/036/977.gph", "2/000/592/870.gph"]
        #expect(tiles == names.map { .init(path: $0, bytes: $0.utf8.count) } && files() == names)
        for name in names { #expect(try String(contentsOf: folder.appending(path: "tiles/\(name)"), encoding: .utf8) == name) }
        #expect(finished == ["314.gph.part", "977.gph.part", "870.gph.part"], "before each takes its place")
        // Larger than one piece, and not a whole number of blocks.
        let large = Data((0..<(3 << 20) + 77).map { UInt8(truncatingIfNeeded: $0 &* 31) })
        #expect(try unpack(member("2/000/592/870.gph", large) + Data(count: 1_024)).get().first?.bytes == large.count)
        #expect(try Data(contentsOf: folder.appending(path: "tiles/2/000/592/870.gph")) == large)
        #expect(try unpack(Data(count: 1_024)).get().isEmpty)
    }

    @Test func anArchiveCutShortIsRefused() throws {
        let whole = try PackFixture.data("zz-r20260101.tar")
        for count in [0, 1, 511, 512, 520, 1_024, 3_000, 3_072, 3_584] { #expect(try unpack(whole.prefix(count)) == .failure(.truncated), "\(count)") }
        #expect(try unpack(member("0/002/314.gph") + Data(count: 512) + member("0/002/315.gph")) == .failure(.badHeader), "one empty block is not the end")
    }

    @Test func aHeaderWithAWrongChecksumIsRefused() throws {
        var data = try PackFixture.data("zz-r20260101.tar")
        data[0] = UInt8(ascii: "1")
        #expect(try unpack(data) == .failure(.badHeader) && files().isEmpty)
        #expect(try unpack(Data(repeating: 65, count: 2_048)) == .failure(.badHeader))
    }

    @Test(arguments: ["../../x.gph", "/etc/passwd", "3/000/000/001.gph", "0/999/999.gph", "0/004/050.gph", "1/064/800.gph", "2/001/036/800.gph", "2/000/001.gph", "0/000/000/001.gph",
                      "0/002/314.gph.gz", "0/002/../314.gph", "0//002/314.gph", "", "readme.txt"])
    func whatIsNotATileIsRefused(_ name: String) throws {
        #expect(try unpack(member(name) + Data(count: 1_024)) == .failure(.unexpectedEntry(name)) && files().isEmpty)
    }

    @Test func onlyPlainFilesAreUnpacked() throws {
        let duplicate = member("0/002/314.gph")
        #expect(try unpack(duplicate + duplicate + Data(count: 1024)) == .failure(.unexpectedEntry("0/002/314.gph")))
        // A symbolic link, a hard link, a folder, a record with a longer name, and GNU's own.
        for type in "2" + "1" + "5" + "x" + "g" + "L" { #expect(try unpack(member("0/002/314.gph", type: type) + Data(count: 1_024)) == .failure(.unexpectedEntry("0/002/314.gph")), "\(type)") }
        #expect(try unpack(member("0/002/314.gph", prefix: "..") + Data(count: 1_024)) == .failure(.unexpectedEntry("0/002/314.gph")))
        #expect(try unpack(member("0/002/314.gph", type: "\0") + Data(count: 1_024)).get().count == 1, "the older sign for a plain file")
        #expect(TileArchive.isTile("0/004/049.gph") && TileArchive.isTile("1/064/799.gph") && TileArchive.isTile("2/001/036/799.gph"), "the last of each level")
    }

    @Test func noHalfWrittenTileIsLeftBehind() throws {
        let whole = member("0/002/314.gph") + member("0/002/315.gph", Data(count: 4_000))
        #expect(try unpack(whole.dropLast(3_000)) == .failure(.truncated) && files() == ["0/002/314.gph"])
        struct Full: Error {}
        #expect(try unpack(whole + Data(count: 1_024)) { if $0.lastPathComponent.hasPrefix("315") { throw Full() } } == .failure(.storage) && files() == ["0/002/314.gph"])
        #expect(throws: TileArchive.Problem.storage) { try TileArchive.unpack(folder.appending(path: "nothing.tar"), into: folder) }
    }
}

@Suite("Map file header")
struct MapPackHeaderTests {
    @Test func aMapFileIsKnownByItsFirstBytes() throws {
        let data = try PackFixture.data("zz-20260101.pmtiles"), header = try #require(MapPackHeader(data))
        #expect(header.minZoom == 0 && header.maxZoom == 14 && header.dataEnd == 127 && MapPackHeader(data + Data(count: 9)) == header)
        #expect(MapPackHeader((Data(count: 5) + data).dropFirst(5)) == header, "a slice too")
    }

    @Test func whatIsNotAMapIsRefused() throws {
        let data = try PackFixture.data("zz-20260101.pmtiles")
        for (at, value) in [(0, 0), (7, 2), (97, 0), (97, 3), (98, 3), (98, 0), (99, 2), (100, 15), (101, 16)] {
            var bad = data
            bad[at] = UInt8(value)
            #expect(MapPackHeader(bad) == nil, "byte \(at) is \(value)")
        }
        var endless = data
        for index in [8, 24, 40] {
            var section = data
            section[index] = 127
            section[index + 8] = 42
            #expect(MapPackHeader(section)?.dataEnd == 169)
        }
        for i in 56..<72 { endless[i] = 0xFF }
        #expect(MapPackHeader(endless) == nil && MapPackHeader(data.prefix(100)) == nil && MapPackHeader(Data()) == nil)
    }
}

@Test func aFileIsHashedInPieces() throws {
    let part = try #require(try PackFixture.catalogue().regions.first?.routing)
    #expect(try FileDigest.sha256(of: PackFixture.folder.appending(path: part.file)) == part.sha256)
    let folder = try PackFixture.temporary(), large = folder.appending(path: "large")
    try Data(repeating: 0x61, count: FileDigest.piece + 1).write(to: large)
    let other = folder.appending(path: "empty")
    try Data().write(to: other)
    #expect(try FileDigest.sha256(of: other) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    // python3 -c "import hashlib; print(hashlib.sha256(b'a' * (2**20 + 1)).hexdigest())"
    #expect(try FileDigest.sha256(of: large) == "4a3f0c0c213adea174f9a3d4c13177315b588bdb2e9c1012d3d0bf0453ca0f6a", "its last piece counts too")
}
