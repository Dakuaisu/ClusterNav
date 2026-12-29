import Foundation

/// The dashboard as its Bluetooth name describes it: 12 characters, such as "SBM21" and seven more.
public struct SuzukiModel: Sendable, Equatable {
    /// A dashboards invert the checksum and take a shorter status packet.
    public enum Family: Sendable, Equatable { case a, b }

    public let family: Family
    public let name: String
    /// The part of the Bluetooth name that says which model it is. The rest is a serial number.
    public let code: String
    /// These draw two of the pictures under other numbers.
    let usesAccessIcons: Bool

    private static let known: [(code: String, name: String, access: Bool)] = [
        ("BS4", "Access", true), ("AS21", "Access", true), ("AS01", "Access 125", false), ("AS02", "Access 125", false),
        ("AS11", "Burgman Street", false), ("AS12", "Burgman Street", false),
        ("BS11", "Burgman Street", false), ("BS12", "Burgman Street", false), ("BS21", "Avenis", false), ("BS22", "Avenis", false),
        ("BS31", "Burgman Street EX", false), ("BS32", "Burgman Street EX", false), ("BS51", "Burgman Street", true),
        ("BM01", "V-Strom SX", false), ("BM11", "Gixxer", false), ("BM21", "Gixxer 250", false), ("BM22", "Gixxer 250", false),
    ]

    /// Nil for anything not on the list. That includes the colour (TFT) scooters, "SC…": owners
    /// report that they take these packets and draw nothing.
    public init?(name: String?) {
        guard let name = name?.trimmingCharacters(in: .whitespaces).uppercased(), name.count == 12, name.hasPrefix("S"),
              let model = Self.known.first(where: { name.dropFirst().hasPrefix($0.code) }) else { return nil }
        family = model.code.hasPrefix("A") ? .a : .b
        self.name = model.name
        code = model.code
        usesAccessIcons = model.access
    }
}

/// 30 bytes: A5, a type, 26 bytes of content, a checksum over bytes 1 to 27, 7F. Layout after
/// Zuki Nav; see docs/protocol/provenance.md.
enum SuzukiFrame {
    static let length = 30

    static func make(_ type: Character, _ family: SuzukiModel.Family, _ fill: (inout [UInt8]) -> Void) -> [UInt8] {
        var b = [UInt8](repeating: 0, count: length)
        b[0] = 0xA5
        b[1] = type.asciiValue ?? 0
        fill(&b)
        let sum = b[1...27].reduce(UInt8(0)) { $0 &+ $1 }
        b[28] = family == .a ? 255 - sum : sum
        b[29] = 0x7F
        return b
    }

    static func put(_ text: String, at offset: Int, into b: inout [UInt8]) {
        for (i, byte) in text.utf8.enumerated() where offset + i < b.count { b[offset + i] = byte }
    }

    /// Four characters and a unit: "0350" M, "02.5" K, "12.3" K, "0123" K.
    static func distance(_ metres: Int) -> (digits: String, unit: String) {
        let m = max(metres, 0)
        if m < 1_000 { return (String(format: "%04d", m), "M") }
        if m < 100_000 { return (String(format: "%02d.%d", m / 1_000, m / 100 % 10), "K") }
        return (String(format: "%04d", min(m / 1_000, 9_999)), "K")
    }
}

struct SuzukiDriver: ClusterDriver {
    let model: SuzukiModel
    var profile: ClusterProfile { .suzuki }
    var keepaliveInterval: Duration { .seconds(2) }
    var repeatInterval: Duration { .milliseconds(800) }

    init(_ model: SuzukiModel) { self.model = model }

    static let straight: UInt8 = 8
    static let destination: UInt8 = 9
    /// Drawn as an exclamation mark.
    static let warning: UInt8 = 46

    func icon(_ g: ClusterGuidance) -> UInt8? {
        switch g.maneuver {
        case .turnLeft: 1
        case .sharpLeft: 2
        case .slightLeft: 3
        case .turnRight: 4
        case .sharpRight: 5
        case .slightRight: 6
        case .uTurnLeft: 7
        case .straight: Self.straight
        case .arrival: Self.destination
        case .rampRight: 10
        case .rampLeft: model.usesAccessIcons ? 38 : 44
        case .keepLeft, .forkLeft: 27
        case .keepRight, .forkRight: 28
        case .uTurnRight: 39
        case .ferry: 43
        // Drawn with the exit at its real angle.
        case .roundaboutClockwise:
            switch g.roundaboutDirection {
            case .sharpLeft: 20
            case .left: 21
            case .slightLeft: 22
            case .straight: 23
            case .slightRight: 24
            case .right: 25
            case .sharpRight, .uTurn: 26
            case nil: nil
            }
        // Anticlockwise ones are blank on a tested Gixxer; merging has no side here.
        case .roundaboutCounterClockwise, .merge, .ferryTrain, .unsupported: nil
        }
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        switch g.phase {
        case .rerouting:
            return ClusterDisplay(name: "Finding a new route", packets: [navigation(Self.warning, 0, 0, nil, status: "2")])
        case .arrived:
            return ClusterDisplay(name: "Destination", packets: [navigation(Self.destination, 0, 0, (g.arrivalHour24, g.arrivalMinute), status: "5")])
        case .turn:
            guard let icon = icon(g) else { return nil }
            return ClusterDisplay(name: g.maneuver.rawValue, packets: [
                navigation(icon, g.stepMetres / 10 * 10, g.remainingMetres, (g.arrivalHour24, g.arrivalMinute))])
        }
    }

    func navigation(_ icon: UInt8, _ step: Int, _ remaining: Int, _ arrival: (hour24: Int, minute: Int)?, status: String = "1",
                    active: Bool = true) -> [UInt8] {
        SuzukiFrame.make("1", model.family) { b in
            b.replaceSubrange(2...27, with: [UInt8](repeating: 0xFF, count: 26))
            b[2] = icon
            let near = SuzukiFrame.distance(step), far = SuzukiFrame.distance(remaining)
            SuzukiFrame.put(near.digits + near.unit, at: 4, into: &b)
            let clock = arrival.map { ClusterClock(hour24: $0.hour24, minute: $0.minute, second: 0) }
            SuzukiFrame.put(clock.map { String(format: "%02d%02d", $0.hour12, $0.minute) + ($0.isPM ? "PM" : "AM") } ?? "000000", at: 9, into: &b)
            SuzukiFrame.put(far.digits + far.unit, at: 18, into: &b)
            SuzukiFrame.put(status + (active ? "1" : "0"), at: 23, into: &b)
        }
    }

    /// The maker's app repeats this too; one alone may be missed.
    var clear: [[UInt8]] { Array(repeating: navigation(Self.straight, 0, 0, nil, active: false), count: 10) }

    func greeting(firstTime: Bool, clock: ClusterClock) -> [[UInt8]] { [hello("Rider", firstTime: firstTime)] }

    func hello(_ name: String, firstTime: Bool) -> [UInt8] {
        SuzukiFrame.make("6", model.family) { b in
            SuzukiFrame.put(String(decoding: GeneralStatusEncoder.utf8Prefix(name, maxBytes: 20), as: UTF8.self), at: 2, into: &b)
            b.replaceSubrange(22...26, with: [UInt8](repeating: 0xFF, count: 5))
            SuzukiFrame.put(firstTime ? "F" : "R", at: 27, into: &b)
        }
    }

    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { status(clock, batteryBars: batteryBars, signalBars: 3) }

    func status(_ clock: ClusterClock, batteryBars: Int, signalBars: Int) -> [UInt8] {
        SuzukiFrame.make("3", model.family) { b in
            b.replaceSubrange(2...27, with: [UInt8](repeating: 0xFF, count: 26))
            SuzukiFrame.put("\(min(max(batteryBars, 0), 3))N", at: 2, into: &b)
            b[7] = signalBars == 0 && model.family == .b ? 0 : 0x30 + UInt8(min(max(signalBars, 0), 3))
            SuzukiFrame.put(String(format: "%02d%02d%02dNN", clock.hour12, clock.minute, clock.second), at: 8, into: &b)
            if model.family == .b {
                // No weather, no temperature.
                b[21] = 0
                b[22] = 0
                b[23] = 1
            }
        }
    }
}
