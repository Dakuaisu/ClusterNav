import Foundation
import MapKit
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct FollowCameraMapTests {
    let timers = ManualRideTimers(clock: ManualClock())
    let location = FakeLocation()
    let start = Coordinate(latitude: 12.97, longitude: 77.59)!
    let provider: AppleNavigationProvider
    var map: MKMapView { provider.mapHostView as! MKMapView }

    init() {
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                           location: location, directions: FakeDirections(), legDirections: FakeDirections(), checkDirections: FakeDirections())
        map.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        provider.setMapInsets(UIEdgeInsets(top: 160, left: 8, bottom: 330, right: 8))
        provider.setFollowAnimations(false)
        provider.setMapVisible(true)
    }

    /// Rides in one direction and returns where the rider is.
    @discardableResult
    func ride(_ kmh: Double, course: Double, seconds: Int = 40, from: Coordinate? = nil) -> Coordinate {
        var here = from ?? start
        for _ in 0..<seconds {
            timers.advance(by: .seconds(1))
            here = here.moved(kmh / 3.6, towards: course)!
            location.deliver(here, speed: kmh / 3.6, course: course, clock: timers.clock)
        }
        return here
    }

    func point(_ place: Coordinate) -> CGPoint {
        map.convert(CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude), toPointTo: map)
    }

    @Test(arguments: [(20.0, 0.0), (60, 90), (100, 215)]) func theRiderStaysInViewWithTheRoadAheadAbove(_ kmh: Double, _ course: Double) throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.startRoaming()
        let here = ride(kmh, course: course)
        let me = point(here), ahead = point(here.moved(100, towards: course)!)
        #expect(me.x > 150 && me.x < 243 && me.y > 300 && me.y < 852 - 330, "\(me)")
        #expect(ahead.y < me.y - 15 && abs(ahead.x - me.x) < 12, "\(ahead) above \(me)")
    }

    @Test func movingTheMapStopsItAndRecentringStartsItAgain() throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.startRoaming()
        let here = ride(40, course: 0)
        provider.showGroup([GroupMarker(id: UUID(), name: "Asha", detail: "", slot: 0, coordinate: start.moved(9_000, towards: 90)!, course: nil, stale: false)], meeting: nil)
        provider.showWholeGroup()
        let far = map.camera.centerCoordinateDistance
        let there = ride(40, course: 0, seconds: 5, from: here)
        #expect(map.camera.centerCoordinateDistance > 5_000 && far > 5_000, "the group stays in view")
        provider.recenter()
        #expect(abs(point(there).x - 196) < 40 && map.camera.centerCoordinateDistance < 2_000)
        provider.stop()
        #expect(map.camera.pitch == 0)
    }

    /// MapKit stops following by itself when the panels change size as a ride starts.
    @Test(arguments: [true, false]) func aSlowRiderIsFollowedAgainUnlessTheMapWasMoved(_ zooms: Bool) throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.setZoomsWithSpeed(zooms)
        provider.startRoaming()
        map.setUserTrackingMode(.none, animated: false)
        let here = ride(5, course: 0, seconds: 1)
        #expect(map.userTrackingMode != .none)
        let friend = GroupMarker(id: UUID(), name: "Asha", detail: "", slot: 0, coordinate: start.moved(9_000, towards: 90)!, course: nil, stale: false)
        provider.showGroup([friend], meeting: nil)
        provider.focusOnRider(friend.id)
        ride(5, course: 0, seconds: 2, from: here)
        #expect(map.userTrackingMode == .none, "the rider is looking at a friend")
    }

    @Test func turnedOffItLeavesTheZoomAlone() throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.setZoomsWithSpeed(false)
        provider.startRoaming()
        let before = map.camera.centerCoordinateDistance
        ride(90, course: 0)
        #expect(map.camera.centerCoordinateDistance == before)
    }

    @Test func aHandlebarZoomMovesTheMapAndLastsUntilTheRideEnds() throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.startRoaming()
        var here = ride(60, course: 0)
        let before = map.camera.centerCoordinateDistance
        #expect(provider.zoomMap(by: -1))
        #expect(abs(map.camera.centerCoordinateDistance / before - 2.0 / 3) < 0.07, "at once: \(map.camera.centerCoordinateDistance) after \(before)")
        here = ride(60, course: 0, seconds: 20, from: here)
        #expect(abs(map.camera.centerCoordinateDistance / before - 2.0 / 3) < 0.07, "the speed doesn't take it back")
        #expect(provider.zoomMap(by: -1) && provider.zoomMap(by: -1), "at the limit it stays, and that is no failure")
        #expect(abs(map.camera.centerCoordinateDistance / before - 4.0 / 9) < 0.05)
        provider.stop()
        provider.startRoaming()
        ride(60, course: 0, from: here)
        #expect(abs(map.camera.centerCoordinateDistance / before - 1) < 0.07, "a new ride starts without it")
    }

    /// The rider was looking at something else; a press on the handlebar means the road again.
    @Test func aHandlebarZoomBringsTheMapBackToTheRider() throws {
        let window = try host()
        defer { window.isHidden = true }
        provider.startRoaming()
        let here = ride(40, course: 0)
        provider.showGroup([GroupMarker(id: UUID(), name: "Asha", detail: "", slot: 0, coordinate: start.moved(9_000, towards: 90)!, course: nil, stale: false)], meeting: nil)
        provider.showWholeGroup()
        #expect(provider.zoomMap(by: 1) && abs(point(here).x - 196) < 40 && map.camera.centerCoordinateDistance < 2_500)
    }

    @Test func zoomIsRefusedWithoutARideOrWithTheRidersOwnZoom() throws {
        let window = try host()
        defer { window.isHidden = true }
        #expect(!provider.zoomMap(by: -1), "no ride")
        provider.startRoaming()
        ride(60, course: 0)
        provider.setMapVisible(false)
        #expect(!provider.zoomMap(by: -1), "nobody sees the map")
        provider.setMapVisible(true)
        provider.setZoomsWithSpeed(false)
        let before = map.camera.centerCoordinateDistance
        #expect(!provider.zoomMap(by: -1) && map.camera.centerCoordinateDistance == before, "the rider zooms by hand")
    }

    private func host() throws -> UIWindow {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let controller = UIViewController()
        controller.view.addSubview(map)
        window.rootViewController = controller
        window.isHidden = false
        return window
    }
}
