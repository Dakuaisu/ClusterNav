import Foundation
import Testing
@testable import RideCore

@Suite("Sharp bends")
struct SharpBendTests {
    /// North 600 m, one bend after another (right is positive), then 600 m on, with a point every 10 m.
    private func road(_ bends: (radius: Double, degrees: Double)..., apart: Double = 0) -> [Coordinate] {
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
        for (i, bend) in bends.enumerated() {
            if i > 0, apart > 0 { go(apart, turning: 0) }
            go(bend.radius * abs(bend.degrees) * .pi / 180, turning: bend.degrees)
        }
        go(600, turning: 0)
        return points
    }

    private func engine(_ points: [Coordinate], at y: Double, instructions: [String] = [""]) -> GuidanceEngine {
        let engine = GuidanceEngine(route: PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: 100),
                                    session: SessionID(), generation: RouteGeneration(0))!
        for reached in stride(from: 0, through: y, by: 10) {
            _ = engine.update(LocationFix(coordinate: at(0, reached), horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .seconds(reached / 10))))
        }
        return engine
    }

    @Test func aHairpinIsAnnouncedInTimeToSlowDown() throws {
        let engine = engine(road((15, -170)), at: 500)
        #expect(engine.bends.count == 1 && abs(engine.bends[0].radius - 15) < 8)
        let bend = try #require(engine.sharpBend(speed: 80 / 3.6))
        #expect(bend.isLeft && bend.isHairpin && bend.isHeavy && (60...110).contains(bend.distanceMetres), "\(bend)")
        #expect(engine.sharpBend(speed: 40 / 3.6) == nil, "100 m is plenty at 40 km/h")
        #expect(engine.sharpBend(speed: 20 / 3.6) == nil)
    }

    @Test func aBendThatSuitsTheSpeedIsLeftAlone() throws {
        let engine = engine(road((70, 65)), at: 500)
        let bend = try #require(engine.bends.first)
        #expect(abs(bend.radius - 70) < 15 && bend.warningMetres(at: 40 / 3.6) == nil, "\(bend)")
        #expect(bend.warningMetres(at: 80 / 3.6) != nil)
    }

    @Test func straightRoadsSweepersAndStrayPointsAreNoBends() {
        #expect(engine(road((200, 90)), at: 0).bends.isEmpty)
        for offset in [8.0, 12, 20, 30] {
            var stray = road((1_000, 5))
            stray[30] = at(offset, 300)
            #expect(engine(stray, at: 0).bends.isEmpty, "\(offset)")
            stray[31] = at(offset, 310)
            #expect(engine(stray, at: 0).bends.isEmpty, "two points at \(offset)")
            #expect(engine([at(0, 0), at(0, 300), at(offset, 300), at(offset, 600)], at: 0).bends.isEmpty, "a crossroads \(offset) m out of line")
        }
    }

    @Test(arguments: [(20.0, 75.0), (15, 90), (12, 120), (30, 75), (15, 170)])
    func bothBendsOfAnSCount(radius: Double, degrees: Double) throws {
        let engine = engine(road((radius, -degrees), (radius, degrees)), at: 560)
        #expect(engine.bends.map { $0.turn < 0 } == [true, false], "\(engine.bends)")
        #expect(engine.bends.allSatisfy { abs(abs($0.turn) - degrees) < 25 && abs($0.radius - radius) < 10 }, "\(engine.bends)")
        #expect(try #require(engine.sharpBend(speed: 60 / 3.6)).isLeft)
    }

    @Test func anEasyBendDoesNotHideTheHairpinBehindIt() throws {
        let engine = engine(road((88, 60), (12, -170), apart: 30), at: 600)
        #expect(engine.bends.map { $0.turn < 0 } == [false, true], "\(engine.bends)")
        let bend = try #require(engine.sharpBend(speed: 70 / 3.6))
        #expect(bend.isLeft && bend.isHairpin && bend.isHeavy && (90...125).contains(bend.distanceMetres), "\(bend)")
        #expect(engine.sharpBend(speed: 45 / 3.6) == nil)
    }

    @Test func aTurnThatIsAnnouncedAnywayIsNotABend() {
        let corner = GuidanceEngine(route: PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Turn left onto First Cross"),
            PlannedStep(points: [at(0, 500), at(-500, 500)], instructions: "Arrive"),
        ], expectedTravelSeconds: 100), session: SessionID(), generation: RouteGeneration(0))!
        #expect(corner.bends.isEmpty)
    }
}
