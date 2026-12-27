import Foundation

/// Picks what the app can use from everything another app shares at once.
public enum SharedText {
    /// A place or a group invitation. Nothing that comes after it could be better.
    public static func isPlaceOrInvitation(_ text: String) -> Bool {
        if case .place = MapLinkParser.parse(text) { return true }
        return GroupInvite(message: text) != nil
    }

    /// Next best is a link that has to be looked up first, then what only makes sense together. Nil when there is nothing.
    public static func pick(from texts: [String]) -> String? {
        let texts = texts.map(MapLinkParser.boundedShareText)
        if let best = texts.first(where: isPlaceOrInvitation) ?? texts.first(where: { MapLinkParser.parse($0) != nil }) { return best }
        let together = MapLinkParser.boundedShareText(texts.joined(separator: " "))
        return isPlaceOrInvitation(together) || MapLinkParser.parse(together) != nil ? together : nil
    }

    /// As much of a text file as is ever read for a place.
    public static func read(_ file: URL) -> String? {
        guard let handle = try? FileHandle(forReadingFrom: file) else { return nil }
        defer { try? handle.close() }
        // A little more, so that a letter cut in half is never part of it.
        return (try? handle.read(upToCount: MapLinkParser.maxInputBytes + 4)).map {
            MapLinkParser.boundedShareText(String(decoding: $0, as: UTF8.self))
        }
    }
}
