import AVFoundation
import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct VoiceChoiceTests {
    private func voice(_ id: String, _ language: String, _ quality: SpokenVoice.Quality = .standard, female: Bool = true) -> SpokenVoice {
        SpokenVoice(id: id, name: id, language: language, quality: quality, isFemale: female)
    }

    @Test func theMostNaturalWomansVoiceIsChosen() {
        let compact = voice("compact.en-IN", "en-IN"), full = voice("Tara", "en-IN"), man = voice("Rishi", "en-IN", .premium, female: false)
        let enhanced = voice("Kate", "en-GB", .enhanced), premium = voice("Zoe", "en-US", .premium), indian = voice("Isha", "en-IN", .enhanced)
        #expect(SpokenVoice.best(of: [compact, full, man]) == full)
        #expect(SpokenVoice.best(of: [full, man, enhanced]) == enhanced)
        #expect(SpokenVoice.best(of: [enhanced, indian]) == indian)
        #expect(SpokenVoice.best(of: [indian, premium]) == premium)
        #expect(SpokenVoice.best(of: [man]) == man && SpokenVoice.best(of: []) == nil)
    }

    @Test func jokeAndRobotVoicesAreLeftOut() {
        let installed = SpokenVoice.installed()
        #expect(!installed.isEmpty)
        #expect(installed.allSatisfy { voice in !["eloquence", "siri", "Bells", "Zarvox"].contains { voice.id.contains($0) } })
    }

    @Test func theChoiceIsKept() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let h = RideHarness(defaults: defaults)
        #expect(h.speech.voiceIdentifier == nil)
        h.model.voiceIdentifier = "Tara"
        #expect(h.speech.voiceIdentifier == "Tara")
        #expect(RideHarness(defaults: defaults).speech.voiceIdentifier == "Tara")
    }

    // MARK: Waking the headset

    @Test func onlyAHeadsetThatHasBeenQuietGetsAChime() {
        let speech = FakeSpeech(), audio = FakeAudio()
        var now = ContinuousClock.now
        let guide = VoiceGuide(speech: speech, audio: audio, now: { now })
        func say(after seconds: Double) -> Int {
            now += .seconds(seconds)
            guide.speakSample("In 300 metres, turn left.")
            now += .seconds(2)
            speech.finish()
            return speech.chimes
        }
        #expect(say(after: 0) == 1)
        #expect(say(after: 1) == 1, "still awake")
        #expect(say(after: 4) == 2)
        audio.isExternalOutput = false
        #expect(say(after: 60) == 2, "the phone's own speaker is never asleep")
        audio.isExternalOutput = true
        guide.chimes = false
        #expect(say(after: 60) == 2)
    }

    @Test func theChimeIsARealSound() throws {
        let player = try AVAudioPlayer(data: HeadsetChime.wave)
        #expect(abs(player.duration - HeadsetChime.seconds) < 0.01)
    }
}
