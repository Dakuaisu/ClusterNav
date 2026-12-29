import Foundation

/// A button on the handlebar: of a dashboard, by what it is for, or of a remote that acts as a keyboard, by its key.
public struct HandlebarButton: RawRepresentable, Hashable, Codable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }

    public static let up = Self(rawValue: "up"), down = Self(rawValue: "down")
    public static let left = Self(rawValue: "left"), right = Self(rawValue: "right")
    public static let select = Self(rawValue: "select"), back = Self(rawValue: "back")
    public static let menu = Self(rawValue: "menu"), mute = Self(rawValue: "mute")
    public static let previous = Self(rawValue: "previous"), next = Self(rawValue: "next")
    /// In the order the rider sees them.
    static let onDashboards: [HandlebarButton] = [.select, .back, .mute, .previous, .next, .up, .down, .left, .right, .menu]

    private static let keyPrefix = "key."
    public static func key(_ name: String) -> HandlebarButton { Self(rawValue: keyPrefix + name) }
    public var isKey: Bool { rawValue.hasPrefix(Self.keyPrefix) }

    /// From the number a keyboard sends for a key, which says where it is, whatever layout the phone is set to.
    /// Nil for keys that are part of typing, such as Tab and Shift.
    public static func key(usage: Int) -> HandlebarButton? {
        switch usage {
        case 0x04...0x1D: .key(String(UnicodeScalar(UInt8(usage - 0x04) + UInt8(ascii: "a"))))
        case 0x1E...0x26: .key(String(usage - 0x1D))
        case 0x27: .key("0")
        case 0x28, 0x58: .key("return")
        case 0x29: .key("escape")
        case 0x2C: .key("space")
        case 0x2D, 0x56: .key("-")
        case 0x2E: .key("=")
        case 0x57: .key("+")
        case 0x3A...0x45: .key("f\(usage - 0x39)")
        case 0x4F: .key("right")
        case 0x50: .key("left")
        case 0x51: .key("down")
        case 0x52: .key("up")
        default: nil
        }
    }

    /// "Select", "C key", "Up arrow key".
    public var name: String {
        guard isKey else { return rawValue.capitalized }
        let key = String(rawValue.dropFirst(Self.keyPrefix.count))
        return switch key {
        case "up", "down", "left", "right": "\(key.capitalized) arrow key"
        default: "\(key.capitalized) key"
        }
    }
}

public enum HandlebarPress: String, Codable, CaseIterable, Sendable { case short, long }

/// What a source says about a button.
public struct HandlebarEvent: Sendable, Equatable {
    public enum Kind: Sendable, Equatable {
        /// It reports both edges.
        case down, up
        /// It sends one report for each press, and more while the button is held.
        case tap
        /// It has told a short press from a long one by itself.
        case press(HandlebarPress)
    }

    public var button: HandlebarButton
    public var kind: Kind

    public init(_ button: HandlebarButton, _ kind: Kind) {
        self.button = button
        self.kind = kind
    }
}

/// What the rider did.
public struct HandlebarInput: Sendable, Equatable {
    public var button: HandlebarButton
    public var press: HandlebarPress
    /// The same again so soon that the button is still held, or bounced.
    public var isRepeat: Bool

    public init(button: HandlebarButton, press: HandlebarPress, isRepeat: Bool) {
        self.button = button
        self.press = press
        self.isRepeat = isRepeat
    }
}
