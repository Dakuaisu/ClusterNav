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

    @Test func aRouteThatGoesOnIsLeftAlone() {
        #expect(ForwardRoute.best([on(300), back(290)], course: 180) == 1)
        #expect(ForwardRoute.best([on(300), back(400)], course: 0) == 0)
        #expect(ForwardRoute.best([], course: 0) == nil)
    }
}
