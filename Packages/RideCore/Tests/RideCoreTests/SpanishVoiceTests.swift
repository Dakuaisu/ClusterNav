import Testing
@testable import RideCore

@Suite("Spoken in Spanish")
struct SpanishVoiceTests {
    private func snapshot(_ step: GuidanceStep, then next: GuidanceStep? = nil) -> NavigationSnapshot {
        NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0), observedAt: MonotonicInstant(offset: .zero), state: .active,
                           step: step, remainingMetres: 5_000, remainingSeconds: 600, followingStep: next)
    }

    private func turn(_ maneuver: Maneuver, _ metres: Int = 300, road: String? = nil, exit: Int? = nil,
                      to direction: RoundaboutDirection? = nil) -> GuidanceStep {
        GuidanceStep(maneuver: maneuver, roundaboutExit: exit, roundaboutDirection: direction, distanceMetres: metres, roadText: road, sequence: 1)
    }

    /// Essential keeps the chained direction in the chosen language without road names.
    @Test func essentialSpeaksOneSpanishCue() throws {
        let style = try #require(VoiceStyle(rawValue: "essential"))
        var planner = VoicePromptPlanner(style: style, language: .spanish)
        var current = snapshot(turn(.turnLeft, 200, road: "Calle Mayor"), then: turn(.turnRight, 40))
        #expect(planner.prompt(for: current) == "En 200 metros, gira a la izquierda, y luego gira a la derecha.")
        current.step?.distanceMetres = 40
        #expect(planner.prompt(for: current) == nil)
    }

    @Test func everyStageIsSpoken() {
        var planner = VoicePromptPlanner(language: .spanish)
        let spoken = [1_150, 290, 40].compactMap { planner.prompt(for: snapshot(turn(.turnLeft, $0, road: "Calle Mayor"), then: turn(.turnRight, 60))) }
        #expect(spoken == ["En 1,2 kilómetros, gira a la izquierda por Calle Mayor.",
                           "En 300 metros, gira a la izquierda por Calle Mayor, y luego gira a la derecha.",
                           "Ahora, gira a la izquierda por Calle Mayor, y luego gira a la derecha."])
        #expect(planner.repeatPrompt(for: snapshot(turn(.straight, 1_000))) == "Continúa recto durante 1 kilómetro.")
        #expect(VoicePromptPlanner(language: .spanish).resumePrompt(for: snapshot(turn(.uTurnLeft, 20))) == "Ahora, haz un giro en U.")
    }

    @Test func roundaboutsNameTheExitAndWhereItLeads() {
        func say(_ step: GuidanceStep) -> String { VoicePromptPlanner.phrase(step, in: .spanish) }
        #expect(say(turn(.roundaboutCounterClockwise, road: "Calle Mayor", exit: 3, to: .left))
            == "en la rotonda, toma la tercera salida, a la izquierda, por Calle Mayor")
        #expect(say(turn(.roundaboutCounterClockwise, to: .straight)) == "en la rotonda, sigue recto")
        #expect(say(turn(.roundaboutClockwise)) == "en la rotonda, toma tu salida")
    }

    @Test func noTurnIsLeftInEnglish() {
        let directions: [RoundaboutDirection?] = [nil, .straight, .left, .right, .slightLeft, .slightRight, .sharpLeft, .sharpRight, .uTurn]
        let steps = Maneuver.allCases.map { turn($0) } + directions.flatMap { [turn(.roundaboutClockwise, to: $0), turn(.roundaboutClockwise, exit: 2, to: $0)] }
        let english = steps.map { VoicePromptPlanner.phrase($0) }, spanish = steps.map { VoicePromptPlanner.phrase($0, in: .spanish) }
        #expect(zip(english, spanish).allSatisfy { $0 != $1 && !$1.isEmpty })
        #expect(Set(spanish).count >= Set(english).count, "no two turns sound alike that differ in English")
        #expect(spanish.allSatisfy { text in !["left", "right", "exit", "turn", "the "].contains { text.contains($0) } })
    }

    @Test func aGuessIsAnnouncedWithoutSayingNow() {
        let far = GuidanceEstimate(step: turn(.turnLeft, 400), isNear: false).spokenWarning
        #expect(far.spanish == "Sin GPS. En aproximadamente 400 metros, gira a la izquierda. Presta atención.")
        #expect(far.english == "No GPS. In about 400 metres, turn left. Watch for it.")
        #expect(!GuidanceEstimate(step: turn(.turnLeft, 50), isNear: true).spokenWarning.spanish.lowercased().contains("ahora"))
    }

    @Test func theLanguageComesFromTheVoice() {
        #expect(SpeechLanguage(code: "es-MX") == .spanish && SpeechLanguage(code: "ES") == .spanish)
        #expect(SpeechLanguage(code: "en-IN") == .english && SpeechLanguage(code: "pt-BR") == .english && SpeechLanguage(code: nil) == .english)
    }
}
