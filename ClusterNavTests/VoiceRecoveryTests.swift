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

    // MARK: The headset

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
