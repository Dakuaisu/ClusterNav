import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RouteSourceTests {
    private let timers = ManualRideTimers(clock: ManualClock())
    private let location = FakeLocation()
    private let directions = FakeDirections()
    private let provider: AppleNavigationProvider
    private let origin = Coordinate(latitude: 12.97, longitude: 77.59)!

    init() {
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                           location: location, directions: directions, legDirections: FakeDirections())
    }

    private func candidate(_ source: RouteSource?) -> PlannedCandidate {
        var candidate = FakeDirections.route(from: origin)
        candidate.option.source = source
        return candidate
    }

    /// Follows a line that begins `metres` east of the rider.
    private func following(from metres: Double, leadIn: RouteSource? = nil) throws -> RouteOption {
        let line = try #require(RouteLine(points: (0...100).map { FakeDirections.point(origin, x: metres, y: Double($0) * 20) }))
        var request = NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0),
                                             target: FakeDirections.point(origin, x: metres, y: 2_000), title: "Trail", preferences: RoutePreferences(),
                                             reason: .initial, alternatives: false, fix: .initial, fallback: nil)
        request.follow = FollowedRoute(ref: SavedRouteRef(id: UUID()), name: "Trail", line: line)
        var result: Result<PreparedRoute, RouteRequestFailure>?
        location.deliver(origin, clock: timers.clock)
        provider.prepareRoute(request) { result = $0 }
        if directions.isWaiting { directions.answer(.success([candidate(leadIn)])) }
        let prepared = try #require(result).get()
        return try #require(prepared.options.first)
    }

    @Test func anOlderSavedRouteCountsAsApples() throws {
        let old = Data(#"{"id":0,"name":"Ring Road","distanceMetres":900,"expectedSeconds":120,"hasTolls":false,"hasHighways":true}"#.utf8)
        let option = try JSONDecoder().decode(RouteOption.self, from: old)
        var route = candidate(nil)
        route.option = option
        #expect(option.source == nil && route.isAppleDerived && candidate(.apple).isAppleDerived)
        #expect(!candidate(.onDevice).isAppleDerived && !candidate(.ownLine).isAppleDerived)
    }

    @Test func heldRoutesKeepWhereARouteCameFrom() throws {
        let folder = TestStorage.directory(), ride = RideID(), held = HeldRoutes(directory: folder, clock: timers.clock)
        held.setActive(candidate(.onDevice), to: origin, ride: ride)
        held.save()
        held.settle()
        let again = HeldRoutes(directory: folder, clock: timers.clock)
        #expect(again.active(to: origin, ride: ride)?.option.source == .onDevice)
    }

    @Test func aLineOfTheRidersOwnIsNotApples() throws {
        #expect(try following(from: 0).source == .ownLine)
    }

    @Test func aLeadInFromAppleMakesTheWholeCandidateApples() throws {
        #expect(try following(from: 3_000, leadIn: nil).source == .apple)
        #expect(try following(from: 3_000, leadIn: .onDevice).source == .onDevice)
    }

    @Test func thePreviewSaysWhenARouteWasFoundOnThePhone() {
        let h = RideHarness()
        #expect(h.model.selectedRouteLabel == "Spy route")
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        var options = h.spy.options
        options[1].source = .onDevice
        h.spy.pendingRoute?(.success(options))
        #expect(h.model.selectedRouteLabel == "Spy route")
        h.model.selectRoute(options[1].id)
        #expect(h.model.selectedRouteLabel == AppModel.onDeviceRouteLabel && AppModel.onDeviceRouteLabel.contains("No live traffic"))
    }
}
