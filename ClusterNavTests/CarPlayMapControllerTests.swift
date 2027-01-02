import Foundation
import MapKit
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CarPlayMapControllerTests {
    @Test func previewLeavesTheCoveredSideOfTheMapClear() {
        let controller = CarPlayMapController()
        controller.loadViewIfNeeded()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 800, height: 480))
        window.rootViewController = controller
        window.isHidden = false
        defer { window.isHidden = true }
        controller.additionalSafeAreaInsets.left = 300
        controller.view.layoutIfNeeded()
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 12.98, longitude: 77.75)!
        controller.show(.init(line: [start, end], fix: nil, metresToTurn: nil, markers: [], meeting: nil, isPreview: true))
        let point = controller.map.convert(CLLocationCoordinate2D(latitude: start.latitude, longitude: start.longitude), toPointTo: controller.map)
        #expect(point.x > 300)
    }

    @Test func followingKeepsTheRidersZoomOnTheNextFix() {
        let controller = CarPlayMapController()
        controller.loadViewIfNeeded()
        controller.map.frame = CGRect(x: 0, y: 0, width: 800, height: 480)
        func show(_ latitude: Double) {
            let point = Coordinate(latitude: latitude, longitude: 77.59)!
            let fix = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: Date(), speed: 12, course: 0)
            controller.show(.init(line: [], fix: fix, metresToTurn: 500, markers: [], meeting: nil))
        }
        show(12.97)
        controller.zoom(by: 1.6)
        let zoomed = controller.map.camera.centerCoordinateDistance
        show(13.01)
        #expect(abs(controller.map.camera.centerCoordinateDistance - zoomed) < zoomed * 0.1)
        #expect(abs(controller.map.centerCoordinate.latitude - 13.01) < 0.01)
    }

    @Test func aRoutePreviewIsFramedEvenWithoutACurrentFix() {
        let controller = CarPlayMapController()
        controller.loadViewIfNeeded()
        controller.map.frame = CGRect(x: 0, y: 0, width: 800, height: 480)
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 13.05, longitude: 77.70)!
        controller.show(.init(line: [start, end], fix: nil, metresToTurn: nil, markers: [], meeting: nil, isPreview: true))
        let center = controller.map.centerCoordinate
        #expect(abs(center.latitude - 13.01) < 0.05 && abs(center.longitude - 77.645) < 0.06)
    }

    @Test func startingGuidanceResumesFollowingAfterAFramedPreview() {
        let controller = CarPlayMapController()
        controller.loadViewIfNeeded()
        controller.map.frame = CGRect(x: 0, y: 0, width: 800, height: 480)
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 13.05, longitude: 77.70)!
        let fix = LocationSample(coordinate: start, horizontalAccuracy: 5, timestamp: Date(), speed: 12, course: 0)
        controller.show(.init(line: [start, end], fix: fix, metresToTurn: 500, markers: [], meeting: nil, isPreview: true))
        controller.show(.init(line: [start, end], fix: fix, metresToTurn: 500, markers: [], meeting: nil))
        let center = controller.map.centerCoordinate
        #expect(abs(center.latitude - start.latitude) < 0.01 && abs(center.longitude - start.longitude) < 0.01)
    }

    @Test func theCarMapOwnsItsRouteAndClearsExpiredPositionAndGroup() {
        let h = RideHarness()
        let controller = CarPlayMapController()
        controller.loadViewIfNeeded()
        let start = h.spy.origin
        let end = h.office
        let fix = LocationSample(coordinate: start, horizontalAccuracy: 5, timestamp: h.clock.wallNow, speed: 12, course: 0)
        let marker = GroupMarker(id: UUID(), name: "Ravi", detail: "Behind", slot: 0,
                                 coordinate: end, course: nil, stale: false)

        controller.show(.init(line: [start, end], fix: fix, metresToTurn: 500, markers: [marker], meeting: nil))
        #expect(controller.map !== h.spy.mapHostView && !controller.map.isUserInteractionEnabled)
        #expect(!controller.map.showsUserLocation && controller.map.overlays.count == 1)
        #expect(controller.map.annotations.count == 2)
        controller.show(.init(line: [], fix: nil, metresToTurn: nil, markers: [], meeting: nil))
        #expect(controller.map.overlays.isEmpty && controller.map.annotations.isEmpty)
    }
}
