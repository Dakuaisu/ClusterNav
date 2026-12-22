import Foundation
import Testing
@testable import RideCore

@Suite("The turn after the next one")
struct FollowingTurnTests {
    /// North 1 km, left, then right after `gap` metres.
    private func snapshot(gap: Double, at along: Double = 750) throws -> NavigationSnapshot {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 1_000)], instructions: "Turn left onto First Cross"),
            PlannedStep(points: [at(0, 1_000), at(-gap, 1_000)], instructions: "Turn right onto Second Cross"),
            PlannedStep(points: [at(-gap, 1_000), at(-gap, 2_000)], instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 200)
        let engine = try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0)))
        var last: NavigationSnapshot?
        for (i, y) in stride(from: 0, through: along, by: 250).enumerated() {
            last = engine.update(LocationFix(coordinate: at(0, y), horizontalAccuracy: 5,
                                             observedAt: MonotonicInstant(offset: .seconds(i * 10)))).snapshot
        }
        return try #require(last)
    }

    @Test func onlyATurnRightAfterIsAnnounced() throws {
        let close = try snapshot(gap: 80)
        #expect(close.step?.maneuver == .turnLeft && close.followingStep?.maneuver == .turnRight)
        #expect(close.followingStep?.distanceMetres == 80)
        #expect(try snapshot(gap: 300).followingStep == nil)
    }

    @Test func bothTurnsAreSpokenTogetherWithoutTheSecondRoad() throws {
        var planner = VoicePromptPlanner()
        #expect(planner.prompt(for: try snapshot(gap: 80)) == "In 250 metres, turn left onto First Cross, then turn right.")
        #expect(planner.repeatPrompt(for: try snapshot(gap: 300)) == "In 250 metres, turn left onto First Cross.")
    }
}
