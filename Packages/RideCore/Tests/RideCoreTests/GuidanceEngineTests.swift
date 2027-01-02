import Foundation
import Testing
@testable import RideCore

/// Synthetic geometry in metres east (x) / north (y) of a fixed origin.
private let origin = (lat: 12.97, lng: 77.59)

func at(_ x: Double, _ y: Double) -> Coordinate {
    Coordinate(latitude: origin.lat + y / 110_574,
               longitude: origin.lng + x / (cos(origin.lat * .pi / 180) * 111_320))!
}

/// North 500 m, right (east) 400 m, left (north) 400 m, arrive. Shaped like a real
/// MapKit route: a zero-length first step, and each instruction describing the
/// maneuver at the end of its step's line.
let cityRoute = PlannedRoute(steps: [
    PlannedStep(points: [at(0, 0)], instructions: ""),
    PlannedStep(points: [at(0, 0), at(0, 250), at(0, 500)], instructions: "Turn right onto First Cross"),
    PlannedStep(points: [at(0, 500), at(400, 500)], instructions: "Turn left onto Second Main"),
    PlannedStep(points: [at(400, 500), at(400, 900)], instructions: "Arrive at the destination"),
], expectedTravelSeconds: 260)

@Suite("Maneuver classifier")
struct ManeuverClassifierTests {
    typealias G = ManeuverClassifier.Geometry

    func classify(_ text: String, near: Double?, far: Double? = nil, side: DrivingSide = .left)
        -> (Maneuver, RoundaboutDirection?) {
        ManeuverClassifier.classify(ManeuverClassifier.cues(text), G(near: near, far: far), drivingSide: side)
    }

    @Test func readsEnglishCues() {
        #expect(ManeuverClassifier.cues("Turn right onto Left Bank Road") == .init(kind: .turn, side: .right))
        #expect(ManeuverClassifier.cues("Keep left at the fork") == .init(kind: .keep, side: .left))
        #expect(ManeuverClassifier.cues("At the roundabout, take the 2nd exit onto MG Road").kind == .roundabout)
        #expect(ManeuverClassifier.cues("Make a U-turn").kind == .uTurn)
        #expect(ManeuverClassifier.cues("The destination is on your left").kind == .arrive)
        #expect(ManeuverClassifier.cues("Take exit 4 toward Hosur").kind == .ramp)
        #expect(ManeuverClassifier.cues("Gire à direita").kind == nil)
    }

    @Test func namesOfRoadsAndPlacesAreNotInstructions() {
        for (text, cues) in [
            ("Keep right to stay on Left Fork Road", ManeuverClassifier.Cues(kind: .keep, side: .right)),
            ("Turn right on Destination Avenue", .init(kind: .turn, side: .right)),
            ("Turn left at Roundabout Plaza", .init(kind: .turn, side: .left)),
            ("Turn left via Right Bank Road", .init(kind: .turn, side: .left)),
            ("Make a U-turn at Left Bank Road", .init(kind: .uTurn)),
            ("Continue on Exit Road", .init(kind: .straight, continues: true)),
            ("Arrive at Right Choice Stores", .init(kind: .arrive)),
            ("Take exit 2 on the left", .init(kind: .ramp, side: .left)),
            ("The destination is on your right", .init(kind: .arrive, side: .right)),
            ("At the roundabout, turn left onto Right Street", .init(kind: .roundabout, side: .left)),
            ("Keep left at the fork", .init(kind: .keep, side: .left)),
            ("Your destination is on left", .init(kind: .arrive, side: .left)),
        ] { #expect(ManeuverClassifier.cues(text) == cues, "\(text)") }
        #expect(GuidanceEngine.road("Keep right to stay on Left Fork Road") == "Left Fork Road")
    }

    @Test func geometryAndTextAgree() {
        #expect(classify("Turn right onto X", near: 88).0 == .turnRight)
        #expect(classify("Turn left onto X", near: -92).0 == .turnLeft)
        #expect(classify("Turn left onto X", near: -140).0 == .sharpLeft)
        #expect(classify("Bear right", near: 25).0 == .slightRight)
        #expect(classify("Keep left", near: -5).0 == .keepLeft)
        #expect(classify("Continue onto X", near: 8).0 == .straight)
    }

    /// Real Silk Board route (2026-11-12): "Keep right onto Outer Ring Road" where the road bends 35 degrees left.
    @Test func forkTextSideWinsOverRoadBend() {
        #expect(classify("Keep right onto Outer Ring Road", near: -35, far: -35).0 == .keepRight)
        #expect(classify("Take exit 2 on the left", near: 20).0 == .rampLeft)
        #expect(classify("Turn right onto X", near: -35).0 == .unsupported, "turns still need agreement")
    }

    @Test func conflictsAreSuppressed() {
        #expect(classify("Turn left onto X", near: 90).0 == .unsupported)
        #expect(classify("Continue onto X", near: 80).0 == .unsupported)
        #expect(classify("Turn onto X", near: 3).0 == .unsupported)
        #expect(classify("Keep onto X", near: 2).0 == .unsupported)
    }

    @Test func doubleBendsAreSuppressed() {
        #expect(classify("Turn left", near: -40, far: 20).0 == .unsupported)
        #expect(classify("", near: -40, far: -5).0 == .unsupported, "no text: unlabelled roundabout-like bend")
        #expect(classify("", near: -85, far: -80).0 == .turnLeft)
        #expect(classify("Gire", near: 30, far: 28).0 == .slightRight)
    }

    @Test func aTurnPastHalfACircleKeepsItsSide() {
        for (near, far) in [(172.0, -175.0), (-176, 170), (-176, -150)] {
            #expect(classify("Turn sharp right onto X", near: near, far: far).0 == .sharpRight, "\(near) \(far)")
            #expect(classify("Turn left onto X", near: near, far: far).0 == .sharpLeft, "\(near) \(far)")
            #expect(classify("", near: near, far: far).0 == (abs(near - far) < 100 && far > -165 ? .unsupported : .uTurnRight), "\(near) \(far)")
        }
        #expect(classify("Turn sharp right onto X", near: -150, far: -160).0 == .unsupported, "clearly the other way")
        #expect(classify("Turn sharp right onto X", near: 150, far: -90).0 == .unsupported, "bends twice")
    }

    @Test func roundaboutDirectionFromFarAngle() {
        #expect(classify("At the roundabout, take the 2nd exit", near: -40, far: 4) == (.roundaboutClockwise, .straight))
        #expect(classify("At the roundabout, take the 3rd exit", near: -40, far: 95) == (.roundaboutClockwise, .right))
        #expect(classify("At the roundabout, take the 1st exit", near: -40, far: -70) == (.roundaboutClockwise, .left))
        #expect(classify("At the roundabout, take the exit", near: 20, far: -130, side: .right)
            == (.roundaboutCounterClockwise, .sharpLeft))
        #expect(classify("At the roundabout, take the exit", near: -40, far: nil).0 == .unsupported)
    }

    @Test func wrappedRoundaboutAnglesUseCalibratedExitDirections() {
        let cues = ManeuverClassifier.cues("At the roundabout, take the exit")
        let cases: [(Double, RoundaboutDirection, Int, Int)] = [
            (205, .sharpLeft, 1, 6), (225, .sharpLeft, 1, 6),
            (270, .left, 2, 5), (360, .straight, 4, 3),
            (-270, .right, 6, 1), (-360, .straight, 4, 3),
        ]
        for (angle, direction, clockwise, counterClockwise) in cases {
            for (side, value) in [(DrivingSide.left, clockwise), (.right, counterClockwise)] {
                let result = ManeuverClassifier.roundabout(cues, angle: angle, drivingSide: side)
                #expect(result.1 == direction, "angle \(angle), side \(side)")
                #expect(ManeuverMapper.roundaboutExit(for: result.0, direction: result.1) == value,
                        "angle \(angle), side \(side)")
                let classified = ManeuverClassifier.classify(cues, G(near: nil, far: angle), drivingSide: side)
                #expect(classified.1 == direction, "classify angle \(angle), side \(side)")
                #expect(ManeuverMapper.roundaboutExit(for: classified.0, direction: classified.1) == value)
            }
        }
    }

    @Test func unknownAndTrueRoundaboutUTurnsRemainSuppressed() {
        let cues = ManeuverClassifier.cues("At the roundabout, take the exit")
        for angle: Double? in [nil, .nan, .infinity, -.infinity, 180, -180, 540, -540] {
            let result = ManeuverClassifier.roundabout(cues, angle: angle, drivingSide: .left)
            #expect(ManeuverMapper.roundaboutExit(for: result.0, direction: result.1) == nil, "angle \(String(describing: angle))")
        }
    }

    @Test func uTurnSideFollowsTrafficSide() {
        #expect(classify("Make a U-turn", near: 178).0 == .uTurnRight)
        #expect(classify("Make a U-turn", near: 178, side: .right).0 == .uTurnLeft)
        #expect(classify("Make a U-turn to the left", near: 178).0 == .uTurnLeft)
    }
}

@Suite("Guidance engine")
struct GuidanceEngineTests {
    let session = SessionID()
    var engine: GuidanceEngine { GuidanceEngine(route: cityRoute, session: session, generation: RouteGeneration(3))! }

    func fix(_ x: Double, _ y: Double, accuracy: Double = 5, t: Int) -> LocationFix {
        LocationFix(coordinate: at(x, y), horizontalAccuracy: accuracy,
                    observedAt: MonotonicInstant(offset: .seconds(t)))
    }

    @Test func plansManeuversFromGeometryAndText() {
        let e = engine
        #expect(e.maneuvers.map(\.maneuver) == [.turnRight, .turnLeft, .arrival])
        #expect(e.maneuvers.map { Int($0.along.rounded()) } == [500, 900, 1300])
        #expect(e.maneuvers.map(\.road) == ["First Cross", "Second Main", nil])
        #expect(abs(e.totalMetres - 1300) < 1)
    }

    @Test func tracksProgressStepAndEta() throws {
        let e = engine
        let s = e.update(fix(6, 200, t: 1)).snapshot
        #expect(s.state == .active)
        #expect(s.generation == RouteGeneration(3))
        let step = try #require(s.step)
        #expect(step.maneuver == .turnRight && step.distanceMetres == 300 && step.roadText == "First Cross")
        #expect(s.remainingMetres == 1100)
        #expect(s.remainingSeconds == 220)

        let after = e.update(fix(120, 497, t: 30)).snapshot
        #expect(after.step?.maneuver == .turnLeft)
        #expect(after.step?.distanceMetres == 280)
    }

    @Test(arguments: [50.0, 50.1])
    func fixesRespectTheAccuracyBoundary(_ accuracy: Double) {
        #expect(engine.update(fix(0, 200, accuracy: accuracy, t: 1)).snapshot.state == (accuracy == 50 ? .active : .noLocation))
    }

    @Test func progressNeverRunsBackwards() {
        let e = engine
        _ = e.update(fix(0, 300, t: 1))
        let back = e.update(fix(0, 280, t: 2)).snapshot
        #expect(back.step?.distanceMetres == 200)
    }

    @Test func leavingTheRouteRequestsThrottledReroute() {
        let e = engine
        _ = e.update(fix(0, 200, t: 0))
        #expect(e.update(fix(100, 250, t: 1)).snapshot.state == .active)
        #expect(e.update(fix(100, 260, t: 2)).requestReroute == false)
        let third = e.update(fix(100, 270, t: 3))
        #expect(third.snapshot.state == .rerouting && third.requestReroute)
        #expect(e.update(fix(110, 280, t: 4)).requestReroute == false)
        #expect(e.update(fix(110, 290, t: 17)).requestReroute == false)
        #expect(e.update(fix(110, 300, t: 18)).requestReroute)
        let back = e.update(fix(0, 320, t: 19)).snapshot
        #expect(back.state == .active)
    }

    @Test func routesTheRiderNeverReachedDoNotRestartTheWait() {
        func isOff(_ update: GuidanceUpdate) -> Bool { update.snapshot.state == .rerouting }
        var e = engine
        _ = e.update(fix(0, 200, t: 0))
        var asked: [Int] = []
        for t in 1...40 {
            let update = e.update(fix(200, 250, t: t))
            #expect(isOff(update) == (t >= 3), "\(t) s")
            guard update.requestReroute else { continue }
            asked.append(t)
            // As on a road that isn't on the map: this one begins just as far away.
            let next = engine
            next.takeOver(from: e, at: at(200, 250))
            e = next
        }
        #expect(asked == [3, 18, 33])
        #expect(e.update(fix(0, 100, t: 41)).snapshot.state == .active)
        #expect((42...44).map { e.update(fix(200, 250, t: $0)).requestReroute } == [false, false, true], "at once after a route that fitted")
        let near = engine
        near.takeOver(from: e, at: at(5, 0))
        #expect(near.update(fix(60, 0, t: 45)).snapshot.state == .active, "it began where the rider was a moment ago")
    }

    @Test func refreshingOneMeasurementNeverCountsAsLeavingTheRoute() throws {
        let e = engine
        #expect(e.refresh(at: MonotonicInstant(offset: .seconds(1))) == nil, "nothing measured yet")
        _ = e.update(fix(0, 200, t: 0))
        let off = e.update(fix(100, 250, t: 1))
        #expect(off.snapshot.state == .active && !off.requestReroute)
        for t in 2...10 {
            let refreshed = try #require(e.refresh(at: MonotonicInstant(offset: .seconds(t))))
            #expect(refreshed.state == .active)
            #expect(refreshed.observedAt == MonotonicInstant(offset: .seconds(t)))
            #expect(refreshed.step == off.snapshot.step)
        }
        #expect(e.update(fix(100, 260, t: 11)).requestReroute == false, "only the second real off-route fix")
        #expect(e.update(fix(100, 270, t: 12)).requestReroute)
    }

    @Test func snappingIgnoresDistantPartsOfTheRoute() {
        let e = engine
        _ = e.update(fix(0, 10, t: 0))
        for t in 1...3 { _ = e.update(fix(400, 880, t: t)) }
        #expect(e.progressMetres < 20, "a fix near the destination must not teleport progress")
    }

    /// North 300 m, a U-turn, back south `separation` metres to the east, then left (east).
    func uTurnRoute(separation: Double) -> PlannedRoute {
        PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0)], instructions: ""),
            PlannedStep(points: [at(0, 0), at(0, 300)], instructions: "Make a U-turn"),
            PlannedStep(points: [at(0, 300), at(separation, 300), at(separation, 100)],
                        instructions: "Turn left onto Second Main"),
            PlannedStep(points: [at(separation, 100), at(separation + 200, 100)], instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 60)
    }

    @Test(arguments: [12.0, 0.0])
    func aUTurnWhoseWayBackRunsBesideTheWayInIsNotSkipped(separation: Double) throws {
        // A median U-turn: the way back is inside the snapping window and only a few metres off.
        let e = try #require(GuidanceEngine(route: uTurnRoute(separation: separation), session: session,
                                            generation: RouteGeneration(0)))
        #expect(e.maneuvers.map(\.maneuver) == [.uTurnRight, .turnLeft, .arrival])
        let turnAt = try #require(e.maneuvers.first?.along)
        var t = 0
        // 15 m/s up to the turn; with the legs apart, the fix 150 m before it lands 7 m towards the way back.
        for y in stride(from: 0.0, to: 300, by: 15) {
            let x = separation > 0 && y == 150 ? 7.0 : 0
            let s = e.update(fix(x, y, t: t)).snapshot
            t += 1
            #expect(s.state == .active && s.step?.maneuver == .uTurnRight,
                    "y \(y): \(s.state), \(String(describing: s.step?.maneuver))")
            #expect(e.progressMetres <= turnAt, "y \(y): progress \(e.progressMetres)")
        }
        for down in stride(from: 0.0, to: 200, by: 15) {
            let update = e.update(fix(separation, 300 - down, t: t))
            t += 1
            #expect(update.snapshot.state == .active && !update.requestReroute, "\(down) m back")
            #expect(update.snapshot.step?.maneuver == .turnLeft, "\(down) m back")
        }
    }

    @Test func waitingAtAUTurnKeepsItAndAFixAlreadyRoundItMovesOn() throws {
        let e = try #require(GuidanceEngine(route: uTurnRoute(separation: 12), session: session,
                                            generation: RouteGeneration(0)))
        for (t, y) in stride(from: 0.0, through: 285, by: 15).enumerated() { _ = e.update(fix(0, y, t: t)) }
        // Waiting 15 m short of the turn, with fixes just behind the progress and 7 m towards the way back.
        for t in 20...22 {
            #expect(e.update(fix(7, 283, t: t)).snapshot.step?.maneuver == .uTurnRight, "t \(t)")
        }
        // The next fix is already 18 m back down the other side.
        let round = e.update(fix(12, 282, t: 23)).snapshot
        #expect(round.state == .active && round.step?.maneuver == .turnLeft)
    }

    /// Skips the bend itself, as positions one second apart do.
    @Test(arguments: [12.0, 25])
    func goingRoundAHairpinShowsInTheRidersDirection(accuracy: Double) throws {
        let road = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(200, 0), at(200, 20), at(0, 20)], instructions: "")], expectedTravelSeconds: 60)
        func progress(course: Double?) throws -> Double {
            let e = try #require(GuidanceEngine(route: road, session: session, generation: RouteGeneration(0)))
            for (t, x) in stride(from: 0.0, through: 180, by: 10).enumerated() { _ = e.update(fix(x, 4, accuracy: accuracy, t: t)) }
            for (t, x) in [178.0, 170].enumerated() {
                var after = fix(x, 11, accuracy: accuracy, t: 20 + t)
                after.course = course
                _ = e.update(after)
            }
            return e.progressMetres
        }
        #expect(try progress(course: nil) < 200, "the position alone can't tell")
        #expect(abs(try progress(course: 268) - 250) < 5)
        #expect(try progress(course: 95) < 200, "still on the way to it")
    }

    /// A ghat road whose line on the map lies well beside the real one.
    @Test(arguments: [13.0, 16]) func aMapLineBesideTheRoadNeverSkipsToTheStretchBelow(beside: Double) throws {
        let legs = (0..<4).flatMap { leg in leg.isMultiple(of: 2) ? [at(0, Double(leg) * 25), at(300, Double(leg) * 25)] : [at(300, Double(leg) * 25), at(0, Double(leg) * 25)] }
        let e = try #require(GuidanceEngine(route: PlannedRoute(steps: [PlannedStep(points: legs, instructions: "")], expectedTravelSeconds: 120),
                                            session: session, generation: RouteGeneration(0)))
        for (t, x) in stride(from: 5.0, through: 280, by: 8).enumerated() {
            var here = fix(x, beside, accuracy: 5, t: t)
            (here.course, here.speed) = (90, 8)
            _ = e.update(here)
            #expect(abs(e.progressMetres - x) < 15, "at \(x) m")
        }
    }

    /// At walking pace there is no direction of travel, and a poor position alone can't tell the two sides apart.
    @Test func aSlowHairpinShowsInTheDistanceRidden() throws {
        let road = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(200, 0), at(200, 20), at(0, 20)], instructions: "")], expectedTravelSeconds: 60)
        func behind(measuresSpeed: Bool) throws -> Double {
            let e = try #require(GuidanceEngine(route: road, session: session, generation: RouteGeneration(0)))
            var worst = 0.0
            for t in 0...180 {
                let ridden = Double(t) * 2, x = ridden <= 200 ? ridden : ridden < 220 ? 200 : 420 - ridden, y = min(max(ridden - 200, 0), 20)
                var here = fix(x - 10, y * 0.8 + 2, accuracy: 24, t: t)
                here.speed = measuresSpeed ? 2 : nil
                _ = e.update(here)
                worst = max(worst, ridden - e.progressMetres)
            }
            return worst
        }
        #expect(try behind(measuresSpeed: false) > 55)
        #expect(try behind(measuresSpeed: true) < 45)
    }

    @Test func standingStillGoesNowhereHoweverLongAndWhereverThePositionDrifts() throws {
        let road = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(200, 0), at(200, 20), at(0, 20)], instructions: "")], expectedTravelSeconds: 60)
        let e = try #require(GuidanceEngine(route: road, session: session, generation: RouteGeneration(0)))
        for t in 0...300 {
            var here = fix(150 + 8 * sin(Double(t) / 9), 6 * cos(Double(t) / 7), accuracy: 12, t: t)
            here.speed = 0
            _ = e.update(here)
        }
        #expect(e.progressMetres < 170)
    }

    @Test func insideCornerDriftDoesNotHoldTheTurn() throws {
        let route = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 200)], instructions: "Turn right"),
                                         PlannedStep(points: [at(0, 200), at(400, 200)], instructions: "Arrive")], expectedTravelSeconds: 60)
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        for t in 0...3 { _ = e.update(fix(0, 164 + 8 * Double(t), t: t)) }
        for t in 4...9 {
            var sample = fix(4 + 8 * Double(t - 4), 190 + Double(t), accuracy: 7, t: t)
            sample.course = 89
            sample.speed = 8
            _ = e.update(sample)
        }
        #expect(e.progressMetres > 235)
    }

    @Test func stoppedAtTheStartAfterAGap() throws {
        let points = [at(0, 0), at(0, 1000), at(1000, 1000), at(1000, 0), at(0, 0)]
        let route = PlannedRoute(steps: [PlannedStep(points: points, instructions: "Arrive")], expectedTravelSeconds: 300)
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        _ = e.update(fix(0, 4, t: 0))
        var parked = fix(12, 1, accuracy: 8, t: 150)
        parked.speed = 0
        #expect(e.update(parked).snapshot.state != .arrived)
    }

    @Test func aLongTunnelCanStillBeMatched() throws {
        let route = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 5000)], instructions: "Arrive")], expectedTravelSeconds: 240)
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        _ = e.update(fix(0, 10, t: 0))
        _ = e.update(fix(0, 3200, t: 150))
        #expect(e.progressMetres > 3190)
    }

    @Test func aCornerSharperThanARightAngleIsBehindAtOnce() throws {
        let road = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 200)], instructions: "Turn sharp right onto A"),
                                        PlannedStep(points: [at(0, 200), at(306, -57)], instructions: "Arrive")], expectedTravelSeconds: 60)
        let e = try #require(GuidanceEngine(route: road, session: session, generation: RouteGeneration(0)))
        for (t, y) in stride(from: 8.0, through: 190, by: 14).enumerated() { _ = e.update(fix(0, y, t: t)) }
        #expect(abs(e.progressMetres - 190) < 1)
        var after = fix(10.7, 191, t: 14)
        after.course = 130
        #expect(e.update(after).snapshot.step?.maneuver == .arrival, "\(e.progressMetres)")
    }

    /// As in a car park beside the road where the route begins.
    @Test func noTurnIsShownBeforeTheRiderHasReachedTheRoute() {
        let e = engine
        for t in 0...1 {
            let update = e.update(fix(90, 0, t: t))
            #expect(update.snapshot.state == .active && update.snapshot.step == nil && !update.requestReroute, "\(t) s")
            #expect(update.snapshot.measurementAt == MonotonicInstant(offset: .seconds(t)))
        }
        #expect(e.update(fix(20, 0, t: 2)).snapshot.step?.maneuver == .turnRight)
    }

    @Test func aNewRouteIsTakenOverOnlyWhereTheRiderIsNotOnIt() {
        let old = engine
        _ = old.update(fix(0, 200, t: 0))
        for t in 1...3 { _ = old.update(fix(200, 250, t: t)) }
        let reached = engine
        reached.takeOver(from: old, at: at(0, 300))
        #expect(reached.update(fix(0, 310, t: 4)).snapshot.step?.maneuver == .turnRight, "on it, though past its beginning")
        // The answer took 20 seconds; the request that led to it is what counts.
        let missed = engine
        missed.takeOver(from: old, at: at(200, 250), askedAt: MonotonicInstant(offset: .seconds(3)))
        #expect(missed.update(fix(200, 250, t: 23)).requestReroute)
        #expect(!missed.update(fix(200, 250, t: 24)).requestReroute)
    }

    @Test func aStrangeTimeLeftIsIgnored() throws {
        let e = engine
        for (seconds, along) in [(Double.nan, 0.0), (100, .nan), (100, -500), (-1, 0), (.infinity, 0)] { e.setSecondsLeft(seconds, from: along) }
        #expect(e.update(fix(0, 0, t: 0)).snapshot.remainingSeconds == 260)
    }

    /// No position in the first bend; the next one is nearer to the road after the second.
    @Test(arguments: [1, 12])
    func aStretchBelowIsNotTheOneBeingRidden(secondsWithoutGPS: Int) throws {
        let road = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(200, 0), at(200, 40), at(0, 40), at(0, 80), at(200, 80)], instructions: "")],
                                expectedTravelSeconds: 90)
        func progress(course: Double?) throws -> Double {
            let e = try #require(GuidanceEngine(route: road, session: session, generation: RouteGeneration(0)))
            for (t, x) in stride(from: 0.0, through: 180, by: 10).enumerated() { _ = e.update(fix(x, 0, t: t)) }
            var after = fix(100, 62, accuracy: 12, t: 18 + secondsWithoutGPS)
            after.course = course
            _ = e.update(after)
            return e.progressMetres
        }
        #expect(abs(try progress(course: 268) - 340) < 5)
        #expect(try progress(course: nil) > 500, "the position alone points to the other one")
    }

    @Test func aStepWithoutALineMovesNoTurn() throws {
        let route = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 100)], instructions: "Turn right onto A"), PlannedStep(points: [], instructions: ""),
                                         PlannedStep(points: [at(0, 100), at(200, 100)], instructions: "Arrive")], expectedTravelSeconds: 60)
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        #expect(e.maneuvers.map(\.maneuver) == [.turnRight, .arrival] && e.maneuvers.map { Int($0.along.rounded()) } == [100, 300])
    }

    @Test func arrivalIsStickyAndPoorFixesAreNoLocation() {
        let e = engine
        #expect(e.update(fix(0, 100, accuracy: -1, t: 0)).snapshot.state == .noLocation)
        #expect(e.update(fix(0, 100, accuracy: 80, t: 1)).snapshot.state == .noLocation)
        _ = e.update(fix(0, 400, t: 2))
        _ = e.update(fix(300, 500, t: 3))
        _ = e.update(fix(400, 700, t: 4))
        #expect(e.update(fix(400, 880, t: 5)).snapshot.state == .arrived)
        #expect(e.update(fix(0, 0, t: 6)).snapshot.state == .arrived)
    }

    @Test func roundaboutRouteGetsDirection() throws {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 300)], instructions: "At the roundabout, take the 2nd exit onto Ring Road"),
            PlannedStep(points: [at(0, 300), at(-15, 315), at(0, 330), at(0, 500)],
                        instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 60)
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        #expect(e.maneuvers.first?.maneuver == .roundaboutClockwise)
        #expect(e.maneuvers.first?.roundaboutDirection == .straight)
        #expect(e.maneuvers.first?.road == "Ring Road")
    }

    @Test func rejectsDegenerateRoutes() {
        #expect(GuidanceEngine(route: PlannedRoute(steps: [], expectedTravelSeconds: 10),
                               session: session, generation: RouteGeneration(0)) == nil)
        #expect(GuidanceEngine(route: PlannedRoute(steps: [PlannedStep(points: [at(0, 0)], instructions: "")],
                                                   expectedTravelSeconds: 10),
                               session: session, generation: RouteGeneration(0)) == nil)
    }

    @Test func replayDrivesDashboardAndOldRouteCannotResurrect() throws {
        let clock = ManualClock()
        let transport = FakeTransport()
        let c = SessionCoordinator(clock: clock)
        let pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withoutResponse, statusWriteMode: nil, maximumWriteLength: 182))
        c.linkReady(pump)
        c.beginSession(session)
        let first = try #require(GuidanceEngine(route: cityRoute, session: session, generation: c.generation))

        var trace: [(Double, Double)] = (0...50).map { (0, Double($0) * 10) }
        trace += (1...40).map { (Double($0) * 10, 500) }
        trace += (1...40).map { (400, 500 + Double($0) * 10) }
        for (x, y) in trace {
            clock.advance(by: .seconds(1))
            c.receive(first.update(LocationFix(coordinate: at(x, y), horizontalAccuracy: 5, observedAt: clock.now)).snapshot)
        }
        let icons = Set(transport.navigationWrites.compactMap { TbtFrameSummary(frame: $0)?.icon })
        for icon in [ClusterIcon.turnRight, ClusterIcon.turnRight + 32, ClusterIcon.turnLeft,
                     ClusterIcon.turnLeft + 32, ClusterIcon.destinationReached] {
            #expect(icons.contains(icon), "icon \(icon)")
        }

        c.replaceRoute()
        let stale = first.update(LocationFix(coordinate: at(400, 899), horizontalAccuracy: 5, observedAt: clock.now))
        #expect(c.receive(stale.snapshot) == .failure(.obsoleteGeneration))
    }
}

@Suite("Guidance engine GPS gaps")
struct GuidanceGapTests {
    @Test func tunnelGapDoesNotLookLikeLeavingTheRoute() throws {
        let e = try #require(GuidanceEngine(route: cityRoute, session: SessionID(), generation: RouteGeneration(0)))
        _ = e.update(LocationFix(coordinate: at(0, 50), horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .seconds(0))))
        let out = e.update(LocationFix(coordinate: at(300, 500), horizontalAccuracy: 5,
                                       observedAt: MonotonicInstant(offset: .seconds(40))))
        #expect(out.snapshot.state == .active)
        #expect(out.snapshot.step?.maneuver == .turnLeft)
    }
}
