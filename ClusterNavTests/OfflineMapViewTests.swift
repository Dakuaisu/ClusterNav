#if canImport(MapLibre)
import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

/// The real map library, with a small pack of Panaji.
@MainActor
struct OfflineMapViewTests {
    private let pack: URL
    private let panaji = Coordinate(latitude: 15.4909, longitude: 73.8278)!

    init() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "a map \(UUID())")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        pack = folder.appending(path: "fixture.pmtiles")
        try Fixtures.data("fixture.pmtiles").write(to: pack)
    }

    private func style(dark: Bool = false) throws -> String {
        let template = try #require(OfflineMapStyle.template(dark: dark))
        return try #require(OfflineMapStyle.json(template: template, pack: pack))
    }
    private func map() throws -> OfflineMapView { try #require(OfflineMapView(styleJSON: try style())) }

    private func scene(course: Double? = nil, line: [Coordinate] = [], pins: [OfflineMapScene.Pin] = []) -> OfflineMapScene {
        var scene = OfflineMapScene()
        scene.rider = .init(at: panaji, course: course)
        scene.line = line
        scene.pins = pins
        scene.animates = false
        return scene
    }

    private func host(_ map: OfflineMapView) throws -> UIWindow {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first), window = UIWindow(windowScene: scene)
        let controller = UIViewController()
        map.view.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        controller.view.addSubview(map.view)
        window.rootViewController = controller
        window.isHidden = false
        map.view.layoutIfNeeded()
        return window
    }

    @Test func aGoodStyleMakesAMapAndABrokenOneDoesNot() throws {
        #expect(try map().layerIDs.contains("water_waterway_label"))
        #expect(OfflineMapView(styleJSON: "{") == nil)
    }

    @Test func aChangeOfStyleIsAnsweredAtOnce() throws {
        let map = try map()
        #expect(map.setStyle(try style(dark: true)))
        #expect(!map.setStyle("{"))
    }

    @Test func mapLibreIsNeverAskedForThePosition() throws {
        let map = try map()
        map.show(scene())
        #expect(!map.usesMapLibreLocation)
    }

    /// Its button opens Safari. The credit beside the map can always be seen.
    @Test func mapLibresOwnButtonGivesWayToTheVisibleCredit() throws { #expect(try !map().showsMapLibresOwnMarks) }

    @Test func theOwnLayersSitUnderTheRoadNames() throws {
        let ids = try map().layerIDs
        let places = try ["ride-route-casing", "ride-route-line", "water_waterway_label", "ride-pins", "ride-rider"].map { name in try #require(ids.firstIndex(of: name), "\(name)") }
        #expect(places == places.sorted() && ids.last == "ride-rider")
    }

    @Test func theOwnLayersComeBackAfterAChangeOfStyle() throws {
        let map = try map()
        map.show(scene(course: 90, line: [panaji, FakeDirections.point(panaji, x: 900, y: 0)], pins: [.init(at: panaji, title: "Tea", symbol: "fork.knife")]))
        #expect(map.setStyle(try style(dark: true)))
        #expect(Set(map.layerIDs).isSuperset(of: ["ride-route-casing", "ride-route-line", "ride-pins", "ride-rider"]) && map.hasRouteShape && map.riderIcon == "rider-arrow" && map.pinCount == 1)
    }

    @Test func aSceneWithALineFillsTheRouteSource() throws {
        let map = try map()
        #expect(!map.hasRouteShape)
        map.show(scene(line: [panaji, FakeDirections.point(panaji, x: 900, y: 0)]))
        #expect(map.hasRouteShape)
        map.show(scene())
        #expect(!map.hasRouteShape, "and an empty one empties it")
        map.show(scene(line: [panaji]))
        #expect(!map.hasRouteShape, "one point is no line")
    }

    @Test func pinsAreDrawnAndTakenAway() throws {
        let map = try map()
        map.show(scene(pins: [.init(at: panaji, title: "Tea", symbol: "fork.knife"), .init(at: panaji, title: "Fuel", symbol: "fuelpump.fill")]))
        #expect(map.pinCount == 2)
        map.show(scene())
        #expect(map.pinCount == 0)
    }

    @Test func aRiderWithACourseIsAnArrowAndWithoutOneADot() throws {
        let map = try map()
        map.show(scene())
        #expect(map.riderIcon == "rider-dot")
        map.show(scene(course: 90))
        #expect(map.riderIcon == "rider-arrow")
        map.show(OfflineMapScene())
        #expect(map.riderIcon == nil)
    }

    @Test func aGestureIsReportedAndAProgrammedMoveIsNot() throws {
        let map = try map()
        var moves = 0
        map.onRiderMovedMap = { moves += 1 }
        map.moved(byGesture: false)
        #expect(moves == 0)
        map.moved(byGesture: true)
        #expect(moves == 1)
    }

    @Test func aSceneShownBeforeTheMapHasASizeWaits() throws {
        let map = try map()
        var shown = scene(course: 0)
        shown.insets = .init(top: 160, left: 8, bottom: 330, right: 8)
        map.show(shown)
        #expect(try #require(map.centre).distance(to: panaji) > 100_000, "a camera means nothing yet")
        let window = try host(map)
        defer { window.isHidden = true }
        #expect(try #require(map.centre).distance(to: panaji) < 50)
        // The follow camera, once there is one.
        let ahead = FakeDirections.point(panaji, x: 0, y: 300)
        shown.pose = .init(centre: ahead, distance: 1_200, pitch: 20, heading: 0)
        map.show(shown)
        #expect(try #require(map.centre).distance(to: ahead) < 50)
        shown.framing = .free
        shown.rider = .init(at: FakeDirections.point(panaji, x: 5_000, y: 0), course: 0)
        map.show(shown)
        #expect(try #require(map.centre).distance(to: ahead) < 50, "the rider moved the map, and it stays")
        shown.insets.bottom += 180
        map.show(shown)
        #expect(try #require(map.centre).distance(to: ahead) < 50, "a panel drag must not reframe a moved map")
        shown.framing = .route
        shown.line = [FakeDirections.point(panaji, x: 8_000, y: 0), FakeDirections.point(panaji, x: 12_000, y: 3_000)]
        map.show(shown)
        #expect(try #require(map.centre).distance(to: FakeDirections.point(panaji, x: 10_000, y: 1_500)) < 3_000, "the whole route")
    }
}
#endif
