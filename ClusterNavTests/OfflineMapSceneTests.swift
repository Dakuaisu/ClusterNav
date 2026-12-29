import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct OfflineMapSceneTests {
    private let timers = ManualRideTimers(clock: ManualClock())
    private let location = FakeLocation()
    private let directions = FakeDirections()
    private let provider: AppleNavigationProvider
    private let origin = Coordinate(latitude: 12.97, longitude: 77.59)!

    init() {
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!, location: location, directions: directions,
                                           legDirections: FakeDirections(), checkDirections: FakeDirections())
    }

    private var scene: OfflineMapScene { provider.offlineScene }
    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(origin, x: x, y: y) }

    private func candidate(_ source: RouteSource?) -> PlannedCandidate {
        var candidate = FakeDirections.route(from: origin)
        candidate.option.source = source
        return candidate
    }

    /// Prepares a route, shows it, and says what is needed to start it.
    private func preview(_ found: PlannedCandidate, follow: FollowedRoute? = nil) throws -> PreparedRoute {
        var request = NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0), target: at(-400, 500), title: "Office",
                                             preferences: RoutePreferences(), reason: .initial, alternatives: true, fix: .initial)
        request.follow = follow
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(origin, clock: timers.clock)
        provider.prepareRoute(request) { result = $0 }
        directions.answer(.success([found]))
        let route = try #require(result).get()
        #expect(provider.previewPrepared(route.handle, option: route.options[0].id))
        return route
    }

    private func start(_ route: PreparedRoute) {
        #expect(provider.commitPreparedRoute(route.handle, option: route.options[0].id))
        provider.startGuidance()
    }

    @discardableResult
    private func ride(_ kmh: Double, course: Double, seconds: Int = 40, from: Coordinate? = nil) -> Coordinate {
        var here = from ?? origin
        for _ in 0..<seconds {
            timers.advance(by: .seconds(1))
            here = here.moved(kmh / 3.6, towards: course)!
            location.deliver(here, speed: kmh / 3.6, course: course, clock: timers.clock)
        }
        return here
    }

    /// Apple's terms: its routes are for its own map.
    @Test(arguments: [RouteSource.apple, nil]) func anAppleRouteIsNeverInTheScene(_ source: RouteSource?) throws {
        let route = try preview(candidate(source))
        #expect(scene.line.isEmpty && scene.lineWithheld && scene.framing == .route)
        start(route)
        #expect(scene.line.isEmpty && scene.lineWithheld && scene.framing == .rider)
    }

    @Test func aRouteFromThePhonesOwnRouterIsDrawn() throws {
        let found = candidate(.onDevice), route = try preview(found)
        #expect(scene.line == found.line && !scene.lineWithheld)
        start(route)
        #expect(scene.line == found.line && !scene.lineWithheld)
    }

    @Test func ofASavedRouteOnlyTheRidersLineIsDrawn() throws {
        let line = try #require(RouteLine(points: (0...100).map { at(3_000, Double($0) * 20) }))
        let pins = [RouteWaypoint(at: at(3_000, 400), name: "Tea", kind: .food, alongMetres: 400), RouteWaypoint(at: at(3_000, 900), name: "", kind: .fuel, alongMetres: 900)]
        let follow = FollowedRoute(ref: SavedRouteRef(id: UUID()), name: "Trail", line: line, waypoints: pins)
        let route = try preview(candidate(.apple), follow: follow)
        #expect(scene.line == line.points && !scene.lineWithheld, "without Apple's way to it")
        #expect(scene.pins == [.init(at: pins[0].at, title: "Tea", symbol: pins[0].symbol), .init(at: pins[1].at, title: pins[1].title, symbol: pins[1].symbol)] && !scene.pins[1].title.isEmpty)
        start(route)
        #expect(scene.line == line.points && scene.pins.count == 2)
        provider.stop()
        #expect(scene.pins.isEmpty)
    }

    @Test func theRiderKeepsTheLastCourseAtSpeed() {
        location.deliver(origin, clock: timers.clock)
        #expect(scene.rider == .init(at: origin, course: nil))
        let here = ride(40, course: 90, seconds: 3)
        #expect(scene.rider == .init(at: here, course: 90))
        timers.advance(by: .seconds(1))
        location.deliver(here, speed: 0, course: 10, clock: timers.clock)
        #expect(scene.rider == .init(at: here, course: 90), "standing still, a course means nothing")
    }

    /// Tapping a favourite after standing still for a while.
    @Test func thePreviewKeepsTheLastPlaceWhenThePositionHasGoneStale() throws {
        _ = try preview(candidate(.onDevice))
        timers.advance(by: .seconds(20))
        provider.setFollowAnimations(false)
        #expect(scene.rider == nil && scene.place == origin && !scene.line.isEmpty)
    }

    @Test func whileRidingTheSceneCarriesTheFollowCamera() throws {
        provider.startRoaming()
        let here = ride(40, course: 90)
        let pose = try #require(scene.pose)
        #expect(scene.framing == .rider && (700...2_520).contains(pose.distance) && pose.heading == 90 && pose.pitch >= 0)
        #expect(here.distance(to: pose.centre) > 20 && abs(here.bearing(to: pose.centre) - 90) < 1, "the road ahead is above the rider")
        provider.mapMovedByRider()
        #expect(scene.framing == .free && scene.pose == nil)
        ride(40, course: 90, seconds: 3, from: here)
        #expect(scene.framing == .free, "until they re-centre it")
        provider.recenterOfflineMap()
        #expect(scene.framing == .rider && scene.pose != nil)
        provider.setZoomsWithSpeed(false)
        #expect(scene.framing == .rider && scene.pose == nil)
    }

    /// A handlebar remote zooms whichever map is on screen.
    @Test func aHandlebarZoomReachesTheOfflineMap() throws {
        provider.startRoaming()
        ride(40, course: 0)
        let before = try #require(scene.pose).distance
        #expect(!provider.zoomMap(by: 1), "no map is on screen")
        provider.setOfflineMapVisible(true)
        #expect(provider.zoomMap(by: 1))
        let after = try #require(scene.pose).distance
        #expect(abs(after / before - 1.5) < 0.01)
    }

    @Test func theSceneCarriesTheSpaceThePanelsCover() {
        provider.setMapInsets(UIEdgeInsets(top: 160, left: 8, bottom: 330, right: 9))
        #expect(scene.insets == .init(top: 160, left: 8, bottom: 330, right: 9))
        provider.setFollowAnimations(false)
        #expect(!scene.animates)
    }

    @Test func nothingIsPublishedWhenNothingChanged() {
        var published = 0
        provider.onOfflineSceneChange = { _ in published += 1 }
        let insets = UIEdgeInsets(top: 100, left: 0, bottom: 0, right: 0)
        provider.setMapInsets(insets)
        provider.setMapInsets(insets)
        provider.recenterOfflineMap()
        #expect(published == 1)
    }

    @Test func stoppingEmptiesTheScene() throws {
        start(try preview(candidate(.onDevice)))
        ride(40, course: 0, seconds: 5)
        #expect(!scene.line.isEmpty && scene.pose != nil)
        provider.stop()
        #expect(scene.line.isEmpty && !scene.lineWithheld && scene.pose == nil && scene.rider?.course == nil)
    }

    /// Friends aren't drawn on the offline map.
    @Test func aMapOutOfSightDoesNotFrameFriends() {
        provider.startRoaming()
        ride(40, course: 0, seconds: 5)
        let friend = GroupMarker(id: UUID(), name: "Asha", detail: "", slot: 0, coordinate: at(9_000, 0), course: nil, stale: false)
        provider.showGroup([friend], meeting: nil)
        provider.setOfflineMapVisible(true)
        provider.showWholeGroup()
        provider.focusOnRider(friend.id)
        #expect(scene.framing == .rider && scene.pose != nil)
    }

    @Test func thePhonesPositionRunsUnderTheOfflineMapToo() {
        provider.setMapVisible(true)
        #expect(location.isRunning)
        provider.setOfflineMapVisible(true)
        provider.setMapVisible(false)
        #expect(location.isRunning, "Apple's map went when the other came")
        provider.setMapVisible(true)
        provider.setOfflineMapVisible(false)
        #expect(location.isRunning, "and the other way round")
        provider.setMapVisible(false)
        #expect(!location.isRunning)
    }
}
