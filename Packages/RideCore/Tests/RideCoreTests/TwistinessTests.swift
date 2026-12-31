import Foundation
import Testing
@testable import RideCore

@Suite("Twisty routes")
struct TwistinessTests {
    private func route(_ points: [[Coordinate]]) -> PlannedRoute {
        PlannedRoute(steps: points.map { PlannedStep(points: $0, instructions: "Turn left") }, expectedTravelSeconds: 100)
    }

    @Test func bendsCountAndJunctionsDoNot() {
        let winding = route([stride(from: 0.0, through: 5_000, by: 10).map { at(60 * sin($0 / 60), $0) }])
        let straight = route([[at(0, 0), at(0, 5_000)]])
        let grid = route((0..<10).map { i in
            let a = Double(i / 2) * 500, b = Double((i + 1) / 2) * 500
            return [i % 2 == 0 ? at(a, a) : at(a, b), i % 2 == 0 ? at(a, a + 500) : at(b, b)]
        })
        #expect(Twistiness.score(winding) > 300)
        #expect(Twistiness.score(straight) < 1 && Twistiness.score(grid) < 30, "\(Twistiness.score(grid))")
    }

    @Test func onlyAClearWinnerIsNamed() {
        #expect(Twistiness.standout([20, 310, 150]) == 1)
        #expect(Twistiness.standout([298, 309, 306]) == nil, "all alike")
        #expect(Twistiness.standout([20, 85]) == nil, "city streets")
        #expect(Twistiness.standout([400]) == nil)
    }

    @Test func aLaterFindMustBeTwistierWithoutTakingForever() {
        let known = [(score: 20.0, seconds: 1_000.0), (score: 90, seconds: 1_200)]
        #expect(Twistiness.better([(score: 200, seconds: 1_500), (score: 400, seconds: 2_000), (score: 110, seconds: 1_100)], than: known) == 0)
        #expect(Twistiness.better([(score: 110, seconds: 1_100)], than: known) == nil)
    }

    @Test func flowingChoosesTheTwistiestWithinTheExistingTimeLimit() {
        #expect(Twistiness.flowing([(20, 1_000), (80, 1_500), (300, 1_601)]) == 1)
        #expect(Twistiness.flowing([(20, 1_000), (80, 1_600), (80, 1_200)]) == 2)
        #expect(Twistiness.flowing([(20, 1_000), (30, 1_100)]) == 1, "a clear standout is not required")
        #expect(Twistiness.flowing([(Double.nan, 1_000), (10, .infinity)]) == nil)
    }
}
