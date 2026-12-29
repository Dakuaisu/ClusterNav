import Foundation

/// What each button does: a standard set, and what the rider changed in it.
public struct HandlebarBindings: Codable, Equatable, Sendable {
    public struct Trigger: Hashable, Sendable {
        public let button: HandlebarButton
        public let press: HandlebarPress

        public init(button: HandlebarButton, press: HandlebarPress) {
            self.button = button
            self.press = press
        }

        fileprivate init?(stored: String) {
            // From the end: the "/" could be a key itself one day.
            guard let slash = stored.lastIndex(of: "/"), let press = HandlebarPress(rawValue: String(stored[stored.index(after: slash)...])),
                  slash > stored.startIndex else { return nil }
            self.init(button: HandlebarButton(rawValue: String(stored[..<slash])), press: press)
        }

        fileprivate var stored: String { "\(button.rawValue)/\(press.rawValue)" }
    }

    /// The keys are those that common remotes send, after MyRoute-app's list of them (2026-03-26). A remote tells a long press
    /// by itself and sends another key for it, so a key only has short ones. Whatever has consequences is on a long press.
    public static let standard: [Trigger: RiderAction] = [
        Trigger(button: .key("n"), press: .short): .repeatInstruction,
        Trigger(button: .key("return"), press: .short): .repeatInstruction,
        Trigger(button: .key("c"), press: .short): .recentreMap,
        Trigger(button: .key("l"), press: .short): .recentreMap,
        Trigger(button: .key("d"), press: .short): .skipStop,
        Trigger(button: .key("b"), press: .short): .roadBlocked,
        Trigger(button: .key("m"), press: .short): .toggleVoice,
        Trigger(button: .key("="), press: .short): .zoomIn,
        Trigger(button: .key("+"), press: .short): .zoomIn,
        Trigger(button: .key("f6"), press: .short): .zoomIn,
        Trigger(button: .key("up"), press: .short): .zoomIn,
        Trigger(button: .key("-"), press: .short): .zoomOut,
        Trigger(button: .key("f7"), press: .short): .zoomOut,
        Trigger(button: .key("down"), press: .short): .zoomOut,
        Trigger(button: .select, press: .short): .repeatInstruction,
        Trigger(button: .select, press: .long): .roadBlocked,
        Trigger(button: .back, press: .short): .recentreMap,
        Trigger(button: .back, press: .long): .toggleVoice,
        Trigger(button: .mute, press: .short): .toggleVoice,
        Trigger(button: .next, press: .long): .skipStop,
        Trigger(button: .previous, press: .long): .tellGroupWait,
    ]

    private static let nothing = "none"
    /// Words rather than cases, so that one from a newer version doesn't make the rest unreadable.
    private var changed: [String: String] = [:]

    public init() {}

    public var isStandard: Bool { changed.isEmpty }

    public func action(for button: HandlebarButton, _ press: HandlebarPress) -> RiderAction? {
        let trigger = Trigger(button: button, press: press), standard = Self.standard[trigger]
        guard let word = changed[trigger.stored] else { return standard }
        return word == Self.nothing ? nil : RiderAction(rawValue: word) ?? standard
    }

    /// Nil makes the button do nothing.
    public mutating func set(_ action: RiderAction?, for button: HandlebarButton, _ press: HandlebarPress) {
        let trigger = Trigger(button: button, press: press)
        changed[trigger.stored] = action == Self.standard[trigger] ? nil : action?.rawValue ?? Self.nothing
    }

    /// Everything with an action, or one that the rider took away. Dashboard buttons only when there can be any.
    public func triggers(dashboard: Bool) -> [Trigger] {
        let all = Set(Self.standard.keys).union(changed.keys.compactMap(Trigger.init(stored:)))
        func place(_ button: HandlebarButton) -> Int { HandlebarButton.onDashboards.firstIndex(of: button) ?? .max }
        return all.filter { dashboard || $0.button.isKey }.sorted {
            if $0.button != $1.button {
                return (place($0.button), $0.button.rawValue) < (place($1.button), $1.button.rawValue)
            }
            return $0.press == .short && $1.press == .long
        }
    }
}
