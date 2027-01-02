/// What the app's voice can speak. The screens are in English only.
public enum SpeechLanguage: Sendable, Equatable {
    case english, spanish

    /// From the code of a voice or a phone, e.g. "es-MX". English for anything the app can't speak.
    public init(code: String?) {
        let language = code?.lowercased().split(whereSeparator: { $0 == "-" || $0 == "_" }).first
        self = language == "es" ? .spanish : .english
    }
}

/// A sentence for the app's voice, in the words of each language: a Spanish voice makes a mess of English.
public struct SpokenLine: Sendable, Equatable {
    public let english: String
    public let spanish: String

    public init(_ english: String, _ spanish: String) {
        self.english = english
        self.spanish = spanish
    }

    public func text(in language: SpeechLanguage) -> String { language == .spanish ? spanish : english }
}
