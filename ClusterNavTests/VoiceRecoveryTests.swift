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

    // MARK: Interruptions

    // MARK: Calls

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
        #expect(speech.texts.last == "No GPS." && speech.chimes == 1)
    }

    // MARK: The audio system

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
