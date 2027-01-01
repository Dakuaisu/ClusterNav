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
        func best(_ voices: [SpokenVoice]) -> SpokenVoice? { SpokenVoice.best(of: voices, phoneLanguage: "en-IN") }
        #expect(best([compact, full, man]) == full)
        #expect(best([full, man, enhanced]) == enhanced)
        #expect(best([enhanced, indian]) == indian)
        #expect(best([indian, premium]) == premium)
        #expect(best([man]) == man && best([]) == nil)
    }

    @Test func aSpanishPhoneGetsASpanishVoiceWhenThereIsOne() {
        let spain = voice("Mónica", "es-ES"), mexico = voice("Paulina", "es-MX"), better = voice("Angélica", "es-MX", .enhanced)
        let english = voice("Zoe", "en-US", .premium), man = voice("Jorge", "es-ES", .premium, female: false)
        func best(_ voices: [SpokenVoice], on phone: String?) -> SpokenVoice? { SpokenVoice.best(of: voices, phoneLanguage: phone) }
        #expect(best([english, mexico, spain], on: "es-ES") == spain && best([english, mexico, spain], on: "es-VE") == mexico)
        #expect(best([english, better, spain], on: "es-ES") == better, "a better voice counts for more than the accent")
        #expect(best([english, man], on: "es-419") == man, "any Spanish one before an English one")
        #expect(best([english], on: "es-MX") == english)
        #expect(best([english, mexico], on: "fr-FR") == english && best([english, mexico], on: nil) == english)
        #expect(best([mexico], on: "en-US") == nil)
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

    @Test func anUnavailableSelectionIsNotCalledAutomatic() {
        let installed = [voice("Tara", "en-IN")]
        #expect(VoicePickerView.selectionSummary(nil, voices: nil) == "Automatic")
        #expect(VoicePickerView.selectionSummary("Tara", voices: nil) == "Finding voice…")
        #expect(VoicePickerView.selectionSummary("Tara", voices: installed) == "Tara")
        #expect(VoicePickerView.selectionSummary("Missing", voices: installed) == "Selected voice no longer installed")
    }

    /// Directions must not request the Bluetooth hands-free profile.
    @Test func theVoiceSessionUsesPlaybackWithoutHandsFree() {
        #expect(SystemAudioSessionClient.category == .playback)
        #expect(SystemAudioSessionClient.mode == .voicePrompt)
        #expect(!SystemAudioSessionClient.options.contains(.allowBluetoothHFP))
    }

    /// A headset already in call mode is identified without changing the route.
    @Test func callModeFollowsTheCurrentOutput() {
        let audio = FakeAudio(), voice = VoiceGuide(speech: FakeSpeech(), audio: audio)
        #expect(voice.outputDescription == "Helmet")
        audio.isHandsFreeOutput = true
        audio.onRouteChange?(.other)
        #expect(voice.outputDescription == "Helmet (call mode)")
        audio.isHandsFreeOutput = false
        audio.onRouteChange?(.other)
        #expect(voice.outputDescription == "Helmet")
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
            return speech.wakes.filter { $0.mode == .chime }.count
        }
        #expect(say(after: 0) == 1)
        #expect(say(after: 1) == 1, "still awake")
        #expect(say(after: 4) == 2)
        audio.isExternalOutput = false
        #expect(say(after: 60) == 2, "the phone's own speaker is never asleep")
        audio.isExternalOutput = true
        guide.wake = .off
        #expect(say(after: 60) == 2)
    }

    /// A quiet non-zero signal uses the chosen lead only for a sleeping headset.
    @Test func silentWakeUsesTheChosenLead() {
        let speech = FakeSpeech(), audio = FakeAudio()
        var now = ContinuousClock.now
        let guide = VoiceGuide(speech: speech, audio: audio, now: { now })
        guide.wake = .silent
        guide.wakeLead = .milliseconds(300)
        guide.speakSample("Turn left.")
        #expect(speech.wakes.last?.mode == .silent && speech.wakes.last?.lead == .milliseconds(300))
        speech.finish()
        now += .seconds(1)
        guide.speakSample("Turn right.")
        #expect(speech.wakes.last?.mode == .off, "the headset is still awake")
        speech.finish()
        now += .seconds(10)
        audio.isExternalOutput = false
        guide.speakSample("Turn left.")
        #expect(speech.wakes.last?.mode == .off, "the phone speaker is not a headset")
    }

    /// Existing chime preferences remain in force until a wake mode is chosen.
    @Test func theWakeSettingMigratesAndIsKept() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        defaults.set(false, forKey: "chimesBeforeDirections")
        let h = RideHarness(defaults: defaults)
        #expect(h.model.headsetWake == .off && h.model.wakeLead == .milliseconds(600))
        h.model.headsetWake = .silent
        h.model.wakeLead = .milliseconds(200)
        let reopened = RideHarness(defaults: defaults)
        #expect(reopened.model.headsetWake == .silent && reopened.model.wakeLead == .milliseconds(200))
        let fresh = RideHarness(defaults: UserDefaults(suiteName: UUID().uuidString)!)
        #expect(fresh.model.headsetWake == .chime && fresh.model.wakeLead == .milliseconds(600))
        let oldOn = UserDefaults(suiteName: UUID().uuidString)!
        oldOn.set(true, forKey: "chimesBeforeDirections")
        #expect(RideHarness(defaults: oldOn).model.headsetWake == .chime)
    }

    @Test func theChimeIsARealSound() throws {
        let player = try AVAudioPlayer(data: HeadsetChime.wave)
        #expect(abs(player.duration - HeadsetChime.seconds) < 0.01)
    }

    /// Silence is a very quiet signal, not zeros that a headset might ignore.
    @Test func silentWakeIsQuietAndLastsForTheLead() throws {
        let wave = HeadsetChime.wave(seconds: 0.3, amplitude: 0.001)
        let player = try AVAudioPlayer(data: wave)
        let bytes = Array(wave.dropFirst(44))
        let peaks = stride(from: 0, to: bytes.count - 1, by: 2).map {
            abs(Int(Int16(bitPattern: UInt16(bytes[$0]) | UInt16(bytes[$0 + 1]) << 8)))
        }
        #expect(abs(player.duration - 0.3) < 0.01 && (peaks.max() ?? 0) > 0 && (peaks.max() ?? 0) <= 33)
    }
}
