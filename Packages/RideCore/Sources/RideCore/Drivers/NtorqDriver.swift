import Foundation

/// TVS Ntorq 125: 20-byte packets without a checksum. Layout after Ntorq Companion; see
/// docs/protocol/provenance.md.
struct NtorqDriver: ClusterDriver {
    var profile: ClusterProfile { .tvs }
    var keepaliveInterval: Duration { .seconds(2) }
    var repeatInterval: Duration { .milliseconds(1_500) }

    static func arrow(_ maneuver: Maneuver) -> (code: UInt8, words: String)? {
        switch maneuver {
        case .turnLeft: (0, "TURN LEFT")
        case .sharpLeft: (1, "SHARP LEFT")
        case .slightLeft, .keepLeft, .forkLeft, .rampLeft: (2, "KEEP LEFT")
        case .turnRight: (3, "TURN RIGHT")
        case .sharpRight: (4, "SHARP RT")
        case .slightRight, .keepRight, .forkRight, .rampRight: (5, "KEEP RIGHT")
        case .uTurnLeft, .uTurnRight: (6, "U-TURN")
        case .straight: (7, "STRAIGHT")
        case .arrival: (8, "ARRIVING")
        case .roundaboutClockwise, .roundaboutCounterClockwise, .merge, .ferry, .ferryTrain, .unsupported: nil
        }
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        let code: UInt8, words: String
        switch g.phase {
        case .rerouting:
            return message("REROUTING", "", arrow: 7, step: 0, remaining: 0, minutes: 0)
        case .arrived:
            return message("ARRIVED", "", arrow: 8, step: 0, remaining: 0, minutes: 0)
        case .turn:
            if g.maneuver == .roundaboutClockwise || g.maneuver == .roundaboutCounterClockwise {
                // The pictures for these haven't been seen on a bike. The exit in words can't mislead.
                guard let exit = g.roundaboutExit, (1...9).contains(exit) else { return nil }
                (code, words) = (7, "RNDABT X\(exit)")
            } else {
                guard let arrow = Self.arrow(g.maneuver) else { return nil }
                (code, words) = arrow
            }
        }
        return message(words, g.roadText ?? "", arrow: code, step: g.stepMetres, remaining: g.remainingMetres, minutes: g.remainingMinutes)
    }

    private func message(_ first: String, _ second: String, arrow: UInt8, step: Int, remaining: Int, minutes: Int) -> ClusterDisplay {
        let second = Self.clean(second)
        return ClusterDisplay(name: first, words: [Self.text(first, id: 0x4F)] + (second.isEmpty ? [] : [Self.text(second, id: 0x50)]),
                              packets: [Self.control(step: step, minutes: minutes, remaining: remaining, arrow: arrow,
                                                     rows: second.isEmpty ? 1 : 2, active: true)])
    }

    static func control(step: Int, minutes: Int, remaining: Int, arrow: UInt8, rows: Int, active: Bool) -> [UInt8] {
        var b = [UInt8](repeating: 0, count: 20)
        b[0] = 0x5A
        b[1] = 0x4E
        let step = min(max(step, 0), 0xFFFF), minutes = min(max(minutes, 0), 0xFFFF)
        let remaining = min(max(remaining <= 0 ? step : remaining, 0), 0xFFFFFF)
        b[2] = UInt8(step >> 8)
        b[3] = UInt8(step & 0xFF)
        b[4] = UInt8(minutes >> 8)
        b[5] = UInt8(minutes & 0xFF)
        b[6] = UInt8(remaining >> 16)
        b[7] = UInt8(remaining >> 8 & 0xFF)
        b[8] = UInt8(remaining & 0xFF)
        b[9] = arrow
        b[10] = UInt8(rows)
        b[11] = active ? 1 : 0
        b[19] = 0xFF
        return b
    }

    static func text(_ text: String, id: UInt8) -> [UInt8] {
        var b = [UInt8](repeating: 0, count: 20)
        b[0] = 0x5B
        b[1] = id
        for (i, byte) in clean(text).utf8.enumerated() { b[2 + i] = byte }
        b[19] = 0xFF
        return b
    }

    /// Plain letters, digits and + - < > ^, at most 17 of them; accents dropped, the rest a space.
    static func clean(_ text: String) -> String {
        let plain = text.folding(options: .diacriticInsensitive, locale: nil).unicodeScalars.map { scalar -> Character in
            scalar.isASCII && (scalar.properties.isAlphabetic || scalar.properties.numericType != nil || "+-<>^".unicodeScalars.contains(scalar))
                ? Character(scalar) : " "
        }
        return String(String(plain).split(separator: " ").joined(separator: " ").prefix(17)).trimmingCharacters(in: .whitespaces)
    }

    var clear: [[UInt8]] { [Self.control(step: 0, minutes: 0, remaining: 0, arrow: 7, rows: 1, active: false)] }

    func greeting(firstTime: Bool, clock: ClusterClock) -> [[UInt8]] { [keepalive(clock: clock, batteryBars: 4)] }

    /// Sets the dashboard's clock; without it the bike drops the link after a while.
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] {
        var b = [UInt8](repeating: 0, count: 20)
        b[0] = 0x5B
        b[1] = 0x4A
        b[2] = 4 << 4 | UInt8(min(max(batteryBars, 0), 9))
        b[5] = 2
        b[6] = UInt8(clock.hour12)
        b[7] = UInt8(clock.minute)
        b[8] = UInt8(clock.second)
        b[9] = clock.isPM ? 1 : 0
        b[12] = UInt8(clock.day)
        b[13] = UInt8(clock.month)
        b[14] = UInt8(clock.year % 100)
        b[19] = 0xFF
        return b
    }

    /// Some models want proof that the maker's own app is talking. That needs a key that belongs
    /// to TVS, so those stay out of reach.
    func refusal(_ bytes: [UInt8]) -> String? {
        bytes.count >= 18 && (bytes[0] == 0x9A || bytes[0] == 0x9B) && bytes[1] == 0xF2
            ? "This TVS dashboard only accepts the TVS Connect app." : nil
    }
}
