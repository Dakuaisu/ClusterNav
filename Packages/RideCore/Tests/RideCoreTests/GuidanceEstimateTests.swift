import Foundation
import Testing
@testable import RideCore

@Suite("Estimating through a gap in GPS")
struct GuidanceEstimateTests {
    /// 2 km north to a left turn, then 500 m.
    private func engine(at along: Double) throws -> GuidanceEngine {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 2_000)], instructions: "Turn left onto First Cross"),
            PlannedStep(points: [at(0, 2_000), at(-500, 2_000)], instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 300)
        let engine = try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0)))
        for y in stride(from: 0, through: along, by: 300) { _ = engine.update(fix(0, y, y / 10)) }
        _ = engine.update(fix(0, along, 300))
        return engine
    }

    private func fix(_ x: Double, _ y: Double, _ t: Double, accuracy: Double = 5) -> LocationFix {
        LocationFix(coordinate: at(x, y), horizontalAccuracy: accuracy, observedAt: MonotonicInstant(offset: .seconds(t)))
    }

    private func guess(_ engine: GuidanceEngine, after seconds: Double, speed: Double = 10) -> GuidanceEstimate? {
        engine.estimate(at: MonotonicInstant(offset: .seconds(300 + seconds)), speed: speed)
    }

    @Test func countsDownRoughlyAndNeverSaysNow() throws {
        let engine = try engine(at: 1_400)
        #expect(guess(engine, after: 4) == nil, "the real position is still good")
        #expect(guess(engine, after: 10)?.step.maneuver == .turnLeft && guess(engine, after: 10)?.step.distanceMetres == 500)
        #expect(guess(engine, after: 30)?.step.distanceMetres == 300 && guess(engine, after: 30)?.isNear == false)
        #expect(guess(engine, after: 50)?.isNear == true, "100 m either way after half a kilometre unseen")
        #expect(guess(engine, after: 61) == nil)
        #expect(abs(engine.progressMetres - 1_400) < 5, "guessing moves nothing")
    }

    @Test func stopsOnceTheTurnMustBeBehind() throws {
        let engine = try engine(at: 1_800)
        #expect(guess(engine, after: 25)?.isNear == true)
        #expect(guess(engine, after: 35) == nil)
    }

    @Test func theExitIsStillKnownOnTheRing() throws {
        let engine = try #require(GuidanceEngine(route: roundaboutRoute(radius: 60, sweep: 270), session: SessionID(), generation: RouteGeneration(0)))
        for y in stride(from: -360.0, through: -60, by: 20) { _ = engine.update(fix(0, y, (y + 360) / 10)) }
        _ = engine.update(fix(-60, 0, 40))
        #expect(engine.progressMetres > 330)
        let guess = try #require(engine.estimate(at: MonotonicInstant(offset: .seconds(46)), speed: 6))
        #expect(!guess.isNear && guess.step.distanceMetres == 200 && guess.step.roundaboutDirection == .right, "\(guess)")
    }

    @Test func aLongTunnelWithoutTurnsRunsLonger() throws {
        let engine = try engine(at: 300)
        #expect(guess(engine, after: 65)?.step.distanceMetres == 1_000)
        #expect(guess(engine, after: 90) == nil)
    }

    @Test func nothingIsGuessedWhenStandingStillOrOffTheRoute() throws {
        let engine = try engine(at: 900)
        #expect(guess(engine, after: 10, speed: 1) == nil)
        _ = engine.update(fix(0, 905, 303, accuracy: 200))
        #expect(guess(engine, after: 10) != nil, "a useless fix is no news")
        _ = engine.update(fix(300, 950, 306))
        #expect(guess(engine, after: 15) == nil)
    }

    @Test func aStrayFixKeepsTheAgeOfTheLastOneThatFitted() throws {
        let engine = try engine(at: 900)
        let soon = engine.update(fix(300, 950, 301)).snapshot
        #expect(soon.state == .active && soon.measurementAt == MonotonicInstant(offset: .seconds(300)))
        #expect(engine.update(fix(0, 960, 302)).snapshot.measurementAt == MonotonicInstant(offset: .seconds(302)))
    }
}
