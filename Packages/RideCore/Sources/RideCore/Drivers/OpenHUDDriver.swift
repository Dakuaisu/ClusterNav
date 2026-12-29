import Foundation

/// Open HUD: fixed frames of at most 20 bytes for a display the rider builds. Layout in hud/SPEC.md; see
/// docs/protocol/provenance.md.
enum OpenHUD {
    static let service = "4D930001-8017-4328-B0A3-AC32B1A2E7DE"
    static let frame = "4D930002-8017-4328-B0A3-AC32B1A2E7DE"
    static let events = "4D930003-8017-4328-B0A3-AC32B1A2E7DE"
}

struct OpenHUDDriver: ClusterDriver {
    var profile: ClusterProfile { .openHUD }
    var repeatInterval: Duration { .seconds(1) }
    /// The display says "no data" after six seconds without a frame, with a ride and without one.
    var keepaliveInterval: Duration { .seconds(2) }

    private static let fragment = 16
    private static let unknown24 = 0xFF_FFFF, unknown16 = 0xFFFF

    /// The numbers of the registry in the specification, which never change. Nil when it has none: the display is then
    /// cleared, never shown another arrow.
    static func icon(_ maneuver: Maneuver) -> UInt8? {
        switch maneuver {
        case .straight: 1
        case .turnLeft: 2
        case .turnRight: 3
        case .slightLeft: 4
        case .slightRight: 5
        case .sharpLeft: 6
        case .sharpRight: 7
        case .keepLeft: 8
        case .keepRight: 9
        case .forkLeft: 10
        case .forkRight: 11
        case .rampLeft: 12
        case .rampRight: 13
        case .merge: 14
        case .uTurnLeft: 15
        case .uTurnRight: 16
        case .roundaboutClockwise: 17
        case .roundaboutCounterClockwise: 18
        case .ferry: 19
        case .ferryTrain: 20
        case .arrival: 21
        case .unsupported: nil
        }
    }

    private static func direction(_ direction: RoundaboutDirection?) -> UInt8 {
        switch direction {
        case nil: 0
        case .sharpLeft: 1
        case .left: 2
        case .slightLeft: 3
        case .straight: 4
        case .slightRight: 5
        case .right: 6
        case .sharpRight: 7
        case .uTurn: 8
        }
    }

    /// On one line, and as much of it as fits into three frames without cutting a character.
    static func text(_ road: String?) -> [UInt8] {
        let words = (road ?? "").unicodeScalars
            .split { $0.properties.isWhitespace || $0.properties.generalCategory == .control }
            .map { String(String.UnicodeScalarView($0)) }
        return GeneralStatusEncoder.utf8Prefix(words.joined(separator: " "), maxBytes: 3 * fragment)
    }

    /// From the text alone, so that a changed road almost always has another number. FNV-1a, never 0.
    static func textID(_ bytes: [UInt8]) -> UInt8 {
        let hash = bytes.reduce(UInt32(2_166_136_261)) { ($0 ^ UInt32($1)) &* 16_777_619 }
        return UInt8(hash % 255) + 1
    }

    private static func little(_ value: Int, bytes count: Int) -> [UInt8] {
        (0..<count).map { UInt8(truncatingIfNeeded: value >> (8 * $0)) }
    }

    /// Byte 1 is the number of the frame, which `numbered` fills in.
    private static func arrow(_ g: ClusterGuidance, phase: UInt8, icon: UInt8, exit: UInt8 = 0, step: Int, remaining: Int, minutes: Int, arrival: Int,
                              textID: UInt8 = 0) -> [UInt8] {
        var frame: [UInt8] = [0x01, 0, phase, icon, exit]
        frame += little(step, bytes: 3)
        frame += little(remaining, bytes: 3)
        frame += little(minutes, bytes: 2)
        frame += little(arrival, bytes: 2)
        // The app knows no speed limits or cameras.
        frame += [flags(g), 0, textID, 0, 0]
        return frame
    }

    private static let helpFlag: UInt8 = 0x08

    private static func flags(_ g: ClusterGuidance) -> UInt8 {
        var flags: UInt8 = g.groupNeedsHelp ? helpFlag : 0
        if let bend = g.bend {
            flags |= 0x01
            if bend.isLeft { flags |= 0x02 }
            if bend.isHairpin { flags |= 0x04 }
        }
        return flags
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        let arrival = min(max(g.arrivalHour24, 0), 23) * 60 + min(max(g.arrivalMinute, 0), 59)
        switch g.phase {
        case .rerouting:
            return ClusterDisplay(name: "Finding a new route", packets: [Self.arrow(
                g, phase: 2, icon: 0, step: Self.unknown24, remaining: Self.unknown24, minutes: Self.unknown16, arrival: Self.unknown16)])
        case .arrived:
            return ClusterDisplay(name: "Destination", packets: [Self.arrow(g, phase: 3, icon: 21, step: 0, remaining: 0, minutes: 0, arrival: arrival)])
        case .turn:
            guard let icon = Self.icon(g.maneuver) else { return nil }
            var exit: UInt8 = 0
            if g.maneuver == .roundaboutClockwise || g.maneuver == .roundaboutCounterClockwise {
                exit = Self.direction(g.roundaboutDirection) << 4 | UInt8(g.roundaboutExit.flatMap { (1...15).contains($0) ? $0 : nil } ?? 0)
            }
            let text = Self.text(g.roadText), id = text.isEmpty ? 0 : Self.textID(text)
            let parts = stride(from: 0, to: text.count, by: Self.fragment).map { Array(text[$0..<min($0 + Self.fragment, text.count)]) }
            let words = parts.enumerated().map { index, part -> [UInt8] in
                let place = UInt8(parts.count - 1) << 4 | UInt8(index)
                return [0x02, 0, id, place] + part
            }
            return ClusterDisplay(
                name: g.maneuver.rawValue,
                words: words,
                packets: [Self.arrow(g, phase: 1, icon: icon, exit: exit, step: min(max(g.stepMetres, 0), Self.unknown24 - 1),
                                     remaining: min(max(g.remainingMetres, 0), Self.unknown24 - 1),
                                     minutes: min(max(g.remainingMinutes, 0), Self.unknown16 - 1), arrival: arrival, textID: id)])
        }
    }

    var clear: [[UInt8]] { [[0x04, 0]] }

    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { keepalive(clock: clock, batteryBars: batteryBars, groupNeedsHelp: false) }

    func keepalive(clock: ClusterClock, batteryBars: Int, groupNeedsHelp: Bool) -> [UInt8] {
        [0x03, 0, 1, 0, UInt8(clock.hour24), UInt8(clock.minute), UInt8(clock.second), UInt8(min(max(batteryBars, 0), 4)), groupNeedsHelp ? Self.helpFlag : 0]
    }

    func numbered(_ packet: [UInt8], _ count: Int) -> [UInt8] {
        guard packet.count > 1 else { return packet }
        var b = packet
        b[1] = UInt8(truncatingIfNeeded: count)
        return b
    }

    func session(key: [UInt8]?) -> (any ClusterSession)? { OpenHUDSession() }
}

/// What the display says.
enum OpenHUDEvent: Equatable {
    case hello(major: UInt8, minor: UInt8, capabilities: UInt8, buttons: UInt8)
    case button(UInt8, isLong: Bool)
    /// Nil when it doesn't know, or gets its power from the bike.
    case battery(percent: UInt8?, isCharging: Bool)

    init?(_ bytes: [UInt8]) {
        switch bytes.first {
        case 0x81 where bytes.count >= 8: self = .hello(major: bytes[1], minor: bytes[2], capabilities: bytes[3], buttons: bytes[4])
        case 0x82 where bytes.count >= 3 && (1...8).contains(bytes[1]) && (1...2).contains(bytes[2]): self = .button(bytes[1], isLong: bytes[2] == 2)
        case 0x83 where bytes.count >= 3: self = .battery(percent: bytes[1] <= 100 ? bytes[1] : nil, isCharging: bytes[2] & 1 == 1)
        default: return nil
        }
    }
}

/// Listens and asks which version the display speaks. Nothing is sent to one that speaks another, or doesn't answer.
/// Afterwards it passes on the presses of the display's buttons.
struct OpenHUDSession: ClusterSession {
    static let wrongVersion = "This display speaks another Open HUD version than this app. Update the app or the display's firmware."
    static let silent = "This display didn't answer as an Open HUD. Check its firmware."
    /// What buttons 1 to 8 are, as in the specification.
    private static let buttons: [HandlebarButton] = [.select, .back, .next, .previous, .up, .down, .left, .right]
    private var isReady = false

    mutating func start() -> [ClusterStep] { [.listen(OpenHUD.events), .read(OpenHUD.events), .timer(milliseconds: 5_000)] }

    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep] {
        guard characteristic == OpenHUD.events else { return [] }
        switch OpenHUDEvent(bytes) {
        case .hello(let major, _, _, _)? where !isReady:
            guard major == 1 else { return [.refuse(Self.wrongVersion)] }
            isReady = true
            return [.ready]
        // The display has timed the press itself.
        case .button(let number, let isLong)? where isReady:
            return [.button(HandlebarEvent(Self.buttons[Int(number) - 1], .press(isLong ? .long : .short)))]
        default: return []
        }
    }

    mutating func timedOut() -> [ClusterStep] { isReady ? [] : [.refuse(Self.silent)] }
}
