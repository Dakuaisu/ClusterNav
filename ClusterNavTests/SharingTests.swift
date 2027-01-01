import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct SharingTests {
    private func file(_ text: String) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).gpx")
        try Data(text.utf8).write(to: url)
        return url
    }

    /// A negative timestamp must not turn into a date after 1970.
    @Test func aSharedFileFromBefore1970Expires() throws {
        var now = Date(timeIntervalSince1970: -20 * 24 * 3_600)
        let folder = TestStorage.directory(), name = "ClusterNavTests.share.\(UUID())"
        defer { try? FileManager.default.removeItem(at: folder) }
        let handoff = ShareInbox(folder: folder, board: name, now: { now })
        #expect(handoff.put("geo:13.01,77.58") == .kept)
        #expect(handoff.peek() == ["geo:13.01,77.58"])
        now += 8 * 24 * 3_600
        #expect(handoff.peek().isEmpty)
        #expect(try FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent("shared").path).isEmpty)
    }

    /// The shared folder can exist before its individual files are marked.
    @Test func theSharedFolderIsExcludedFromBackups() throws {
        let folder = TestStorage.directory(), name = "ClusterNavTests.share.\(UUID())"
        defer { try? FileManager.default.removeItem(at: folder) }
        let handoff = ShareInbox(folder: folder, board: name)
        #expect(handoff.put("geo:13.01,77.58") == .kept)
        let shared = folder.appendingPathComponent("shared", isDirectory: true)
        #expect(try shared.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    }

    @Test func aFriendsPlanIsSavedAndNothingStarts() async throws {
        let h = RideHarness()
        let plan = RidePlan(name: "Coast", destination: Favourite(label: "Office", coordinate: h.office), stops: [h.fuel],
                            preferences: RoutePreferences(avoidTolls: true, avoidHighways: false))
        await h.model.importRoute(from: try file(GPXExport.plan(plan)))
        #expect(h.model.plans.items.map(\.summary) == [plan.summary] && h.model.routes.routes.isEmpty)
        #expect(h.model.routeMessage == "Saved Coast in your ride plans." && h.model.stage == .choosing && h.spy.routeRequests == 0)
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.plans.items.count == 1)
    }

    /// Round the block until it is long enough: nothing is left once the start is hidden.
    @Test func aLoopNearHomeIsNotOfferedWithoutItsEnds() async throws {
        let h = RideHarness()
        let points = (0...160).map { i in
            FakeDirections.point(h.office, x: 200 * cos(Double(i) * .pi / 20), y: 200 * sin(Double(i) * .pi / 20))
        }
        await h.model.importRoute(from: try file(GPXExport.route(name: "Block", points: points, gaps: [], waypoints: [])))
        let route = try #require(h.model.routes.routes.first)
        #expect(route.distanceMetres > 4_500 && !route.canShareWithoutEnds)
        #expect(!SavedRouteShareReview(route: route).hideEnds)
        #expect(h.model.routes.gpx(route.id, withoutEnds: true) == nil)
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.routes.routes.first?.canShareWithoutEnds == false)
    }

    @Test func aFileThatCannotBeOpenedIsReported() async {
        let h = RideHarness()
        await h.model.importRoute(from: .failure(CocoaError(.fileReadNoPermission)))
        #expect(h.model.routeMessage == "That file couldn't be opened.")
    }

    @Test func aSavedRouteCanBeHandedOnWithOrWithoutItsEnds() async throws {
        let h = RideHarness()
        let points = (0...100).map { Coordinate(latitude: 12.97 + Double($0) * 0.00045, longitude: 77.59)! }
        let pins = [RouteWaypoint(at: points[0], name: "Start", kind: .other, alongMetres: 0),
                    RouteWaypoint(at: points[50], name: "Viewpoint", kind: .view, alongMetres: 2_500)]
        await h.model.importRoute(from: try file(GPXExport.route(name: "Hills", points: points, gaps: [], waypoints: pins)))
        let route = try #require(h.model.routes.routes.first)
        #expect(SavedRouteShareReview(route: route).hideEnds)
        let followed = try #require(h.model.routes.followed(SavedRouteRef(id: route.id)))
        let visible = try #require(SavedRouteShareReview.selection(for: followed, hidingEnds: true))
        let full = try #require(SavedRouteShareReview.selection(for: followed, hidingEnds: false))
        #expect(GPXExport.route(name: route.name, points: visible.points, gaps: visible.gaps, waypoints: visible.waypoints)
                == h.model.routes.gpx(route.id, withoutEnds: true))
        #expect(GPXExport.route(name: route.name, points: full.points, gaps: full.gaps, waypoints: full.waypoints)
                == h.model.routes.gpx(route.id, withoutEnds: false))
        #expect(visible.waypoints.map(\.name) == ["Viewpoint"] && full.waypoints.count == 2)
        #expect(SavedRouteShareReview.segments(points: visible.points, gaps: visible.gaps).flatMap { $0 } == visible.points)
        let whole = try GPXFile.parse(Data(try #require(h.model.routes.gpx(route.id, withoutEnds: false)).utf8))
        let cut = try GPXFile.parse(Data(try #require(h.model.routes.gpx(route.id, withoutEnds: true)).utf8))
        #expect(SavedRouteShareReview.segments(points: whole.points, gaps: [50]).map(\.count) == [50, 51])
        #expect(whole.name == "Hills" && whole.points.count == 101 && cut.points[0].distance(to: points[0]) >= 499)
        #expect(h.model.routes.gpx(UUID(), withoutEnds: false) == nil)
        #expect(route.canShareWithoutEnds)
        #expect(SharedGPX(name: "A/B: \"x\"\n", make: { nil }).fileName == "A B   x.gpx" && SharedGPX(name: "..", make: { nil }).fileName == "Route.gpx")
    }
}
