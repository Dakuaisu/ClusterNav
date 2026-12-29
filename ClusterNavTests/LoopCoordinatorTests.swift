import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct LoopCoordinatorTests {
    private func candidate(from: Coordinate, to: Coordinate) -> PlannedCandidate {
        let points = [from, to]
        let distance = from.distance(to: to)
        let route = PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: distance / 10)
        return PlannedCandidate(route: route, line: points,
                                option: RouteOption(id: 0, name: "Road", distanceMetres: distance,
                                                    expectedSeconds: distance / 10, hasTolls: false, hasHighways: false))
    }

    @Test func requestsLegsOneAtATimeAndRefinesEachLoopOnlyOnce() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
        let start = Coordinate(latitude: 12.9, longitude: 77.5)!
        loop.start(from: start, distanceMetres: 40_000, direction: .north, preferences: RoutePreferences(),
                   provider: spy, eligible: { true })
        var answered = 0
        while loop.isSearching, answered < 30 {
            #expect(spy.legs.count == answered + 1, "only one request may be outstanding")
            let leg = spy.legs[answered]
            answered += 1
            leg.answer(candidate(from: leg.from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(!loop.isSearching && loop.message == nil && loop.candidates.count == 3)
        #expect(answered == 24, "four legs and at most one refinement for each of three loops")
        for result in loop.candidates {
            #expect(result.points.first == result.points.last)
            #expect(abs(result.rating.distanceMetres / 40_000 - 1) < 0.05)
        }
    }

    @Test func cancellationRejectsLateLegAnswers() {
        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 30_000, direction: .east,
                   preferences: RoutePreferences(), provider: spy, eligible: { true })
        let leg = spy.legs[0]
        loop.cancel()
        leg.answer(candidate(from: leg.from, to: leg.to))
        timers.advance(by: .seconds(60))
        #expect(spy.cancelledLegs == 1 && spy.legs.count == 1 && loop.candidates.isEmpty && !loop.isSearching)
    }

    @Test func nearbyLegEndsProduceOneConsistentClosedGeometry() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), provider: spy, eligible: { true })
        var answered = 0
        while loop.isSearching, answered < 30 {
            let leg = spy.legs[answered]
            answered += 1
            let from = try #require(leg.from.moved(10, towards: 90))
            let to = try #require(leg.to.moved(10, towards: 270))
            leg.answer(candidate(from: from, to: to))
            timers.advance(by: .seconds(3))
        }
        #expect(loop.candidates.count == 3)
        for result in loop.candidates {
            let flattened = result.route.steps.flatMap(\.points).reduce(into: [Coordinate]()) {
                if $0.last != $1 { $0.append($1) }
            }
            #expect(flattened == result.points)
            #expect(flattened.first == flattened.last)
        }
    }

    @Test func aLargeGapBetweenLegsIsNotSavedAsARoad() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), provider: spy, eligible: { true })
        for index in 0..<4 {
            let leg = spy.legs[index]
            let from = index == 1 ? try #require(leg.from.moved(80, towards: 90)) : leg.from
            leg.answer(candidate(from: from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(!loop.isSearching && loop.candidates.isEmpty && loop.message?.contains("complete loop") == true)
    }

    @Test func aFailedRefinementKeepsTheFirstUsableLoop() {
        let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), provider: spy, eligible: { true })
        for index in 0..<4 {
            let leg = spy.legs[index]
            leg.answer(candidate(from: leg.from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        spy.legs[4].answer(nil)
        #expect(!loop.isSearching && loop.candidates.count == 1 && loop.message != nil)
    }

    @Test func failedOrOfflineLegStopsWithoutMoreRequests() {
        for offline in [false, true] {
            let timers = ManualRideTimers(clock: ManualClock()), spy = SpyProvider(), loop = LoopCoordinator(timers: timers)
            var online = true
            loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 30_000, direction: .south,
                       preferences: RoutePreferences(), provider: spy, eligible: { online })
            if offline {
                online = false
                loop.connectionLost()
            } else {
                spy.legs[0].answer(nil)
            }
            timers.advance(by: .seconds(60))
            #expect(!loop.isSearching && loop.message != nil && spy.legs.count == 1)
            #expect(spy.cancelledLegs == (offline ? 1 : 0))
        }
    }
}
