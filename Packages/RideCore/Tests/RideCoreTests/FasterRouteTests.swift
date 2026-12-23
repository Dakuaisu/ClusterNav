import Foundation
import Testing
@testable import RideCore

@Suite("Finding a faster route")
struct FasterRouteTests {
    /// North 10 km. The other way leaves it at `fork` and comes back 1 km to the east.
    let riding = RouteLine(points: [at(0, 0), at(0, 10_000)])!

    private func route(_ points: [Coordinate], seconds: Double) -> PlannedRoute {
        PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: seconds)
    }

    private func same(from y: Double = 1_000, _ seconds: Double) -> PlannedRoute { route([at(0, y), at(0, 10_000)], seconds: seconds) }

    private func other(fork: Double, _ seconds: Double) -> PlannedRoute {
        route([at(0, 1_000), at(0, fork), at(1_000, fork), at(1_000, 9_000), at(0, 9_000), at(0, 10_000)], seconds: seconds)
    }

    private func find(_ candidates: [PlannedRoute], left: Double = 1_200, speed: Double = 10) -> FasterRoute.Find? {
        FasterRoute.find(among: candidates, riding: riding, along: 1_000, secondsLeft: left, speed: speed)
    }

    @Test func aQuickerWayIsMeasuredAgainstTodaysTimeForTheSameRoad() throws {
        let found = try #require(find([other(fork: 3_000, 1_100), same(1_500)]))
        #expect(found.index == 0 && found.savedSeconds == 400, "the ride's own 1,200 s is out of date")
        #expect(abs(found.forkMetres - 2_000) <= 100)
        #expect(find([other(fork: 3_000, 900), same(950)]) == nil, "less traffic everywhere is no reason to switch")
    }

    @Test func withoutTheSameRoadTheRidesOwnEstimateCounts() {
        #expect(find([other(fork: 3_000, 1_000)])?.savedSeconds == 200)
        #expect(find([other(fork: 3_000, 1_100)]) == nil, "under two minutes")
    }

    @Test func aTurnTooCloseToTakeIsNotOffered() {
        #expect(find([other(fork: 1_200, 600), same(1_500)]) == nil)
        #expect(find([other(fork: 1_600, 600), same(1_500)]) != nil)
        #expect(find([other(fork: 1_600, 600), same(1_500)], speed: 28) == nil, "600 m is little at 100 km/h")
        #expect(find([route([at(0, 1_000), at(0, 0), at(2_000, 0), at(0, 10_000)], seconds: 600), same(1_500)]) == nil, "a U-turn")
    }

    @Test func longRidesNeedAtMostFiveMinutes() {
        #expect(find([other(fork: 3_000, 10_500), same(10_800)]) != nil)
        #expect(find([other(fork: 3_000, 10_510), same(10_800)]) == nil)
    }
}
