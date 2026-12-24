import Foundation
import Testing
@testable import RideCore

@Suite("Driving side")
struct DrivingSideTests {
    private func engine(_ route: PlannedRoute, _ side: DrivingSide) throws -> GuidanceEngine {
        try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0),
                                    configuration: GuidanceEngineConfiguration(drivingSide: side)))
    }

    @Test func automaticFollowsTheRegion() {
        let automatic = DrivingSidePreference.automatic
        for region in ["IN", "gb", "MV", "VI"] { #expect(automatic.resolved(regionCode: region) == .left, "\(region)") }
        for region in ["VE", "US", "ES", "GI", "419", "", nil] { #expect(automatic.resolved(regionCode: region) == .right, "\(region ?? "none")") }
        #expect(DrivingSidePreference.left.resolved(regionCode: "US") == .left && DrivingSidePreference.right.resolved(regionCode: "IN") == .right)
        #expect(DrivingSidePreference.keepsLeft.allSatisfy { Locale.Region($0).isISORegion && $0.count == 2 })
    }

    @Test func roundaboutsAndUTurnsFollowTheSide() throws {
        for side in [DrivingSide.left, .right] {
            for (sweep, near, far) in [(90.0, RoundaboutDirection.left, RoundaboutDirection.right), (180, .straight, .straight), (270, .right, .left)] {
                let ring = try #require(engine(roundaboutRoute(radius: 40, sweep: sweep, drivingSide: side), side).maneuvers.first)
                #expect(ring.maneuver == (side == .left ? .roundaboutClockwise : .roundaboutCounterClockwise))
                #expect(ring.roundaboutDirection == (side == .left ? near : far) && ring.exitNumber == 2, "\(side) \(sweep)")
            }
            let turn = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Make a U-turn"),
                                            PlannedStep(points: [at(0, 500), at(12, 500), at(12, 0)], instructions: "Arrive")], expectedTravelSeconds: 90)
            #expect(try engine(turn, side).maneuvers.first?.maneuver == (side == .left ? .uTurnRight : .uTurnLeft))
        }
    }

    @Test func theSideCanChangeDuringARide() throws {
        let route = roundaboutRoute(radius: 40, sweep: 270, drivingSide: .right)
        let engine = try engine(route, .left), right = try self.engine(route, .right)
        let fix = LocationFix(coordinate: at(0, -240), horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .zero))
        let before = engine.update(fix).snapshot, progress = engine.progressMetres
        engine.setDrivingSide(.right)
        #expect(engine.maneuvers == right.maneuvers && engine.progressMetres == progress)
        let after = engine.update(fix).snapshot
        #expect(before.step?.maneuver == .roundaboutClockwise && after.step?.maneuver == .roundaboutCounterClockwise)
        #expect(after.step?.roundaboutDirection == .left && after.step == right.update(fix).snapshot.step)
    }

    @Test func aSavedLineAndADetourUseTheSideToo() throws {
        // Anticlockwise from the south side of a 30 m ring to the north side.
        let ring = (0...12).map { i -> Coordinate in
            let a = Double(i) / 12 * .pi
            return at(30 * sin(a), 530 - 30 * cos(a))
        }
        func road(_ from: Double, _ to: Double) -> [Coordinate] { stride(from: from, through: to, by: 20).map { at(0, $0) } }
        let line = try #require(RouteLine(points: road(0, 500) + ring.dropFirst() + road(580, 1_000)))
        #expect(try engine(line.route(from: 0, drivingSide: .right), .right).maneuvers.map(\.maneuver) == [.roundaboutCounterClockwise, .arrival])

        let there = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Arrive")], expectedTravelSeconds: 60)
        let back = PlannedRoute(steps: [PlannedStep(points: [at(0, 500), at(0, 0)], instructions: "Arrive")], expectedTravelSeconds: 60)
        #expect(there.joined(to: back, drivingSide: .left).steps.first?.maneuver == .uTurnRight)
        #expect(there.joined(to: back, drivingSide: .right).steps.first?.maneuver == .uTurnLeft)
    }

    @Test func theDemoMatchesTheSide() {
        let sided: Set<Maneuver> = [.roundaboutClockwise, .uTurnRight, .roundaboutCounterClockwise, .uTurnLeft]
        func maneuvers(_ side: DrivingSide) -> Set<Maneuver> { Set(FixtureRoute.demo(side).steps.map(\.maneuver)).intersection(sided) }
        #expect(maneuvers(.left) == [.roundaboutClockwise, .uTurnRight])
        #expect(maneuvers(.right) == [.roundaboutCounterClockwise, .uTurnLeft])
    }
}
