import Foundation

/// MV Agusta: a word and its fields. Layout after VegaBridge; see docs/protocol/provenance.md.
struct MVAgustaDriver: ClusterDriver {
    var profile: ClusterProfile { .mvAgusta }
    var keepaliveInterval: Duration { .seconds(15) }
    var keepaliveOnlyWhenQuiet: Bool { true }
    var repeatInterval: Duration { .seconds(1) }

    static func frame(_ command: String, _ fields: String...) -> [UInt8] {
        Array(("\r" + command + fields.map { "\u{1E}" + $0 }.joined() + "\r").utf8)
    }

    static func icon(_ g: ClusterGuidance) -> String? {
        switch g.maneuver {
        case .straight: return "straight"
        // It has no sharp turn; the maker's app shows a U-turn for one.
        case .turnLeft, .sharpLeft: return "turn-left"
        case .turnRight, .sharpRight: return "turn-right"
        case .slightLeft, .keepLeft, .forkLeft, .rampLeft: return "turn-slight-left"
        case .slightRight, .keepRight, .forkRight, .rampRight: return "turn-slight-right"
        case .uTurnLeft: return "uturn-left"
        case .uTurnRight: return "uturn-right"
        case .roundaboutClockwise, .roundaboutCounterClockwise:
            guard let exit = g.roundaboutExit, (1...12).contains(exit) else { return nil }
            // Named after the side of the road one rides on.
            return "roundabout-\(g.maneuver == .roundaboutClockwise ? "left" : "right")-\(exit)"
        case .arrival: return "Finish"
        case .merge, .ferry, .ferryTrain, .unsupported: return nil
        }
    }

    private static func plain(_ text: String) -> String {
        String(text.folding(options: .diacriticInsensitive, locale: nil).filter { $0.isASCII && !$0.isNewline && ($0.asciiValue ?? 0) >= 0x20 }.prefix(35))
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        if g.phase == .rerouting { return ClusterDisplay(name: "Finding a new route", packets: [Self.frame("RENAVI", "", "", "")]) }
        let arrived = g.phase == .arrived
        guard let icon = arrived ? "Finish" : Self.icon(g) else { return nil }
        let road = arrived ? "" : Self.plain(g.roadText ?? "")
        func left(_ value: Int) -> String { arrived ? "0" : "\(max(value, 0))" }
        return ClusterDisplay(
            name: icon,
            // It asks for the destination's position. That stays on the phone: zeros, as in VegaBridge's own tests.
            opening: [Self.frame("DEST", "", "0.000000", "0.000000"), Self.frame("REM", "", "\(max(g.remainingMetres, 0))", "")],
            words: [Self.frame("SM1", "\(g.arrivalHour24 * 60 + g.arrivalMinute)", "\(max(g.remainingMinutes, 0))", "")],
            packets: [Self.frame("NAVI", icon, road.isEmpty ? "" : road + "\n", road),
                      Self.frame("SM", "0", "\(max(g.remainingMetres, 0))", "\(max(g.stepMetres, 0))")])
    }

    var clear: [[UInt8]] { [Self.frame("FINISH", "", "", "")] }
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { Self.frame("PING", "", "", "") }
}
