import AVFoundation
import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// What happens to speech when something gets in its way.
@MainActor
struct VoiceRecoveryTests {
    @MainActor private final class Watch { var now = ContinuousClock.now }

    private let clock = ManualClock()
    private let speech = FakeSpeech()
    private let audio = FakeAudio()
    private let watch = Watch()
    private let session = SessionID()
    private let voice: VoiceGuide

    init() {
        voice = VoiceGuide(speech: speech, audio: audio, now: { [watch] in watch.now })
    }

    private func turn(_ metres: Int, sequence: Int = 1, generation: Int = 0) {
        voice.handle(NavigationSnapshot(session: session, generation: RouteGeneration(generation), observedAt: clock.now, state: .active,
                                        step: GuidanceStep(maneuver: .turnLeft, distanceMetres: metres, sequence: sequence),
                                        remainingMetres: 5_000, remainingSeconds: 600, measurementAt: clock.now), eligible: true)
    }

    private let help = SpokenLine("Ravi: needs help", "")

    @Test func aMissingSpeechCompletionReleasesAudioAndLateCallbacksAreIgnored() {
        let timers = ManualRideTimers(clock: clock)
        let guide = VoiceGuide(speech: speech, audio: audio, timers: timers)
        guide.speakSample("One")
        guide.announce(help)
        timers.advance(by: .seconds(31))
        #expect(speech.stops == 1 && speech.texts.count == 2)
        speech.finish(1)
        #expect(audio.log.last == "activate")
        timers.advance(by: .seconds(31))
        #expect(audio.log.last == "deactivate" && speech.stops == 2)
    }

    @Test func theCrashAlarmHasTheAudioToItself() {
        voice.speakSample("Before")
        voice.setCrashAlarmActive(true)
        #expect(speech.stops == 1 && audio.log.last == "deactivate")
        voice.announce(help)
        voice.speakSample("During")
        voice.retryIfAudible()
        #expect(speech.texts == ["Before"] && audio.log.last == "deactivate")
        voice.setCrashAlarmActive(false)
        voice.speakSample("After")
        #expect(speech.texts.last == "After" && voice.holds.isEmpty)
    }

    @Test func speechChecksForALostHeadsetBeforeTheNotificationArrives() {
        audio.isExternalOutput = false
        voice.speakSample("Private")
        #expect(speech.texts.isEmpty && voice.holds == [.speakerFallback])
    }

    /// On a new iPad simulator iOS never answered the question, and the app stayed white. The end of a call that never was is part of every launch.
    @Test func launchingDoesNotWaitForTheSpeechService() {
        let h = RideHarness()
        #expect(h.speech.languageQuestions == 0)
        voice.callChanged(false)
        #expect(speech.languageQuestions == 0, "nothing was lost, so there is nothing to put into words")
    }

    /// It has one cue for each turn, so one that was cut off has to come again.
    @Test func anEssentialCueCutOffByLostGPSIsSaidAgain() {
        voice.style = .essential
        turn(190)
        voice.setEligible(false)
        turn(100)
        #expect(speech.texts == ["In 200 metres, turn left.", "In 100 metres, turn left."])
        speech.finish()
        voice.setEligible(false)
        turn(80)
        #expect(speech.texts.count == 2, "heard to the end")
    }

    @Test func aWaitingCallForHelpIsNotReplacedByOtherNews() {
        turn(190)
        voice.announce(help, importance: .urgent)
        voice.announce(SpokenLine("Gravel ahead.", ""))
        speech.finish()
        #expect(speech.texts.last == "Ravi: needs help")
    }

    @Test func routineNewsDoesNotReplaceAWaitingWarning() {
        let speech = FakeSpeech(), voice = VoiceGuide(speech: speech, audio: FakeAudio())
        voice.announce(SpokenLine("Something long.", ""))
        voice.announce(SpokenLine("Pothole ahead.", ""), importance: .essential)
        voice.announce(SpokenLine("Rain ahead.", ""), importance: .routine)
        speech.finish()
        #expect(speech.texts == ["Something long.", "Pothole ahead."])
    }

    /// Routine news must not wait behind a direction in Essential style.
    @Test func essentialStyleDropsRoutineNewsButKeepsCallsForHelp() {
        voice.style = .essential
        turn(190)
        voice.announce(SpokenLine("Traffic ahead.", ""), importance: .routine)
        speech.finish()
        #expect(speech.texts == ["In 200 metres, turn left."])
        voice.announce(help)
        #expect(speech.texts.last == "Ravi: needs help")
    }

    /// A queued routine message does not survive a switch to Essential.
    @Test func switchingToEssentialDropsWaitingRoutineNews() {
        turn(290)
        voice.announce(SpokenLine("Traffic ahead.", ""), importance: .routine)
        voice.style = .essential
        speech.finish()
        #expect(speech.texts == ["In 300 metres, turn left."] && audio.log.last == "deactivate")
    }

    /// News that expires while a direction is playing must not be spoken afterwards.
    @Test func expiredNewsIsNotSpokenAfterADirection() {
        turn(290)
        voice.announce(SpokenLine("Sharp bend left.", ""), validUntil: watch.now + .seconds(3))
        watch.now += .seconds(4)
        speech.finish()
        #expect(speech.texts == ["In 300 metres, turn left."] && audio.log.last == "deactivate")
    }

    // MARK: Interruptions

    /// iOS promises no word about the end of an interruption.
    @Test func anInterruptionWithoutAnEndIsOverAfterAWhile() {
        turn(290)
        audio.onInterruption?(true)
        watch.now += .seconds(19)
        turn(200)
        #expect(speech.texts.count == 1 && voice.holdReason != nil)
        watch.now += .seconds(1)
        turn(190)
        #expect(speech.texts == ["In 300 metres, turn left.", "In 200 metres, turn left."] && voice.holdReason == nil)
        speech.finish()
        #expect(speech.texts.count == 2, "said once")
    }

    @Test func newsAndSamplesDoNotWaitForeverEither() {
        audio.onInterruption?(true)
        voice.announce(help)
        #expect(speech.texts.isEmpty)
        watch.now += .seconds(20)
        voice.announce(help)
        #expect(speech.texts == ["Ravi: needs help"])
        speech.finish()
        audio.onInterruption?(true)
        watch.now += .seconds(20)
        voice.speakSample("Turn left.")
        #expect(speech.texts.last == "Turn left.")
    }

    @Test func aSampleEndsWithItsScreenAndNothingElseDoes() {
        voice.speakSample("In 300 metres, turn left.")
        voice.stopSample()
        #expect(speech.stops == 1 && audio.log.last == "deactivate")
        voice.announce(help)
        voice.stopSample()
        #expect(speech.stops == 1 && speech.texts.last == "Ravi: needs help", "news isn't a sample")
        voice.speakSample("In 300 metres, turn left.")
        speech.finish()
        let stops = speech.stops
        voice.stopSample()
        #expect(speech.stops == stops, "it had ended by itself")
    }

    @Test func aRiderWhoAsksForADirectionHearsIt() {
        turn(290)
        audio.onInterruption?(true)
        voice.repeatCurrent(eligible: true)
        #expect(speech.texts.count == 2 && voice.holdReason == nil)
        audio.headsetRemoved()
        voice.repeatCurrent(eligible: true)
        #expect(speech.texts.count == 2, "not out loud on the phone, though")
    }

    @Test func openingTheAppTriesAgain() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 290)
        h.audio.onInterruption?(true)
        #expect(h.model.voice.holdReason != nil)
        h.model.foregroundSafetyCheck()
        #expect(h.model.voice.holdReason == nil && h.speech.texts.count == 2)
    }

    /// Returning to the app does not mean another audio interruption has ended.
    @Test func openingTheAppKeepsAnInterruptionWhenAudioCannotStart() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 290)
        h.audio.onInterruption?(true)
        h.audio.activationSucceeds = false
        h.model.foregroundSafetyCheck()
        #expect(h.model.voice.holds.contains(.interruption) && h.speech.texts.count == 1)
        h.audio.activationSucceeds = true
        h.model.foregroundSafetyCheck()
        #expect(!h.model.voice.holds.contains(.interruption) && h.speech.texts.count == 2)
    }

    /// A successful probe should not leave the audio session active when nothing is due.
    @Test func openingTheAppReleasesAnUnusedAudioProbe() {
        let h = RideHarness()
        h.audio.onInterruption?(true)
        h.model.foregroundSafetyCheck()
        #expect(h.audio.log.suffix(2) == ["activate", "deactivate"])
    }

    @Test func theNextRideBeginsWithoutThePauseOfTheLastOne() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 290)
        h.audio.onInterruption?(true)
        h.model.stopNavigation()
        #expect(h.model.voice.holds.isEmpty)
    }

    @Test func theRideScreenKnowsAtOnceWithoutAPosition() {
        let h = RideHarness()
        h.startRide()
        h.emit(metres: 5_000)
        func said() -> RideHealth.Item? { h.model.health.items.first { $0.kind == .voice } }
        #expect(said() == nil)
        h.audio.headsetRemoved()
        #expect(said()?.action == .allowSpeaker)
        h.audio.headsetConnected()
        #expect(said() == nil)
        h.audio.onInterruption?(true)
        #expect(said() != nil)
        h.audio.onInterruption?(false)
        #expect(said() == nil)
    }

    // MARK: Calls

    /// The interruption comes first, then the call; while it rings no other sound may start.
    @Test func aDirectionLostToTheRingtoneIsSaidAfterTheCall() {
        turn(290)
        audio.onInterruption?(true)
        audio.activationSucceeds = false
        voice.callChanged(true)
        #expect(voice.activationFailed && speech.texts.count == 1)
        audio.activationSucceeds = true
        voice.callChanged(false)
        #expect(!voice.activationFailed && speech.texts.count == 2 && voice.holdReason == nil)
    }

    @Test func aFailureThatIsOverIsNotReportedForLonger() {
        audio.activationSucceeds = false
        voice.callChanged(true)
        voice.announce(help)
        #expect(voice.holdReason != nil)
        voice.callChanged(false)
        #expect(voice.holdReason == nil, "nothing is due, so nothing would have cleared it")
    }

    // MARK: Changing routes

    @Test func newsIsNotCutByANewRoute() {
        voice.announce(help)
        voice.newRoute()
        turn(5_000, generation: 1)
        #expect(speech.texts == ["Ravi: needs help"] && speech.stops == 0)
        turn(290, generation: 1)
        #expect(speech.stops == 1 && speech.texts.count == 2, "a direction still comes first")
    }

    @Test func newsThatWaitedForAnOldDirectionIsSaidInItsPlace() {
        turn(290)
        voice.announce(help)
        turn(5_000, generation: 1)
        #expect(speech.texts == ["In 300 metres, turn left.", "Ravi: needs help"] && speech.stops == 1)
    }

    @Test func whatIsAboutTheOldRouteGoesWithIt() {
        let traffic = SpokenLine("Traffic ahead.", "")
        turn(290)
        voice.announce(traffic, aboutRoute: true)
        turn(5_000, generation: 1)
        #expect(speech.texts.count == 1 && audio.log.last == "deactivate")
        voice.announce(traffic, aboutRoute: true)
        #expect(speech.texts.count == 2)
        voice.newRoute()
        #expect(speech.stops == 2 && audio.log.last == "deactivate")
    }

    @Test func theEndOfARideIsQuiet() {
        voice.announce(help)
        voice.reset()
        #expect(speech.stops == 1 && audio.log.last == "deactivate")
    }

    @Test func theAnswerToALockScreenButtonIsHeardToItsEnd() {
        let h = RideHarness()
        h.startRide(stop: h.fuel)
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit(metres: 5_000)
        h.wait()
        h.model.blockRoadFromLockScreen()
        #expect(h.speech.texts == ["Looking for a way round the next 500 metres."])
        h.spy.pendingReroute?(.success(()))
        h.emit(metres: 5_000, generation: 1)
        #expect(h.speech.stops == 0)
        h.speech.finish()
        h.wait()
        h.model.skipFromLockScreen(stop: h.model.ride!.itinerary.stop!.id.uuidString)
        #expect(h.speech.texts.last == "Skipping Fuel. Finding a route to Office.")
        h.spy.pendingRoute?(.success(h.spy.options))
        h.emit(metres: 5_000)
        #expect(h.model.ride?.itinerary.stops.isEmpty == true && h.speech.stops == 0)
    }

    // MARK: The headset

    @Test func aHeadsetThatJustPlayedSomethingGetsNoSecondChime() {
        turn(290)
        watch.now += .seconds(5)
        voice.announce(SpokenLine("No GPS.", ""))
        voice.setEligible(false)
        #expect(speech.texts.last == "No GPS." && speech.wakes.filter { $0.mode == .chime }.count == 1)
    }

    // MARK: The audio system

    @Test func aRestartedAudioSystemIsSetUpAgain() {
        turn(290)
        audio.onInterruption?(true)
        audio.onReset?()
        #expect(speech.rebuilds == 1 && voice.holds.isEmpty && speech.texts.count == 2, "the direction it swallowed is said again")
    }

    @Test func onlyWhatIOSSaysIsBelieved() {
        let client = SystemAudioSessionClient()
        var heard: [Bool] = [], resets = 0
        client.onInterruption = { heard.append($0) }
        client.onReset = { resets += 1 }
        func post(_ info: [String: Any]) {
            NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: nil, userInfo: info)
        }
        post([:])
        post([AVAudioSessionInterruptionTypeKey: UInt(77)])
        #expect(heard.isEmpty, "neither a beginning nor an end")
        post([AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue,
              AVAudioSessionInterruptionReasonKey: AVAudioSession.InterruptionReason.routeDisconnected.rawValue])
        #expect(heard.isEmpty, "that the headset went is known already, and no end would follow")
        for type in [AVAudioSession.InterruptionType.began, .ended] { post([AVAudioSessionInterruptionTypeKey: type.rawValue]) }
        #expect(heard == [true, false])
        NotificationCenter.default.post(name: AVAudioSession.mediaServicesWereResetNotification, object: nil)
        #expect(resets == 1)
    }

    @Test func aListenerEndsWithItsOwner() {
        final class Count: @unchecked Sendable { var value = 0 }
        let name = Notification.Name("VoiceRecoveryTests"), count = Count()
        var token: NotificationToken? = NotificationToken(name) { _ in count.value += 1 }
        NotificationCenter.default.post(name: name, object: nil)
        #expect(count.value == 1 && token != nil)
        token = nil
        NotificationCenter.default.post(name: name, object: nil)
        #expect(count.value == 1)
    }
}
