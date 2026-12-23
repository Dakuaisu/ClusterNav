import AVFoundation

/// An English voice installed on this phone. Apps can't download any; the rider does that in Settings.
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

    private static let languages = ["en-IN", "en-GB", "en-US", "en-AU"]

    /// The most natural voice there is: a woman's when possible, Indian English before others.
    static func best(of voices: [SpokenVoice]) -> SpokenVoice? {
        voices.min { a, b in
            let left = a.rank, right = b.rank
            return left == right ? a.id < b.id : left.lexicographicallyPrecedes(right)
        }
    }

    private var rank: [Int] {
        [isFemale ? 0 : 1, -quality.rawValue, Self.languages.firstIndex(of: language) ?? Self.languages.count,
         id.contains("super-compact") ? 2 : id.contains("compact") ? 1 : 0]
    }

    /// Without the joke voices, the old robotic ones and Siri's own, which apps may not use.
    static func installed() -> [SpokenVoice] {
        AVSpeechSynthesisVoice.speechVoices().filter { voice in
            voice.language.hasPrefix("en") && voice.voiceTraits.isEmpty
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
