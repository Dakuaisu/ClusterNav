import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct LoopStorageTests {
    private func file(_ longitude: Double, name: String) throws -> GPXFile {
        let points = (0...30).map { Coordinate(latitude: 12.9 + Double($0) * 0.0005, longitude: longitude)! }
        return try GPXFile.generated(points: points, name: name, seconds: 600)
    }

    @Test func anUnkeptLoopDoesNotTakeASavedRouteSlot() throws {
        let directory = TestStorage.directory(), library = RouteLibrary(directory: directory)
        let route = try file(77.5, name: "Route")
        let loop = try #require(library.addGenerated(route, keep: false, now: Date()).id)
        for _ in 0..<RouteLibrary.maxRoutes {
            #expect(library.add(route, fallbackName: "Route", now: Date()) == nil)
        }
        #expect(!library.keepGenerated(loop))
        #expect(library.followed(SavedRouteRef(id: loop)) != nil)
        let folder = directory.appendingPathComponent("routes")
        #expect(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    }

    @Test func replacingAnUnkeptLoopPreservesImportedAndKeptRoutes() throws {
        let directory = TestStorage.directory(), library = RouteLibrary(directory: directory)
        #expect(library.add(try file(77.5, name: "Imported"), fallbackName: "Imported", now: Date()) == nil)
        let imported = try #require(library.routes.first)
        let first = try #require(library.addGenerated(try file(77.6, name: "First"), keep: false, now: Date()).id)
        let second = try #require(library.addGenerated(try file(77.7, name: "Second"), keep: false, now: Date()).id)
        #expect(library.routes.map(\.id).contains(imported.id) && !library.routes.map(\.id).contains(first))
        #expect(library.routes.first?.id == second && library.routes.first?.generated == true)
        #expect(library.keepGenerated(second))
        let third = try #require(library.addGenerated(try file(77.8, name: "Third"), keep: false, now: Date()).id)
        let reopened = RouteLibrary(directory: directory)
        #expect(Set(reopened.routes.map(\.id)) == Set([imported.id, second, third]))
        #expect(reopened.routes.first { $0.id == second }?.generated == nil)
        #expect(reopened.routes.filter { $0.generated == true }.map(\.id) == [third])
        #expect(reopened.followed(SavedRouteRef(id: imported.id)) != nil)
        let exported = try #require(reopened.gpx(third, withoutEnds: false))
        #expect(try GPXFile.parse(Data(exported.utf8)).points.count >= 2)
    }

    @Test func keepingANewLoopStillReplacesThePreviousUnkeptOne() throws {
        let library = RouteLibrary(directory: TestStorage.directory())
        let old = try #require(library.addGenerated(try file(77.5, name: "Old"), keep: false, now: Date()).id)
        let kept = try #require(library.addGenerated(try file(77.6, name: "Kept"), keep: true, now: Date()).id)
        #expect(library.routes.map(\.id) == [kept] && library.routes.first?.generated == nil)
        #expect(library.followed(SavedRouteRef(id: old)) == nil)
    }
}
