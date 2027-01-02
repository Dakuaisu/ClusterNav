import Foundation
import Testing
@testable import RideCore

@Suite("Voice prompts")
struct VoicePromptTests {
    let session = SessionID()

    @Test func anEarlyCueDoesNotReplaceTheEssentialOne() {
        var planner = VoicePromptPlanner(style: .detailed)
        #expect(planner.prompt(for: active(.turnRight, 1_000)) != nil)
        planner.style = .essential
        #expect(planner.prompt(for: active(.turnRight, 150)) != nil)
    }

    @Test func consecutiveArrivalsCanBelongToDifferentRoutes() {
        var planner = VoicePromptPlanner()
        var arrival = state(.arrived)
        #expect(planner.prompt(for: arrival) != nil)
        arrival.generation = RouteGeneration(1)
        #expect(planner.prompt(for: arrival) != nil)
    }

    func active(_ maneuver: Maneuver, _ metres: Int, road: String? = "MG Road", generation: Int = 0,
                direction: RoundaboutDirection? = nil, sequence: Int? = nil) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(generation), observedAt: MonotonicInstant(offset: .zero),
                           state: .active,
                           step: GuidanceStep(maneuver: maneuver, roundaboutDirection: direction, distanceMetres: metres,
                                              roadText: road, sequence: sequence),
                           remainingMetres: 5_000, remainingSeconds: 600)
    }

    func state(_ s: NavigationState) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: MonotonicInstant(offset: .zero), state: s)
    }

    /// Essential speaks one nearby turn, without road names, and keeps the following turn.
    @Test func essentialAnnouncesOneTurnAndKeepsItsChain() throws {
        let style = try #require(VoiceStyle(rawValue: "essential"))
        var planner = VoicePromptPlanner(style: style)
        var turn = active(.turnLeft, 201)
        turn.followingStep = GuidanceStep(maneuver: .turnRight, distanceMetres: 40, roadText: "Park Road")
        #expect(planner.prompt(for: turn) == nil)
        turn.step?.distanceMetres = 200
        #expect(planner.prompt(for: turn) == "In 200 metres, turn left, then turn right.")
        turn.step?.distanceMetres = 40
        #expect(planner.prompt(for: turn) == nil)
        #expect(planner.prompt(for: active(.straight, 2_000)) == nil)
    }

    /// Starting close says now, while safety and arrival state changes remain audible.
    @Test func essentialKeepsCloseTurnsAndStatusChanges() throws {
        let style = try #require(VoiceStyle(rawValue: "essential"))
        var planner = VoicePromptPlanner(style: style)
        #expect(planner.prompt(for: active(.turnRight, 60)) == "Now, turn right.")
        #expect(planner.prompt(for: state(.rerouting)) == "Rerouting.")
        #expect(planner.prompt(for: state(.noLocation)) == "GPS signal lost.")
        #expect(planner.prompt(for: state(.arrived)) == "You have arrived.")
    }

    @Test func announcesEachStageOnceAsTheTurnApproaches() {
        var planner = VoicePromptPlanner()
        let spoken = [2_000, 1_150, 1_100, 800, 290, 250, 120, 55, 20].compactMap { planner.prompt(for: active(.turnLeft, $0)) }
        #expect(spoken == ["In 1.2 kilometres, turn left onto MG Road.",
                           "In 300 metres, turn left onto MG Road.",
                           "Now, turn left onto MG Road."])
    }

    @Test func newStepResetsStagesAndStartingCloseSkipsFarStages() {
        var planner = VoicePromptPlanner()
        _ = planner.prompt(for: active(.turnLeft, 40))
        #expect(planner.prompt(for: active(.turnRight, 150, road: "Queens Road")) == "In 150 metres, turn right onto Queens Road.")
        #expect(planner.prompt(for: active(.turnRight, 140, road: "Queens Road")) == nil)
    }

    @Test func identicalTurnsInARowAreBothAnnounced() {
        var planner = VoicePromptPlanner()
        let first = [250, 40].compactMap { planner.prompt(for: active(.turnLeft, $0, road: nil, sequence: 1)) }
        let second = [280, 30].compactMap { planner.prompt(for: active(.turnLeft, $0, road: nil, sequence: 2)) }
        #expect(first == ["In 250 metres, turn left.", "Now, turn left."])
        #expect(second == ["In 300 metres, turn left.", "Now, turn left."])
    }

    @Test func engineNumbersIdenticalTurnsApart() throws {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0)], instructions: ""),
            PlannedStep(points: [at(0, 0), at(0, 300)], instructions: "Turn left"),
            PlannedStep(points: [at(0, 300), at(-200, 300)], instructions: "Turn left"),
            PlannedStep(points: [at(-200, 300), at(-200, 100)], instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 200)
        let engine = try #require(GuidanceEngine(route: route, session: session, generation: RouteGeneration(0)))
        func step(_ x: Double, _ y: Double, _ t: Int) -> GuidanceStep? {
            engine.update(LocationFix(coordinate: at(x, y), horizontalAccuracy: 5,
                                      observedAt: MonotonicInstant(offset: .seconds(t)))).snapshot.step
        }
        let before = try #require(step(0, 100, 1))
        let after = try #require(step(-100, 300, 2))
        #expect(before.maneuver == .turnLeft && after.maneuver == .turnLeft)
        #expect(before.roadText == nil && after.roadText == nil)
        #expect(before.sequence != after.sequence)
    }

    @Test func rerouteGenerationIsANewStep() {
        var planner = VoicePromptPlanner()
        _ = planner.prompt(for: active(.turnLeft, 250))
        #expect(planner.prompt(for: active(.turnLeft, 240, generation: 1)) == "In 250 metres, turn left onto MG Road.")
    }

    @Test func statesAreAnnouncedOncePerEpisode() {
        var planner = VoicePromptPlanner()
        #expect(planner.prompt(for: state(.rerouting)) == "Rerouting.")
        #expect(planner.prompt(for: state(.rerouting)) == nil)
        #expect(planner.prompt(for: state(.noLocation)) == "GPS signal lost.")
        _ = planner.prompt(for: active(.turnLeft, 5_000))
        #expect(planner.prompt(for: state(.rerouting)) == "Rerouting.")
        #expect(planner.prompt(for: state(.arrived)) == "You have arrived.")
        #expect(planner.prompt(for: state(.arrived)) == nil)
    }

    private func state(_ state: NavigationState, at second: Int) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: MonotonicInstant(offset: .seconds(second)), state: state)
    }

    /// Its accuracy goes just above and below what counts as a position, once a second.
    @Test func aPositionThatComesAndGoesIsNotNewsEverySecond() {
        var planner = VoicePromptPlanner()
        let offRoute = (0..<120).compactMap { planner.prompt(for: state($0.isMultiple(of: 2) ? .rerouting : .noLocation, at: $0)) }
        #expect(offRoute == ["Rerouting.", "GPS signal lost."])
        planner = VoicePromptPlanner()
        let onRoute = (0..<120).compactMap { second -> String? in
            var here = active(.turnLeft, 5_000)
            here.observedAt = MonotonicInstant(offset: .seconds(second))
            return planner.prompt(for: second.isMultiple(of: 3) ? state(.noLocation, at: second) : here)
        }
        #expect(onRoute == ["GPS signal lost."])
        for second in 120...134 { #expect(planner.prompt(for: state(.rerouting, at: second)) == (second == 120 ? "Rerouting." : nil)) }
        #expect(planner.prompt(for: state(.noLocation, at: 135)) == "GPS signal lost.", "after a quarter of a minute it is another tunnel")
    }

    @Test func whatIsAlmostReachedIsNotFiftyMetresAway() {
        let planner = VoicePromptPlanner()
        #expect(planner.repeatPrompt(for: active(.turnLeft, 10)) == "Now, turn left onto MG Road.")
        #expect(planner.repeatPrompt(for: active(.turnLeft, 30)) == "In 50 metres, turn left onto MG Road.")
        #expect(RouteRehearsal.cue(for: GuidanceStep(maneuver: .turnRight, distanceMetres: 0), style: .detailed) == "Now, turn right.")
        var spoken = VoicePromptPlanner()
        #expect(spoken.prompt(for: active(.arrival, 40, road: nil)) == "You are arriving at your destination.")
    }

    @Test func approachingAndConfirmedArrivalHaveDifferentSpeech() {
        var planner = VoicePromptPlanner()
        #expect(planner.prompt(for: active(.arrival, 200, road: nil)) == "In 200 metres, you will arrive at your destination.")
        #expect(planner.prompt(for: state(.arrived, at: 1)) == "You have arrived.")
    }

    @Test func anotherExitOfTheSameRoundaboutIsAnotherTurn() {
        var planner = VoicePromptPlanner()
        var second = active(.roundaboutClockwise, 250, road: nil, direction: .right, sequence: nil), third = second
        second.step?.roundaboutExit = 2
        third.step?.roundaboutExit = 3
        #expect(planner.prompt(for: second)?.contains("second exit") == true && planner.prompt(for: third)?.contains("third exit") == true)
    }

    @Test func straightAndUnsupportedStaySilentNearTheTurn() {
        var planner = VoicePromptPlanner()
        #expect(planner.prompt(for: active(.straight, 2_400, road: nil)) == "Continue straight for 2.4 kilometres.")
        #expect(planner.prompt(for: active(.straight, 50, road: nil)) == nil)
        #expect(planner.prompt(for: active(.unsupported, 50)) == nil)
    }

    @Test func roundaboutsAndArrivalPhrases() {
        var planner = VoicePromptPlanner()
        #expect(planner.prompt(for: active(.roundaboutClockwise, 280, road: "Ring Road", direction: .straight))
                == "In 300 metres, at the roundabout, go straight on, towards Ring Road.")
        #expect(planner.prompt(for: active(.arrival, 200, road: nil)) == "In 200 metres, you will arrive at your destination.")
        var withExit = active(.roundaboutClockwise, 50, road: "Jan Marg", direction: .right)
        withExit.step?.roundaboutExit = 3
        #expect(VoicePromptPlanner().repeatPrompt(for: withExit)
                == "In 50 metres, at the roundabout, take the third exit, to the right, towards Jan Marg.")
        #expect(VoicePromptPlanner.spoken(1_000) == "1 kilometre")
        #expect(VoicePromptPlanner.spoken(980) == "1 kilometre" && VoicePromptPlanner.spoken(970, in: .spanish) == "950 metros")
        #expect(VoicePromptPlanner.spoken(20) == "50 metres")
    }
}
