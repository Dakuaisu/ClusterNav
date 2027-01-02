import Foundation
import RideCore
import SQLite3
import Testing
@testable import ClusterNav

@MainActor
struct HazardPackTests {
    @Test func metadataMustBeABoundedTable() throws {
        let view = try fixture(), many = try fixture()
        try change("ALTER TABLE meta RENAME TO original; CREATE VIEW meta AS SELECT * FROM original", in: view)
        try change((1...33).map { "INSERT INTO meta(key,value) VALUES('extra\($0)','x');" }.joined(), in: many)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: view) }
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: many) }
    }

    @Test func denseBreakersDoNotCrowdOutNearbyCameras() async throws {
        let url = try fixture()
        try change("DELETE FROM hazard;" + (1...250).map { id in
            "INSERT INTO hazard(id,min_lat,max_lat,min_lon,max_lon,kind,bearing,oneway) VALUES(\(id),0,0,100000,100000,2,NULL,0);"
        }.joined() + "INSERT INTO hazard(id,min_lat,max_lat,min_lon,max_lon,kind,bearing,oneway) VALUES(300,0,0,0,0,1,NULL,0)", in: url)
        let box = try #require(HazardBounds(south: -0.02, west: -0.02, north: 0.02, east: 0.02))
        let pack = try HazardPack(url: url)
        let rows = try await pack.hazards(in: box)
        #expect(rows.first?.id == 300 && rows.count == 201)
    }

    @Test func aHazardViewIsNotAnRTree() throws {
        let url = try fixture()
        try change("ALTER TABLE hazard RENAME TO original; CREATE VIEW hazard AS SELECT * FROM original", in: url)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: url) }
    }

    @Test func intersectionWrapsAtTheDateLine() throws {
        let crossing = try #require(HazardBounds(south: -1, west: 179, north: 1, east: -179))
        let west = try #require(HazardBounds(south: 0, west: -180, north: 2, east: -179.5))
        let other = try #require(HazardBounds(south: 0, west: -10, north: 1, east: 10))
        #expect(crossing.intersects(west) && west.intersects(crossing) && !other.intersects(crossing))
    }

    private func file(_ name: String) throws -> URL {
        let directory = TestStorage.directory()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appending(path: name)
    }

    private func fixture(_ name: String = "hazards.sqlite") throws -> URL {
        let url = try file(name)
        try Fixtures.data("hazards.sqlite").write(to: url)
        return url
    }

    private func change(_ statement: String, in url: URL) throws {
        var database: OpaquePointer?
        #expect(sqlite3_open(url.path, &database) == SQLITE_OK)
        defer { sqlite3_close(database) }
        #expect(sqlite3_exec(database, statement, nil, nil, nil) == SQLITE_OK)
    }

    /// The operating system must supply the R-Tree extension used by the pack.
    @Test func sqliteHasRTree() {
        #expect(HazardPack.hasRTree == (sqlite3_compileoption_used("ENABLE_RTREE") != 0))
        #expect(HazardPack.hasRTree)
    }

    /// A generated pack opens without making side files, including when its name needs URL escaping.
    @Test func opensTheFixtureReadOnly() async throws {
        let url = try fixture("road #1.sqlite"), pack = try HazardPack(url: url)
        let metadata = pack.metadata
        #expect(metadata.region == "Fixture" && metadata.sourceDate == "2026-01-01" && metadata.count == 9)
        #expect(metadata.bounds.contains(try #require(Coordinate(latitude: 0, longitude: 179.9999))))
        let files = try FileManager.default.contentsOfDirectory(atPath: url.deletingLastPathComponent().path)
        #expect(files == [url.lastPathComponent])
    }

    /// A lookup preserves large OSM IDs, integer coordinates and unknown bearings.
    @Test func readsOnlyTheRequestedBox() async throws {
        let pack = try HazardPack(url: fixture())
        let box = try #require(HazardBounds(south: -0.001, west: -0.001, north: 0.001, east: 0.02))
        let rows = try await pack.hazards(in: box)
        #expect(Set(rows.map(\.id)) == [1001, 1002])
        let camera = try #require(rows.first { $0.id == 1001 })
        #expect(camera.kind == .speedCamera && camera.at.latitude == 0.0000001 && camera.bearing == 270)
        #expect(rows.first { $0.id == 1002 }?.bearing == nil)
    }

    /// A box crossing 180 degrees finds nodes on both sides instead of most of the world.
    @Test func readsAcrossTheDateLine() async throws {
        let pack = try HazardPack(url: fixture())
        let box = try #require(HazardBounds(south: -0.001, west: 179.9, north: 0.001, east: -179.9))
        let rows = try await pack.hazards(in: box)
        #expect(Set(rows.map(\.id)) == [1009, 12_345_678_901])
    }

    /// A different database, a newer version and a misleading format are all refused.
    @Test func refusesFilesThatAreNotThisPack() throws {
        let wrong = try file("wrong.sqlite")
        try Data("not a database".utf8).write(to: wrong)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: wrong) }
        let newer = try fixture()
        try change("PRAGMA user_version=2", in: newer)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: newer) }
        let other = try fixture()
        try change("UPDATE meta SET value='other' WHERE key='format'", in: other)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: other) }
    }

    /// Malformed bounding boxes cannot be used to decide whether a pack covers the rider.
    @Test func refusesInvalidCoverage() throws {
        #expect(HazardBounds(south: -91, west: 0, north: 0, east: 1) == nil)
        #expect(HazardBounds(south: 2, west: 0, north: 1, east: 1) == nil)
        let url = try fixture()
        try change("UPDATE meta SET value='invalid' WHERE key='bbox'", in: url)
        #expect(throws: HazardPack.Failure.self) { try HazardPack(url: url) }
    }
}
