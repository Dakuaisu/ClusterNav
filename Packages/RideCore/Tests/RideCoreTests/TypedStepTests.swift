import Foundation
import Testing
@testable import RideCore

/// Steps of a route whose source knows each turn for certain, so that there is no text to read.
@Suite("Steps with a known maneuver")
struct TypedStepTests {
    private func engine(_ route: PlannedRoute, _ side: DrivingSide = .left) throws -> GuidanceEngine {
        try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0),
                                    configuration: GuidanceEngineConfiguration(drivingSide: side)))
    }

    private func typedRing(drivingSide: DrivingSide = .left) -> PlannedRoute {
        var route = roundaboutRoute(radius: 40, sweep: 270, drivingSide: drivingSide)
        route.steps[1] = PlannedStep(points: route.steps[1].points, instructions: "", maneuver: .roundaboutClockwise, road: "Exit Road", roundaboutExit: 3)
        return route
    }

    private let turn = PlannedRoute(steps: [
        PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "", maneuver: .turnLeft, road: "MG Road"),
        PlannedStep(points: [at(0, 500), at(-400, 500)], instructions: "", maneuver: .arrival),
    ], expectedTravelSeconds: 90)

    @Test func aTypedTurnKeepsItsRoad() throws {
        let engine = try engine(turn)
        let update = engine.update(LocationFix(coordinate: at(0, 200), horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .seconds(1))))
        #expect(update.snapshot.step?.maneuver == .turnLeft && update.snapshot.step?.roadText == "MG Road")
    }

    @Test func aTypedRoundaboutIsMeasuredLikeAWordedOne() throws {
        let typed = try #require(try engine(typedRing()).maneuvers.first)
        let worded = try #require(try engine(roundaboutRoute(radius: 40, sweep: 270)).maneuvers.first)
        #expect(typed.maneuver == .roundaboutClockwise && typed.roundaboutDirection == .right && typed.exitNumber == 3 && typed.road == "Exit Road")
        #expect(typed.countdownAlong < typed.along && typed.countdownAlong == worded.countdownAlong && typed.roundaboutDirection == worded.roundaboutDirection)
    }

    /// Which way round was stored doesn't matter: the ring goes round as the traffic does.
    @Test func aTypedRoundaboutTurnsWithTheDrivingSide() throws {
        let engine = try engine(typedRing(drivingSide: .right), .right)
        #expect(engine.maneuvers.first?.maneuver == .roundaboutCounterClockwise && engine.maneuvers.first?.roundaboutDirection == .left)
        engine.setDrivingSide(.left)
        #expect(engine.maneuvers.first?.maneuver == .roundaboutClockwise)
    }

    @Test func rehearsalShowsTheExitNumberAndRoad() throws {
        let step = try #require(RouteRehearsal.steps(for: typedRing()).first)
        #expect(step.roundaboutExit == 3 && step.roadText == "Exit Road" && step.roundaboutDirection == .right)
    }

    @Test func olderStepsDecodeWithoutTheNewFields() throws {
        let old = Data(#"{"points":[],"instructions":"Turn left"}"#.utf8)
        #expect(try JSONDecoder().decode(PlannedStep.self, from: old) == PlannedStep(points: [], instructions: "Turn left"))
        let written = String(decoding: try JSONEncoder().encode(PlannedStep(points: [], instructions: "Turn left")), as: UTF8.self)
        #expect(!written.contains("road") && !written.contains("Exit"), "Apple's routes are stored as before: \(written)")
        let typed = typedRing().steps[1]
        #expect(try JSONDecoder().decode(PlannedStep.self, from: JSONEncoder().encode(typed)) == typed)
    }
}
