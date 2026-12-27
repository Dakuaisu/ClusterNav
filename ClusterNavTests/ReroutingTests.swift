import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// The app model with the real provider: which of Apple's answers is ridden after leaving the route.
@MainActor
struct ReroutingTests {
    let r = AppReplayRunner()

    func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(r.origin, x: x, y: y) }

    func planned(_ points: [Coordinate], _ seconds: Double, id: Int = 0, _ instructions: String = "Turn right") -> PlannedCandidate {
        PlannedCandidate(route: PlannedRoute(steps: zip(points, points.dropFirst()).map { PlannedStep(points: [$0, $1], instructions: instructions) },
                                             expectedTravelSeconds: seconds), line: points,
                         option: RouteOption(id: id, name: "", distanceMetres: 5_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false))
    }

    func ride(_ points: [Coordinate], seconds: Double = 900) {
        _ = r.run([.fix(x: 0, y: 0, speed: 10), .confirm])
        r.directions.answer(.success([planned(points, seconds)]))
        _ = r.run([.start, .advance(milliseconds: 3_000)])
    }

    @Test(arguments: [(10.0, true), (3.0, false)]) func atSpeedTheRiderIsNotTurnedRound(_ speed: Double, _ goesOn: Bool) {
        ride([at(0, 0), at(0, 500), at(-2_000, 500)])
        r.location.deliver(at(0, 700), speed: speed, course: 0, clock: r.timers.clock)
        r.model.requestReroute(.manual)
        #expect(r.directions.queries.last?.alternatives == goesOn)
        r.directions.answer(.success([planned([at(0, 700), at(0, 500), at(-2_000, 500)], 300),
                                      planned([at(0, 700), at(0, 1_500), at(-2_000, 1_500), at(-2_000, 500)], 380, id: 1)]))
        r.timers.advance(by: .seconds(1))
        r.location.deliver(at(0, 710), speed: speed, course: 0, clock: r.timers.clock)
        let length = r.provider.riddenLine?.line.length ?? 0
        #expect((length > 3_000) == goesOn, "\(length)")
    }

    // MARK: Blocked roads

    private func onto(_ points: [Coordinate]) -> Bool {
        r.provider.riddenLine?.line.points.contains { point in points.contains { $0.distance(to: point) < 1 } } ?? false
    }

    /// Apple begins a route on the nearest road it knows, which can be out of reach.
    @Test func roadsThatAreNotOnTheMapDoNotMakeItAskAllTheTime() {
        let r = AppReplayRunner()
        _ = r.run([.fix(x: 0, y: 0), .confirm, .routeOK, .start])
        r.speech.finish()
        let before = r.directions.queries.count
        for second in 1...60 {
            let y = Double(second) * 10
            _ = r.run([.advance(milliseconds: 1_000), .fix(x: 200, y: y, speed: 10)])
            if r.directions.isWaiting { _ = r.run([.routeFrom(x: 100, y: y)]) }
            r.speech.finish()
            #expect(second < 3 || r.model.guidance?.state == .rerouting, "\(second) s")
        }
        #expect(r.directions.queries.count - before == 4)
        #expect(r.speech.texts.filter { $0 == "Rerouting." }.count == 1)
    }

    /// Looking for a way round a blocked road takes several of Apple's answers, together longer than the
    /// pause between two requests.
    @Test func aSlowSearchDoesNotPutOffTheNextOne() {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        r.directions.answer(.success([planned([at(0, 100), at(900, 100), at(900, 9_000), at(0, 9_000)], 900)]))
        func wait(_ seconds: Int) {
            for _ in 0..<seconds { _ = r.run([.advance(milliseconds: 1_000), .fix(x: -400, y: 100, speed: 5)]) }
        }
        for _ in 0..<20 where !r.directions.isWaiting { wait(1) }
        let asked = r.directions.queries.count
        wait(9)
        r.directions.answer(.success([planned([at(-200, 100), at(0, 100), at(0, 9_000)], 500)]))
        wait(9)
        #expect(r.directions.queries.count == asked + 1, "still the same search")
        var answers = 0
        while r.model.guidance?.generation != RouteGeneration(2), answers < 9 {
            let query = r.directions.queries.last!
            r.directions.answer(.success([planned([at(-200, 100), at(-900, 3_000), query.destination], 600)]))
            answers += 1
        }
        #expect(r.model.guidance?.generation == RouteGeneration(2) && r.model.guidance?.state == .rerouting, "the way found begins 200 m off")
        let next = r.directions.queries.count
        #expect(r.directions.isWaiting && next == asked + answers + 1, "18 seconds have passed since the last request")
        r.directions.answer(.success([planned([at(-200, 100), at(-900, 3_000), at(0, 9_000)], 600)]))
        wait(2)
        #expect(r.directions.queries.count == next, "the one after that waits for its turn")
    }

    @Test func aBlockedRoadIsLeftOutOfEveryLaterRoute() async throws {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        let straight = planned([at(0, 100), at(0, 9_000)], 500), bypass = [at(0, 100), at(900, 100), at(900, 9_000), at(0, 9_000)]
        r.directions.answer(.success([straight, planned(bypass, 900, id: 1)]))
        #expect(onto([at(900, 100)]) && r.model.routeOperation == .idle && r.model.blocked.count == 1)
        // The five-minute check never leads back.
        _ = r.run([.advance(milliseconds: 298_000), .fix(x: 200, y: 100, speed: 5), .advance(milliseconds: 2_000)])
        #expect(r.faster.queries.count == 1)
        r.faster.answer(.success([planned([at(200, 100), at(0, 100), at(0, 9_000)], 100)]))
        try await Task.sleep(for: .milliseconds(200))
        #expect(r.model.fasterRoute == nil)
        // Nor does a missed turn.
        r.model.requestReroute(.offRoute)
        r.directions.answer(.success([planned([at(200, 100), at(0, 100), at(0, 9_000)], 100), planned([at(200, 100), at(1_500, 100), at(1_500, 9_000)], 950, id: 1)]))
        #expect(onto([at(1_500, 100)]))
        r.model.stopNavigation()
        #expect(r.model.blocked.isEmpty)
    }

    @Test func aPlaceBesideItIsTriedWhenEveryRouteUsesIt() {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        let east = r.directions.queries.last!.destination
        #expect(east.distance(to: at(400, 150)) < 10)
        r.directions.answer(.success([planned([at(0, 100), at(400, 100), east], 60)]))
        r.directions.answer(.success([planned([east, at(400, 9_000), at(0, 9_000)], 700)]))
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 60)]))
        #expect(onto([at(400, 9_000)]) && r.model.routeOperation == .idle, "the other side was no use")
    }

    @Test func withNoWayRoundTheRiderIsToldAndTheRouteKept() {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 2_000)
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        for _ in 0..<6 { r.directions.answer(.failure(.noRoute)) }
        #expect(r.model.routeOperation == .failed(.manual, RouteRequestFailure.blocked.message) && r.model.isRiding)
        r.model.reopenRoads()
        #expect(r.model.blocked.isEmpty)
    }

    @Test func aSearchThatTakesAWhileIsNotCutShort() {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        func answer(_ result: Result<[PlannedCandidate], RouteRequestFailure>) {
            r.timers.advance(by: .seconds(6))
            r.directions.answer(result)
        }
        answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        let east = r.directions.queries.last!.destination
        answer(.success([planned([at(0, 100), at(400, 100), east], 60)]))
        answer(.success([planned([east, at(400, 9_000), at(0, 9_000)], 700)]))
        answer(.failure(.noRoute))
        #expect(onto([at(400, 9_000)]) && r.model.routeOperation == .idle)
    }

    @Test(arguments: [RouteRequestFailure.network, .throttled, .cancelled]) func aSearchThatBreaksOffDoesNotSayThereIsNoWay(_ failure: RouteRequestFailure) {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        r.directions.answer(.failure(failure))
        #expect(r.model.routeOperation == .failed(.manual, failure.message) && !r.directions.isWaiting)
    }

    @Test func aWayAlreadyFoundIsTakenWhenTheConnectionGoes() {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        let east = r.directions.queries.last!.destination
        r.directions.answer(.success([planned([at(0, 100), at(400, 100), east], 60)]))
        r.directions.answer(.success([planned([east, at(400, 9_000), at(0, 9_000)], 700)]))
        r.directions.answer(.failure(.network))
        #expect(onto([at(400, 9_000)]) && r.model.routeOperation == .idle)
    }

    @Test func aDetourThroughADeadEndIsDrawnAndMeasuredWithoutIt() throws {
        ride([at(0, 0), at(0, 9_000)])
        _ = r.run([.fix(x: 0, y: 100, speed: 5)])
        r.model.reportBlockedRoad(metres: 500)
        r.directions.answer(.success([planned([at(0, 100), at(0, 9_000)], 500)]))
        let place = r.directions.queries.last!.destination
        // Off to the east and on, with 400 m into a dead end and out again.
        r.directions.answer(.success([planned([at(0, 100), at(900, 100), at(900, 500)], 60)]))
        r.directions.answer(.success([planned([at(900, 500), at(900, 100), at(2_000, 100), at(2_000, 9_000)], 700)]))
        r.directions.answer(.failure(.noRoute))
        #expect(place.latitude != 0 && r.model.routeOperation == .idle)
        let held = try #require(r.provider.heldRoute)
        let ridden = try #require(r.provider.riddenLine?.line.length)
        #expect(abs(held.option.distanceMetres - ridden) < 5, "\(held.option.distanceMetres) \(ridden)")
        #expect(held.line.allSatisfy { $0.distance(to: at(900, 500)) > 300 }, "the dead end is not on the map")
    }
}
