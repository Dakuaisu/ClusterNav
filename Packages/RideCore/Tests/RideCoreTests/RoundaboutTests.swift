import Foundation
import Testing
@testable import RideCore

/// Synthetic roundabouts laid out the way Apple Maps returns them: the step with the
/// roundabout instruction runs along the approach and around the ring and ends where
/// the route leaves it; the next step starts on the exit road.
func roundaboutRoute(radius: Double, sweep: Double, instructions: String = "At the traffic circle, take the second exit onto Exit Road",
                     exitRoad: Double = 200, approachTurn: Double = 0, drivingSide: DrivingSide = .left) -> PlannedRoute {
    let mirror = drivingSide == .left ? 1.0 : -1.0
    func p(_ x: Double, _ y: Double) -> Coordinate { at(mirror * x, y) }
    // Approach heading north into the bottom of a ring centred on the origin.
    var leg: [Coordinate] = []
    let bend = approachTurn * .pi / 180
    let start = (x: -sin(bend) * 300, y: -radius - cos(bend) * 300)
    for i in 0...30 { leg.append(p(start.x + (0 - start.x) * Double(i) / 30, start.y + (-radius - start.y) * Double(i) / 30)) }
    // Clockwise (for left-hand traffic) from 6 o'clock by `sweep` degrees.
    var theta = -90.0
    let end = -90.0 - sweep
    while theta > end {
        theta -= 3
        let t = max(theta, end) * .pi / 180
        leg.append(p(radius * cos(t), radius * sin(t)))
    }
    let t = end * .pi / 180
    let exitPoint = (x: radius * cos(t), y: radius * sin(t))
    let out = [p(exitPoint.x, exitPoint.y), p(exitPoint.x + cos(t) * exitRoad, exitPoint.y + sin(t) * exitRoad)]
    return PlannedRoute(steps: [
        PlannedStep(points: [leg[0]], instructions: ""),
        PlannedStep(points: leg, instructions: instructions),
        PlannedStep(points: out, instructions: "Arrive at the destination"),
    ], expectedTravelSeconds: 120)
}

@Suite("Roundabout exits from the map")
struct RoundaboutTests {
    let session = SessionID()

    @Test func changingSidesUpdatesTheBendsExcludedByTheRing() throws {
        var route = roundaboutRoute(radius: 40, sweep: 180)
        route.steps.removeFirst()
        route.steps[0].points.removeFirst(30)
        for i in 1...20 {
            let angle = Double(i) * .pi / 60
            route.steps[0].points.append(at(100 * sin(angle), -60 + 100 * cos(angle)))
        }
        route.steps[1].points = [try #require(route.steps[0].points.last), at(250, 90)]
        let e = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0),
                                           configuration: .init(drivingSide: .right)))
        _ = e.bends
        e.setDrivingSide(.left)
        let fresh = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        #expect(e.bends == fresh.bends)
    }

    func plan(_ route: PlannedRoute, side: DrivingSide = .left) throws -> GuidanceEngine.PlannedManeuver {
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0),
                                                 configuration: GuidanceEngineConfiguration(drivingSide: side)))
        return try #require(engine.maneuvers.first { $0.maneuver == .roundaboutClockwise || $0.maneuver == .roundaboutCounterClockwise })
    }

    @Test(arguments: [15.0, 40.0, 70.0])
    func everyExitDirectionOnRingsOfAnySize(radius: Double) throws {
        let expected: [(Double, RoundaboutDirection)] = [
            (45, .sharpLeft), (90, .left), (135, .slightLeft), (180, .straight),
            (225, .slightRight), (270, .right), (315, .sharpRight),
        ]
        for (sweep, direction) in expected {
            let m = try plan(roundaboutRoute(radius: radius, sweep: sweep))
            #expect(m.maneuver == .roundaboutClockwise)
            #expect(m.roundaboutDirection == direction, "radius \(radius) m, sweep \(sweep)°: got \(String(describing: m.roundaboutDirection))")
        }
    }

    /// A new route is often asked for on the ring itself, after the exit was missed.
    @Test(arguments: [0.0, 1, 12, 40, 70])
    func aRouteThatBeginsOnTheRingStillHasADirection(skipped: Double) throws {
        for (radius, sweep) in [(30.0, 180.0), (30, 270), (50, 180)] {
            var route = roundaboutRoute(radius: radius, sweep: sweep)
            let line = try #require(RouteLine(points: route.steps[1].points)), entry = 300 + skipped
            guard line.length - entry > 25 else { continue }
            route.steps[1].points = line.ahead(from: entry, metres: line.length)
            route.steps[0].points = [route.steps[1].points[0]]
            for instructions in ["At the traffic circle, take the second exit onto Exit Road", ""] {
                route.steps[1].instructions = instructions
                let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
                let first = try #require(engine.maneuvers.first)
                if !instructions.isEmpty { #expect(first.roundaboutDirection != nil, "\(radius) m, \(skipped) m in: \(first)") }
                #expect(first.maneuver != .unsupported, "\(radius) m, \(skipped) m in, '\(instructions)': \(first)")
            }
        }
    }

    @Test func countdownEndsAtTheEntryAndTheRoundaboutLastsUntilTheExit() throws {
        let radius = 50.0
        let route = roundaboutRoute(radius: radius, sweep: 180)
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        func step(_ x: Double, _ y: Double, _ t: Int) -> GuidanceStep? {
            engine.update(LocationFix(coordinate: at(x, y), horizontalAccuracy: 5,
                                      observedAt: MonotonicInstant(offset: .seconds(t)))).snapshot.step
        }
        let approaching = try #require(step(0, -radius - 100, 1))
        #expect(approaching.maneuver == .roundaboutClockwise)
        #expect(abs(approaching.distanceMetres - 100) <= 6, "counts down to the entry, not the exit 157 m round the ring")
        #expect(approaching.roundaboutPhase == "entry")
        let angle = try #require(approaching.roundaboutAngleDegrees)
        let inRing = try #require(step(-radius, 0, 10))
        #expect(inRing.maneuver == .roundaboutClockwise && abs(inRing.distanceMetres - 79) <= 3,
                "still the roundabout, counting down the remaining arc to the exit")
        #expect(inRing.roundaboutPhase == "exit")
        #expect(inRing.roundaboutAngleDegrees == angle)
        let after = try #require(step(0, radius + 30, 20))
        #expect(after.maneuver == .arrival)
        #expect(after.roundaboutPhase == nil && after.roundaboutAngleDegrees == nil)
    }

    @Test func entryExitJitterAndVoiceKeepOneManeuver() throws {
        let radius = 120.0
        let engine = try #require(GuidanceEngine(route: roundaboutRoute(radius: radius, sweep: 180),
                                                 session: session, generation: RouteGeneration(0)))
        var voice = VoicePromptPlanner()
        func sample(_ x: Double, _ y: Double, _ t: Int) -> NavigationSnapshot {
            engine.update(LocationFix(coordinate: at(x, y), horizontalAccuracy: 5,
                                      observedAt: MonotonicInstant(offset: .seconds(t)))).snapshot
        }
        let approach = sample(0, -radius - 280, 0)
        let original = try #require(approach.step)
        #expect(original.distanceMetres > 250 && original.distanceMetres <= 300)
        #expect(voice.prompt(for: approach) != nil)
        let near = sample(0, -radius - 50, 10)
        #expect(voice.prompt(for: near)?.hasPrefix("Now,") == true)
        let entry = sample(0, -radius, 20)
        #expect(entry.step?.distanceMetres == 0, "the geometric entrance must not jump to the exit")
        #expect(entry.step?.roundaboutPhase == "entry")
        #expect(voice.prompt(for: entry) == nil)
        let jitter = sample(0, -radius - 2, 21)
        #expect(jitter.step?.distanceMetres == 0)
        #expect(voice.prompt(for: jitter) == nil)
        let justInside = sample(-radius * sin(1 / radius), -radius * cos(1 / radius), 22)
        #expect(justInside.step?.distanceMetres == 0, "small rounding past the entrance is not a reset")
        #expect(justInside.step?.roundaboutPhase == "entry")
        #expect(voice.prompt(for: justInside) == nil)
        let middle = sample(-radius, 0, 30)
        let middleStep = try #require(middle.step)
        #expect(abs(middleStep.distanceMetres - Int(.pi * radius / 2)) <= 3)
        #expect(middleStep.sequence == original.sequence && middleStep.maneuver == original.maneuver)
        #expect(middleStep.roundaboutDirection == original.roundaboutDirection && middleStep.roadText == original.roadText)
        #expect(voice.prompt(for: middle) == nil, "the reset must not repeat a distance-stage prompt")
        let back = sample(-radius * cos(0.02), -radius * sin(0.02), 31)
        #expect(back.step?.distanceMetres == middleStep.distanceMetres)
        #expect(voice.prompt(for: back) == nil)
        let nearExit = sample(-radius * sin(0.1), radius * cos(0.1), 40)
        #expect(abs((nearExit.step?.distanceMetres ?? -100) - 12) <= 3)
        #expect(voice.prompt(for: nearExit) == nil)
        let almostExit = sample(-radius * sin(0.8 / radius), radius * cos(0.8 / radius), 41)
        #expect(almostExit.step?.sequence == original.sequence && almostExit.step?.distanceMetres == 1)
        #expect(voice.prompt(for: almostExit) == nil)
        let exit = sample(0, radius, 42)
        #expect(exit.step?.sequence == original.sequence && exit.step?.distanceMetres == 0)
        #expect(exit.step?.roundaboutPhase == "exit")
        #expect(voice.prompt(for: exit) == nil)
        let after = sample(0, radius + 5, 43)
        #expect(after.step?.maneuver == .arrival && after.step?.sequence != original.sequence)
    }

    @Test func skippedEntryImmediatelyCountsDownToExit() throws {
        let radius = 50.0
        let engine = try #require(GuidanceEngine(route: roundaboutRoute(radius: radius, sweep: 180),
                                                 session: session, generation: RouteGeneration(0)))
        func sample(_ x: Double, _ y: Double, _ t: Int) -> GuidanceStep? {
            engine.update(LocationFix(coordinate: at(x, y), horizontalAccuracy: 5,
                                      observedAt: MonotonicInstant(offset: .seconds(t)))).snapshot.step
        }
        let approach = try #require(sample(0, -radius - 40, 0))
        let middle = try #require(sample(-radius, 0, 10))
        #expect(middle.sequence == approach.sequence && abs(middle.distanceMetres - 79) <= 3)
        #expect(approach.roundaboutPhase == "entry" && middle.roundaboutPhase == "exit")
    }

    @Test func roundaboutWithoutDistinctEntryCountsDownNormally() throws {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0), at(0, 300)], instructions: "At the roundabout, take the second exit"),
            PlannedStep(points: [at(0, 300), at(0, 500)], instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 60)
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        let planned = try #require(engine.maneuvers.first)
        #expect(planned.countdownAlong == planned.along)
        let snapshot = engine.update(LocationFix(coordinate: at(0, 250), horizontalAccuracy: 5,
                                                  observedAt: MonotonicInstant(offset: .seconds(1)))).snapshot
        #expect(snapshot.step?.maneuver == .roundaboutClockwise && snapshot.step?.distanceMetres == 50)
        #expect(snapshot.step?.roundaboutPhase == nil)
        #expect(snapshot.step?.roundaboutAngleDegrees == 0)
    }

    @Test func roundaboutWithoutMeasurableExitBearingHasNoDiagnostics() throws {
        let route = roundaboutRoute(radius: 40, sweep: 180, exitRoad: 0.5)
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        let snapshot = engine.update(LocationFix(coordinate: at(0, -140), horizontalAccuracy: 5,
                                                  observedAt: MonotonicInstant(offset: .seconds(1)))).snapshot
        let step = try #require(snapshot.step)
        #expect(step.maneuver == .roundaboutClockwise)
        #expect(step.roundaboutAngleDegrees == nil && step.roundaboutPhase == nil)
    }

    @Test func diagnosticsKeepTheMeasuredAngleWhenTextOverridesDirection() throws {
        let route = roundaboutRoute(radius: 40, sweep: 225,
                                    instructions: "At the traffic circle, turn left onto Exit Road")
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        let snapshot = engine.update(LocationFix(coordinate: at(0, -140), horizontalAccuracy: 5,
                                                  observedAt: MonotonicInstant(offset: .seconds(1)))).snapshot
        let step = try #require(snapshot.step)
        #expect(step.roundaboutDirection == .left)
        let angle = try #require(step.roundaboutAngleDegrees)
        #expect(abs(angle - 45) < 1)
    }

    @Test func roundaboutDiagnosticsDoNotAffectEquality() {
        let original = GuidanceStep(maneuver: .roundaboutClockwise, distanceMetres: 50)
        #expect(original.roundaboutAngleDegrees == nil && original.roundaboutPhase == nil)
        var annotated = original
        annotated.roundaboutAngleDegrees = 45
        annotated.roundaboutPhase = "entry"
        #expect(annotated == original)
        annotated.distanceMetres = 49
        #expect(annotated != original)
    }

    @Test func applesWordingWinsWhenItIsExplicit() throws {
        let continueStraight = try plan(roundaboutRoute(radius: 40, sweep: 215,
                                                        instructions: "At the traffic circle, continue onto Jan Marg"))
        #expect(continueStraight.roundaboutDirection == .straight)
        let turnLeft = try plan(roundaboutRoute(radius: 40, sweep: 225,
                                                instructions: "At the traffic circle, turn left onto Rajesh Pilot Marg"))
        #expect(turnLeft.roundaboutDirection == .left, "geometry said right, the text says left")
        let turnRightSlight = try plan(roundaboutRoute(radius: 40, sweep: 225,
                                                       instructions: "At the traffic circle, turn right onto Uttar Marg"))
        #expect(turnRightSlight.roundaboutDirection == .slightRight, "measured direction kept when on the stated side")
    }

    @Test func exitNumberIsReadFromTheText() throws {
        #expect(try plan(roundaboutRoute(radius: 40, sweep: 180)).exitNumber == 2)
        #expect(ManeuverClassifier.cues("At the roundabout, take the 3rd exit onto MG Road").exit == 3)
        #expect(ManeuverClassifier.cues("At the traffic circle, take the fifth exit onto Kushak Road").exit == 5)
        #expect(ManeuverClassifier.cues("At the traffic circle, continue onto Jan Marg").exit == nil)
    }

    @Test func shortExitRoadAndAngledApproachStillWork() throws {
        #expect(try plan(roundaboutRoute(radius: 40, sweep: 90, exitRoad: 12)).roundaboutDirection == .left)
        #expect(try plan(roundaboutRoute(radius: 40, sweep: 270, approachTurn: 20)).roundaboutDirection == .right)
    }

    @Test func shortExitDirectionDoesNotIncludeTheNextTurn() throws {
        var route = roundaboutRoute(radius: 40, sweep: 180, exitRoad: 4)
        route.steps[2].instructions = "Turn right onto Next Road"
        route.steps.append(PlannedStep(points: [at(0, 44), at(100, 44)], instructions: "Arrive at the destination"))
        let maneuver = try plan(route)
        #expect(maneuver.roundaboutDirection == .straight)
        #expect(ManeuverMapper.roundaboutExit(for: maneuver.maneuver, direction: maneuver.roundaboutDirection) == 4)
    }

    @Test func rightHandTrafficCirculatesTheOtherWay() throws {
        let m = try plan(roundaboutRoute(radius: 40, sweep: 270, drivingSide: .right), side: .right)
        #expect(m.maneuver == .roundaboutCounterClockwise && m.roundaboutDirection == .left)
    }
}
