import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct LoopFlowTests {
    private let list = URL(string: "https://packs.example.org/v1/catalog.json")!

    private func answer(_ leg: (from: Coordinate, to: Coordinate, answer: @MainActor (PlannedCandidate?) -> Void)) {
        let points = [leg.from, leg.to], distance = leg.from.distance(to: leg.to)
        let route = PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: distance / 10)
        leg.answer(PlannedCandidate(route: route, line: points,
                                    option: RouteOption(id: 0, name: "Road", distanceMetres: distance,
                                                        expectedSeconds: distance / 10, hasTolls: false, hasHighways: false, source: .onDevice)))
    }

    @Test func chosenLoopIsSavedThenUsesTheExistingSavedRouteFlow() throws {
        let h = RideHarness(), legs = LoopLegs()
        h.model.packs.catalogueAddress = list
        h.model.loopDirections = { _ in legs }
        let sample = LocationSample(coordinate: h.spy.origin, horizontalAccuracy: 5, timestamp: h.clock.wallNow)
        h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.model.findRoundTrips(kilometres: 40, direction: .north)
        var answered = 0
        while h.model.loop.isSearching, answered < 30 {
            let leg = legs.legs[answered]
            answered += 1
            answer(leg)
            h.timers.advance(by: .seconds(3))
        }
        let choice = try #require(h.model.loop.candidates.first)
        #expect(h.model.rideRoundTrip(choice.id, keep: false))
        let stored = try #require(h.model.routes.routes.first)
        #expect(stored.generated == true && h.spy.requests.last?.follow?.ref.id == stored.id)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.shareableItinerary == nil)
        #expect(h.model.routeFile(stored.id, withoutEnds: false) != nil)
    }

    @Test func roundTripsRequireLiveUnmeteredChoosingAFreshFixAndAnOfflineMap() {
        let h = RideHarness()
        #expect(!h.model.canOfferRoundTrip, "a build without offline maps can't find any")
        h.model.packs.catalogueAddress = list
        #expect(h.model.canOfferRoundTrip)
        h.model.findRoundTrips(kilometres: 40, direction: .north)
        #expect(h.spy.legs.isEmpty && h.model.loop.message?.contains("GPS") == true)
        let sample = LocationSample(coordinate: h.spy.origin, horizontalAccuracy: 5, timestamp: h.clock.wallNow)
        h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.model.findRoundTrips(kilometres: 40, direction: .north)
        #expect(h.spy.legs.isEmpty && !h.model.loop.isSearching && h.model.loop.message?.contains("offline map") == true)
        h.model.setSimulationMode(true)
        #expect(!h.model.canOfferRoundTrip)
        h.model.setSimulationMode(false)
        h.model.propose(h.office, label: "Office")
        #expect(!h.model.canOfferRoundTrip)

        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider()
        let metered = AppModel(configuration: AppConfiguration(navigationProvider: .google, googleAPIKey: "test",
                                                                 liveNavigationAuthorized: true, provenStatusProfile: nil),
                               defaults: UserDefaults(suiteName: "LoopMetered-\(UUID())")!, provider: spy,
                               dependencies: .virtual(timers))
        metered.packs.catalogueAddress = list
        #expect(!metered.canOfferRoundTrip)
    }

    @Test func roundTripsRejectInvalidOldAndFutureFixes() {
        let h = RideHarness()
        h.model.packs.catalogueAddress = list
        var lookups = 0
        h.model.loopDirections = { _ in lookups += 1; return nil }
        for (offset, accuracy) in [(-5_000, 10.0), (1, 10.0), (0, -1.0), (0, 50.1)] {
            let sample = LocationSample(coordinate: h.spy.origin, horizontalAccuracy: accuracy, timestamp: h.clock.wallNow)
            h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: h.clock.now + .milliseconds(offset),
                                        expiresAt: h.clock.now + .seconds(10))
            h.model.findRoundTrips(kilometres: 40, direction: .north)
            #expect(h.model.loop.message?.contains("GPS") == true)
        }
        #expect(lookups == 0)
    }
}
