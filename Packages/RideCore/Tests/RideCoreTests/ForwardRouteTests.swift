import Foundation
import Testing
@testable import RideCore

@Suite("Carrying on after a missed turn")
struct ForwardRouteTests {
    private func route(_ points: [Coordinate], _ seconds: Double) -> PlannedRoute {
        PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: seconds)
    }
    private func back(_ seconds: Double) -> PlannedRoute { route([at(0, 0), at(0, -2_000)], seconds) }
    private func uTurnAhead(_ seconds: Double) -> PlannedRoute { route([at(0, 0), at(0, 100), at(8, 100), at(8, -2_000)], seconds) }
    private func on(_ seconds: Double) -> PlannedRoute { route([at(0, 0), at(0, 800), at(500, 800), at(500, -2_000)], seconds) }

    @Test func goingOnIsPreferredUnlessItCostsTwoMinutes() {
        #expect(ForwardRoute.best([back(300), on(400)], course: 0) == 1)
        #expect(ForwardRoute.best([uTurnAhead(300), on(400)], course: 0) == 1)
        #expect(ForwardRoute.best([back(300), on(430)], course: 0) == 0)
        #expect(ForwardRoute.best([back(300), uTurnAhead(310)], course: 0) == 0, "no way on")
    }

    /// Round to the third exit, the rider faces back for a moment.
    @Test(arguments: [(12.0, 23.5), (20, 25.7), (25, 22.2), (30, 18.6)])
    func aRoundaboutIsNotTurningRound(radius: Double, approach: Double) {
        func round(_ degrees: Double) -> PlannedRoute {
            let ring = stride(from: 0.0, through: degrees, by: 2).map { angle -> Coordinate in
                let a = angle * .pi / 180
                return at(-radius * sin(a), approach + radius - radius * cos(a))
            }
            let a = degrees * .pi / 180, end = (x: -radius * sin(a), y: approach + radius - radius * cos(a))
            return route([at(0, 0), at(0, approach)] + ring + [at(end.x - sin(a) * 1_500, end.y - cos(a) * 1_500)], 300)
        }
        #expect(!ForwardRoute.turnsBack(round(270), from: 0), "the exit on the right")
        #expect(!ForwardRoute.turnsBack(round(180), from: 0))
        if radius <= 12 { #expect(ForwardRoute.turnsBack(round(358), from: 0), "all the way round") }
    }

    @Test func aVeryShortRouteCanTurnBackToo() {
        #expect(ForwardRoute.turnsBack(route([at(0, 0), at(0, -18)], 5), from: 0))
        #expect(!ForwardRoute.turnsBack(route([at(0, 0), at(0, 18)], 5), from: 0))
        #expect(ForwardRoute.turnsBack(route([at(0, 0), at(0, 40), at(8, 40), at(8, 0), at(500, 0)], 90), from: 0), "round, and off again 40 m on")
    }

    @Test func aRouteThatGoesOnIsLeftAlone() {
        #expect(ForwardRoute.best([on(300), back(290)], course: 180) == 1)
        #expect(ForwardRoute.best([on(300), back(400)], course: 0) == 0)
        #expect(ForwardRoute.best([], course: 0) == nil)
    }
}
