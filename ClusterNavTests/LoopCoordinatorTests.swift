import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
final class LoopLegs: DirectionsClient {
    private(set) var legs: [(from: Coordinate, to: Coordinate, answer: @MainActor (PlannedCandidate?) -> Void)] = []
    private(set) var cancels = 0
    func calculate(_ query: DirectionsQuery, completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        legs.append((query.origin, query.destination, { completion($0.map { .success([$0]) } ?? .failure(.noRoute)) }))
    }
    func cancel() { cancels += 1 }
}

@MainActor
struct LoopCoordinatorTests {
    private func candidate(from: Coordinate, to: Coordinate) -> PlannedCandidate {
        let points = [from, to]
        let distance = from.distance(to: to)
        let route = PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: distance / 10)
        return PlannedCandidate(route: route, line: points,
                                option: RouteOption(id: 0, name: "Road", distanceMetres: distance,
                                                    expectedSeconds: distance / 10, hasTolls: false, hasHighways: false, source: .onDevice))
    }

    @Test func requestsLegsOneAtATimeAndRefinesEachLoopOnlyOnce() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        let start = Coordinate(latitude: 12.9, longitude: 77.5)!
        loop.start(from: start, distanceMetres: 40_000, direction: .north, preferences: RoutePreferences(),
                   directions: spy, eligible: { true })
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
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 30_000, direction: .east,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        let leg = spy.legs[0]
        loop.cancel()
        leg.answer(candidate(from: leg.from, to: leg.to))
        timers.advance(by: .seconds(60))
        #expect(spy.cancels == 1 && spy.legs.count == 1 && loop.candidates.isEmpty && !loop.isSearching)
    }

    @Test func nearbyLegEndsProduceOneConsistentClosedGeometry() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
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
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        var answered = 0
        while loop.isSearching, answered < 12, spy.legs.indices.contains(answered) {
            let leg = spy.legs[answered]
            let from = answered % 4 == 1 ? try #require(leg.from.moved(80, towards: 90)) : leg.from
            answered += 1
            leg.answer(candidate(from: from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(answered == 12 && loop.completedLegs == 12)
        #expect(!loop.isSearching && loop.candidates.isEmpty && loop.message?.contains("No round trip was found") == true)
    }

    @Test func anInvalidRefinementKeepsItsOriginalAndContinuesOtherRings() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        var answered = 0
        var original: [Coordinate] = []
        while loop.isSearching, answered < 30, spy.legs.indices.contains(answered) {
            let leg = spy.legs[answered]
            if answered < 4 {
                if original.isEmpty { original.append(leg.from) }
                original.append(leg.to)
            }
            let from = answered == 5 ? try #require(leg.from.moved(80, towards: 90)) : leg.from
            answered += 1
            leg.answer(candidate(from: from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(!loop.isSearching && loop.message == nil && answered == 24)
        #expect(Set(loop.candidates.map(\.id)) == Set([0, 1, 2]))
        let first = try #require(loop.candidates.first { $0.id == 0 })
        #expect(first.points == original)
    }

    @Test func mixedValidAndInvalidRingsKeepTheUsableLoopWithoutAnError() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        var answered = 0
        while loop.isSearching, answered < 30, spy.legs.indices.contains(answered) {
            let leg = spy.legs[answered]
            let from = answered == 1 || answered == 13 ? try #require(leg.from.moved(80, towards: 90)) : leg.from
            answered += 1
            leg.answer(candidate(from: from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(!loop.isSearching && answered == 16 && loop.message == nil)
        #expect(loop.candidates.map(\.id) == [1])
        #expect(loop.candidates.first?.points.first == loop.candidates.first?.points.last)
    }

    @Test func aNilLegGoesOnWithTheNextRing() throws {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        for index in 0..<4 {
            let leg = spy.legs[index]
            let from = index == 1 ? try #require(leg.from.moved(80, towards: 90)) : leg.from
            leg.answer(candidate(from: from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        #expect(loop.isSearching && spy.legs.count == 5)
        if spy.legs.indices.contains(4) { spy.legs[4].answer(nil) }
        timers.advance(by: .seconds(60))
        #expect(loop.isSearching && spy.legs.count == 6)
    }

    @Test func aFailedRefinementKeepsTheFirstUsableLoop() {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 40_000, direction: .north,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        for index in 0..<4 {
            let leg = spy.legs[index]
            leg.answer(candidate(from: leg.from, to: leg.to))
            timers.advance(by: .seconds(3))
        }
        spy.legs[4].answer(nil)
        timers.advance(by: .seconds(60))
        #expect(loop.isSearching && loop.candidates.map(\.id) == [0] && spy.legs.count == 6)
    }

    @Test func whenNoRingHasARoadItSaysSo() {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 30_000, direction: .south,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        for ring in 0..<3 {
            spy.legs[ring].answer(nil)
            timers.advance(by: .seconds(60))
        }
        #expect(!loop.isSearching && loop.message?.contains("maps on this phone") == true && spy.legs.count == 3)
    }

    /// They may not be kept, exported or drawn on another map.
    @Test func applesRoadsNeverMakeARoundTrip() {
        let timers = ManualRideTimers(clock: ManualClock()), spy = LoopLegs(), loop = LoopCoordinator(timers: timers)
        loop.start(from: Coordinate(latitude: 12.9, longitude: 77.5)!, distanceMetres: 30_000, direction: .south,
                   preferences: RoutePreferences(), directions: spy, eligible: { true })
        var leg = candidate(from: spy.legs[0].from, to: spy.legs[0].to)
        leg.option.source = .apple
        spy.legs[0].answer(leg)
        timers.advance(by: .seconds(60))
        #expect(loop.completedLegs == 0 && spy.legs.count == 2 && loop.candidates.isEmpty)
    }
}
