import AVFoundation
import RideCore

/// An English or Spanish voice installed on this phone. Apps can't download any; the rider does that in Settings.
struct SpokenVoice: Identifiable, Equatable, Sendable {
    enum Quality: Int, Sendable, Comparable, CaseIterable {
        case standard, enhanced, premium
        static func < (a: Self, b: Self) -> Bool { a.rawValue < b.rawValue }

        var title: String {
            switch self {
            case .standard: "Standard"
            case .enhanced: "Enhanced"
            case .premium: "Premium"
            }
        }
    }

    let id: String
    let name: String
    let language: String
    let quality: Quality
    let isFemale: Bool

    /// The most natural voice there is: a woman's when possible. Indian English before others, or on
    /// a Spanish phone its own Spanish, then Mexico's.
    static func best(of voices: [SpokenVoice], phoneLanguage: String? = Locale.preferredLanguages.first) -> SpokenVoice? {
        let spanish = SpeechLanguage(code: phoneLanguage) == .spanish ? voices.filter { SpeechLanguage(code: $0.language) == .spanish } : []
        let languages = spanish.isEmpty ? ["en-IN", "en-GB", "en-US", "en-AU"] : [phoneLanguage ?? "", "es-MX", "es-US", "es-CO", "es-CL", "es-AR"]
        return (spanish.isEmpty ? voices.filter { SpeechLanguage(code: $0.language) == .english } : spanish).min { a, b in
            let left = a.rank(languages), right = b.rank(languages)
            return left == right ? a.id < b.id : left.lexicographicallyPrecedes(right)
        }
    }

    private func rank(_ languages: [String]) -> [Int] {
        [isFemale ? 0 : 1, -quality.rawValue, languages.firstIndex(of: language) ?? languages.count,
         id.contains("super-compact") ? 2 : id.contains("compact") ? 1 : 0]
    }

    /// Without the joke voices, the old robotic ones and Siri's own, which apps may not use.
    static func installed() -> [SpokenVoice] {
        AVSpeechSynthesisVoice.speechVoices().filter { voice in
            ["en", "es"].contains(voice.language.prefix(2)) && voice.voiceTraits.isEmpty
                && !["eloquence", "speech.synthesis", "siri"].contains { voice.identifier.contains($0) }
        }.map { voice in
            let quality: Quality = switch voice.quality {
            case .premium: .premium
            case .enhanced: .enhanced
            default: .standard
            }
            return SpokenVoice(id: voice.identifier, name: voice.name, language: voice.language, quality: quality,
                               isFemale: voice.gender == .female)
        }
    }
}
