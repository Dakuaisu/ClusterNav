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
}
