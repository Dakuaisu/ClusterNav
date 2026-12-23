import Foundation
import Testing
@testable import RideCore

@Suite("Sharp bends")
struct SharpBendTests {
    /// North 600 m, a bend of `degrees` (right is positive) at `radius`, then 600 m on, with a point every 10 m.
    private func road(radius: Double, degrees: Double) -> [Coordinate] {
        var x = 0.0, y = 0.0, heading = 0.0
        var points = [at(0, 0)]
        func go(_ metres: Double, turning: Double) {
            let pieces = Int((metres / 10).rounded(.up)), piece = metres / Double(pieces)
            for _ in 0..<pieces {
                heading += turning / Double(pieces) / 2
                x += piece * sin(heading * .pi / 180)
                y += piece * cos(heading * .pi / 180)
                heading += turning / Double(pieces) / 2
                points.append(at(x, y))
            }
        }
        go(600, turning: 0)
        go(radius * abs(degrees) * .pi / 180, turning: degrees)
        go(600, turning: 0)
        return points
    }

    private func engine(_ points: [Coordinate], at y: Double, instructions: [String] = [""]) -> GuidanceEngine {
        let engine = GuidanceEngine(route: PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: 100),
                                    session: SessionID(), generation: RouteGeneration(0))!
        for reached in stride(from: 0, through: y, by: 100) {
            _ = engine.update(LocationFix(coordinate: at(0, reached), horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .seconds(reached / 10))))
        }
        return engine
    }

    @Test func aHairpinIsAnnouncedInTimeToSlowDown() throws {
        let engine = engine(road(radius: 15, degrees: -170), at: 500)
        #expect(engine.bends.count == 1 && abs(engine.bends[0].radius - 15) < 8)
        let bend = try #require(engine.sharpBend(speed: 80 / 3.6))
        #expect(bend.isLeft && bend.isHairpin && bend.isHeavy && (60...110).contains(bend.distanceMetres), "\(bend)")
        #expect(engine.sharpBend(speed: 40 / 3.6) == nil, "100 m is plenty at 40 km/h")
        #expect(engine.sharpBend(speed: 20 / 3.6) == nil)
    }

    @Test func aBendThatSuitsTheSpeedIsLeftAlone() throws {
        let engine = engine(road(radius: 70, degrees: 65), at: 500)
        let bend = try #require(engine.bends.first)
        #expect(abs(bend.radius - 70) < 15 && bend.warningMetres(at: 40 / 3.6) == nil, "\(bend)")
        #expect(bend.warningMetres(at: 80 / 3.6) != nil)
    }

    @Test func straightRoadsSweepersAndStrayPointsAreNoBends() {
        #expect(engine(road(radius: 200, degrees: 90), at: 0).bends.isEmpty)
        var stray = road(radius: 1_000, degrees: 5)
        stray[30] = at(12, 300)
        #expect(engine(stray, at: 0).bends.isEmpty)
    }

    @Test func aTurnThatIsAnnouncedAnywayIsNotABend() {
        let corner = GuidanceEngine(route: PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Turn left onto First Cross"),
            PlannedStep(points: [at(0, 500), at(-500, 500)], instructions: "Arrive"),
        ], expectedTravelSeconds: 100), session: SessionID(), generation: RouteGeneration(0))!
        #expect(corner.bends.isEmpty)
    }
}
