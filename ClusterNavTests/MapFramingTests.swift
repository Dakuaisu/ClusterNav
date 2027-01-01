import Foundation
import MapKit
import RideCore
import Testing
import UIKit
@testable import ClusterNav

/// What the map shows when nobody moves it by hand.
@MainActor
struct MapFramingTests {
    let timers = ManualRideTimers(clock: ManualClock())
    let location = FakeLocation(), directions = FakeDirections(), more = FakeDirections()
    let start = Coordinate(latitude: 12.97, longitude: 77.59)!
    let provider: AppleNavigationProvider
    var map: MKMapView { provider.mapHostView as! MKMapView }

    init() {
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                           location: location, directions: directions, legDirections: FakeDirections(), checkDirections: more)
        map.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        provider.setMapInsets(UIEdgeInsets(top: 100, left: 8, bottom: 300, right: 8))
        provider.setFollowAnimations(false)
        provider.setMapVisible(true)
    }

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(start, x: x, y: y) }

    private func isInView(_ place: Coordinate) -> Bool {
        map.visibleMapRect.contains(MKMapPoint(CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude)))
    }

    private let friend = UUID()

    private func show(_ place: Coordinate) {
        provider.showGroup([GroupMarker(id: friend, name: "Ravi", detail: "", slot: 0, coordinate: place, course: nil, stale: false)], meeting: nil)
    }

    private func planned(_ points: [Coordinate], twistiness: Double, seconds: Double) -> PlannedCandidate {
        PlannedCandidate(route: PlannedRoute(steps: zip(points, points.dropFirst()).map { PlannedStep(points: [$0, $1], instructions: "Turn right") },
                                             expectedTravelSeconds: seconds), line: points,
                         option: RouteOption(id: 0, name: "", distanceMetres: 5_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false,
                                             twistiness: twistiness))
    }

    @Test func aTwistierRouteFoundLaterComesIntoView() throws {
        location.deliver(start, clock: timers.clock)
        var handle: PreparedRouteHandle?
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0), target: at(0, 2_000),
                                                     title: "", preferences: RoutePreferences(), reason: .initial, alternatives: true, fix: .initial)) {
            handle = try? $0.get().handle
        }
        directions.answer(.success([planned([start, at(0, 2_000)], twistiness: 20, seconds: 300)]))
        let route = try #require(handle)
        #expect(isInView(at(0, 1_900)) && !isInView(at(6_000, 1_000)))
        provider.findTwistierRoute(route) { _ in }
        more.answer(.success([planned([start, at(6_000, 1_000), at(0, 2_000)], twistiness: 300, seconds: 400)]))
        #expect(provider.previewPrepared(route, option: 1))
        #expect(isInView(at(5_900, 1_000)))
    }

    /// Cockpit covers the map, but its list of friends doesn't.
    @Test func aFriendPickedWhileTheMapIsHiddenIsWhatItShowsAfterwards() {
        provider.setZoomsWithSpeed(false)
        provider.startRoaming()
        #expect(map.userTrackingMode != .none)
        provider.setMapVisible(false)
        show(at(9_000, 0))
        provider.focusOnRider(friend)
        provider.setMapVisible(true)
        #expect(map.userTrackingMode == .none && isInView(at(9_000, 0)))
    }

    @Test func aTallPanelDoesNotZoomTheRouteOut() throws {
        location.deliver(start, clock: timers.clock)
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0), target: at(0, 2_000),
                                                     title: "", preferences: RoutePreferences(), reason: .initial, alternatives: true, fix: .initial)) { _ in }
        directions.answer(.success([planned([start, at(0, 2_000)], twistiness: 20, seconds: 300)]))
        let framed = map.visibleMapRect.height
        #expect(isInView(at(0, 1_900)))
        provider.setMapInsets(UIEdgeInsets(top: 100, left: 8, bottom: 660, right: 8))
        #expect(map.visibleMapRect.height < framed * 1.1)
        provider.setMapInsets(UIEdgeInsets(top: 100, left: 8, bottom: 300, right: 8))
        #expect(isInView(at(0, 1_900)))
    }

    @Test func panelInsetsDoNotReframeAMapTheRiderMoved() throws {
        location.deliver(start, clock: timers.clock)
        var handle: PreparedRouteHandle?
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0), target: at(0, 2_000),
                                                     title: "", preferences: RoutePreferences(), reason: .initial, alternatives: true, fix: .initial)) {
            handle = try? $0.get().handle
        }
        directions.answer(.success([planned([start, at(0, 2_000)], twistiness: 20, seconds: 300)]))
        #expect(provider.previewPrepared(try #require(handle), option: 0))
        provider.mapMovedByRider()
        let moved = at(8_000, 8_000)
        map.setCenter(CLLocationCoordinate2D(latitude: moved.latitude, longitude: moved.longitude), animated: false)
        let before = map.centerCoordinate
        RideMap.setInsets(UIEdgeInsets(top: 100, left: 8, bottom: 500, right: 8), provider: provider, preserveCamera: true)
        #expect(abs(map.centerCoordinate.latitude - before.latitude) < 0.00001)
        #expect(abs(map.centerCoordinate.longitude - before.longitude) < 0.00001)
    }

    @Test func theGroupIsFollowedOnlyWhileTheMapIsSeen() {
        location.deliver(start, clock: timers.clock)
        show(at(3_000, 0))
        provider.showWholeGroup()
        #expect(isInView(at(3_000, 0)) && isInView(start))
        provider.setMapVisible(false)
        show(at(40_000, 0))
        #expect(!isInView(at(40_000, 0)), "work for nobody")
        provider.setMapVisible(true)
        #expect(isInView(at(40_000, 0)))
    }

    @Test func whereTheRiderWasLongAgoIsNotPartOfTheGroup() {
        location.deliver(start, clock: timers.clock)
        timers.advance(by: .seconds(600))
        show(at(50_000, 0))
        provider.showWholeGroup()
        #expect(isInView(at(50_000, 0)) && !isInView(start))
        location.deliver(at(49_000, 0), clock: timers.clock)
        show(at(50_000, 10))
        #expect(isInView(at(49_000, 0)))
    }
}
