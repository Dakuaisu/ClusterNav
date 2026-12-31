/// Kawasaki's colour dashboards that show Rideology's turn-by-turn. Layout after Wazeology; see
/// docs/protocol/provenance.md.
enum KawasakiFrame {
    static let control = "ACF1B15C-10F9-4942-A32D-F9E019B95402"
    static let notify = ["3AABBB34-EAC0-40F5-9D50-3A1EE6787136", "02FAD1BD-358E-441C-B296-FE874AF38A7E",
                         "5E119EBA-35A7-4463-A7AF-7FA40A302350"]

    static func filled(_ length: Int, _ start: [UInt8]) -> [UInt8] {
        start + [UInt8](repeating: 0xFF, count: length - start.count)
    }

    /// Navigating 0, no navigation 3. Unit: metres 1, none 15.
    static func turn(flag: UInt8, icon: UInt8, unit: UInt8, metres: Int) -> [UInt8] {
        var b = filled(35, [0x14, 0x08, 0x00, 0xFF, 0xFF, 0x05, 0x70])
        let m = min(max(metres, 0), 0xFFFFFF)
        b[7] = flag << 4
        b[13] = unit << 4
        b[15] = 0x05
        b[16] = 0x71
        b[17] = icon
        b[18] = UInt8(m >> 16)
        b[19] = UInt8(m >> 8 & 0xFF)
        b[20] = UInt8(m & 0xFF)
        return b
    }

    /// Voice and headset signs off, riding log off.
    static func phone(battery: UInt8) -> [UInt8] {
        var b = filled(15, [0x13, 0x0C, 0x00, 0xFF, 0xFF, 0x05, 0x00])
        b[7] = battery << 4 | 15
        b[8] = 0x30
        return b
    }

    static let questions: [[UInt8]] = {
        var service = filled(45, [0x1E, 0x2A, 0x01, 0xFF, 0xFF, 0x05, 0x0C, 0x00])
        service.replaceSubrange(15...17, with: [0x05, 0x0D, 0x00])
        service.replaceSubrange(25...27, with: [0x05, 0x0E, 0x00])
        return [[0x03, 0, 0], [0x40, 0, 0], [0x1A, 0, 0], [0x1D, 0, 0], [0x47, 0, 0], [0x41, 0, 0],
                filled(15, [0x1B, 0x0C, 0x00, 0xFF, 0xFF, 0x05, 0x0A, 0x00]), filled(45, [0x48, 0x2A, 0x00, 0xFF, 0xFF, 0x05, 0x09, 0x00]),
                service, [0x45, 0, 0]]
    }()
}

struct KawasakiDriver: ClusterDriver {
    var profile: ClusterProfile { .kawasaki }
    var keepaliveInterval: Duration { .seconds(5) }
    var repeatInterval: Duration { .seconds(5) }

    func icon(_ g: ClusterGuidance) -> UInt8? {
        switch g.maneuver {
        case .straight: return 0
        case .turnLeft: return 1
        case .turnRight: return 2
        case .sharpLeft: return 3
        case .sharpRight: return 4
        case .slightLeft: return 5
        case .slightRight: return 6
        case .uTurnLeft: return 7
        case .uTurnRight: return 8
        case .keepLeft, .forkLeft: return 9
        case .keepRight, .forkRight: return 10
        case .rampLeft: return 14
        case .rampRight: return 15
        case .roundaboutClockwise, .roundaboutCounterClockwise:
            guard let exit = g.roundaboutExit, (1...12).contains(exit) else { return nil }
            return UInt8((g.maneuver == .roundaboutClockwise ? 17 : 29) + exit)
        case .arrival: return 43
        case .merge, .ferry, .ferryTrain, .unsupported: return nil
        }
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        switch g.phase {
        case .rerouting: return nil
        case .arrived: return ClusterDisplay(name: "Destination", packets: [KawasakiFrame.turn(flag: 0, icon: 43, unit: 1, metres: 0)])
        case .turn:
            return icon(g).map { ClusterDisplay(name: g.maneuver.rawValue, packets: [KawasakiFrame.turn(flag: 0, icon: $0, unit: 1, metres: g.stepMetres)]) }
        }
    }

    var clear: [[UInt8]] { [KawasakiFrame.turn(flag: 3, icon: 0xFF, unit: 15, metres: 0)] }
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { KawasakiFrame.phone(battery: batteryBars <= 1 ? 1 : batteryBars <= 3 ? 2 : 3) }
    func session(key: [UInt8]?) -> (any ClusterSession)? { KawasakiSession() }
}

/// Only questions: nothing here changes a setting, renames the phone or resets a pairing.
struct KawasakiSession: ClusterSession {
    private var next = 0

    mutating func start() -> [ClusterStep] { KawasakiFrame.notify.map { .listen($0) } + [.timer(milliseconds: 1)] }

    private mutating func ask() -> [ClusterStep] {
        guard next < KawasakiFrame.questions.count else {
            next += 1
            return [.ready]
        }
        defer { next += 1 }
        return [.wait(milliseconds: 50), .write(KawasakiFrame.questions[next], to: KawasakiFrame.control, response: true), .timer(milliseconds: 3_250)]
    }

    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep] {
        // Often only after a first sign that the question arrived, when the next one is already on its way.
        if bytes.first == 0x1A, bytes.count >= 14, bytes[12] >> 4 == 15 { return [.refuse("This Kawasaki's dashboard can't show directions.")] }
        guard next >= 1, next <= KawasakiFrame.questions.count, let kind = bytes.first else { return [] }
        let asked = KawasakiFrame.questions[next - 1][0]
        guard kind == asked || kind == 0x20 && bytes.count > 3 && bytes[3] == asked else { return [] }
        return ask()
    }

    /// Some models leave some questions unanswered.
    mutating func timedOut() -> [ClusterStep] { next <= KawasakiFrame.questions.count ? ask() : [] }
}
