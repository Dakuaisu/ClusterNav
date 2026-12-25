import Foundation

/// Royal Enfield Tripper Pod: 18 bytes and a CRC-16/CCITT-FALSE, high byte first. Layout after
/// WazeTripper; see docs/protocol/provenance.md. The larger Tripper Dash is a different device.
enum TripperFrame {
    static let length = 20

    static func make(_ start: [UInt8]) -> [UInt8] {
        let content = start + [UInt8](repeating: 0, count: 18 - start.count)
        let crc = crc16(content)
        return content + [UInt8(crc >> 8), UInt8(crc & 0xFF)]
    }

    static func crc16(_ bytes: [UInt8]) -> UInt16 {
        bytes.reduce(UInt16(0xFFFF)) { crc, byte in
            (0..<8).reduce(crc ^ UInt16(byte) << 8) { value, _ in value & 0x8000 != 0 ? value << 1 ^ 0x1021 : value << 1 }
        }
    }

    static func isValid(_ bytes: [UInt8]) -> Bool {
        bytes.count == length && make(Array(bytes.prefix(18))) == bytes
    }

    static let ping = make([0x03])
    static let showPIN = make([0x21, 0x01])
    static let resume = make([0x21, 0x00])
    static let askIdentity = make([0x30])

    static func pin(_ digits: String) -> [UInt8]? {
        // Some keyboards type digits of their own.
        let values = digits.compactMap(\.wholeNumberValue)
        guard values.count == 6, digits.count == 6, values.allSatisfy({ (0...9).contains($0) }) else { return nil }
        return make([0x20] + values.map { 0x30 + UInt8($0) })
    }

    /// The half of the day is in the top two bits, as the maker's iPhone app sends it.
    static func time(_ clock: ClusterClock) -> [UInt8] {
        make([0x50, UInt8(clock.hour12) | (clock.isPM ? 0x80 : 0x40), UInt8(clock.minute)])
    }

    /// Metres up to 999, then tenths of a kilometre.
    static func distance(_ metres: Int) -> [UInt8] {
        let m = max(metres, 0), value = min(m <= 999 ? m : m / 100, 0xFEFF)
        return [UInt8(value >> 8), UInt8(value & 0xFF), m <= 999 ? 1 : 2]
    }
}

struct TripperDriver: ClusterDriver {
    var profile: ClusterProfile { .tripper }
    var keepaliveInterval: Duration { .seconds(2) }
    var keepaliveOnlyWhenQuiet: Bool { true }
    var repeatInterval: Duration { .seconds(1) }

    func icon(_ g: ClusterGuidance) -> UInt8? {
        switch g.maneuver {
        case .arrival: 0x00
        case .straight: 0x09
        case .turnLeft: 0x14
        case .turnRight: 0x15
        case .sharpLeft: 0x16
        case .sharpRight: 0x17
        case .slightLeft: 0x18
        case .slightRight: 0x19
        case .keepLeft: 0x28
        case .keepRight: 0x27
        case .forkLeft: 0x06
        case .forkRight: 0x05
        case .rampLeft: 0x2E
        case .rampRight: 0x2D
        case .merge: 0x1B
        case .uTurnRight: 0x1A
        case .uTurnLeft: 0x3D
        case .ferry: 0x3E
        case .ferryTrain: 0x3F
        // Drawn with the number of the exit, so an unknown one can't be shown.
        case .roundaboutClockwise: exit(g).map { 0x0B + $0 - 1 }
        case .roundaboutCounterClockwise: exit(g).map { 0x32 + $0 - 1 }
        case .unsupported: nil
        }
    }

    private func exit(_ g: ClusterGuidance) -> UInt8? {
        g.roundaboutExit.flatMap { (1...9).contains($0) ? UInt8($0) : nil }
    }

    /// The Pod draws a turn more strongly the closer it is.
    static func emphasis(_ metres: Int) -> UInt8 {
        switch metres {
        case ...10: 0x50
        case ...20: 0x40
        case ...45: 0x30
        case ...70: 0x20
        case ...95: 0x10
        default: 0
        }
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        switch g.phase {
        case .rerouting:
            return ClusterDisplay(name: "Finding a new route", packets: clear)
        case .arrived:
            return ClusterDisplay(name: "Destination", packets: [Self.navigation(0x00, step: 0, remaining: 0)])
        case .turn:
            guard let icon = icon(g) else { return nil }
            return ClusterDisplay(name: g.maneuver.rawValue, packets: [Self.navigation(icon, step: g.stepMetres, remaining: g.remainingMetres)])
        }
    }

    static func navigation(_ icon: UInt8, step: Int, remaining: Int, night: Bool = false) -> [UInt8] {
        // No next turn and no distance to it; 41 as every known navigation packet has.
        TripperFrame.make([0x10, 0x11, icon] + TripperFrame.distance(step) + [emphasis(step) + (night ? 1 : 0), 0xFF, 0xFF, 0xFF, 0x41]
                          + TripperFrame.distance(remaining))
    }

    /// The "recalculating" picture, which replaces an arrow at once. The Pod has no way back to its
    /// clock: it drops the link about five seconds later and shows it when connected again.
    var clear: [[UInt8]] { [TripperFrame.make([0x10, 0x11, 0x1C])] }
    /// A Pod that has just connected shows its clock.
    var clearsOnConnect: Bool { false }

    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { TripperFrame.ping }
}

/// Getting a Tripper Pod to listen: once with the code it shows, afterwards without.
public struct TripperHandshake: Sendable, Equatable {
    public enum Step: Sendable, Equatable {
        /// The Pod shows six digits for the rider to type in.
        case needsPIN(wasWrong: Bool)
        case checkingPIN
        case done
    }

    public private(set) var step: Step

    /// The first packets, to be sent a moment apart.
    public static func begin(paired: Bool, clock: ClusterClock) -> (TripperHandshake, [[UInt8]]) {
        paired ? (TripperHandshake(step: .done), [TripperFrame.resume, TripperFrame.time(clock), TripperFrame.askIdentity])
            : (TripperHandshake(step: .needsPIN(wasWrong: false)), [TripperFrame.showPIN])
    }

    /// Nil for anything but six digits, or when no code is wanted.
    public mutating func enter(_ digits: String) -> [UInt8]? {
        guard case .needsPIN = step, let packet = TripperFrame.pin(digits) else { return nil }
        step = .checkingPIN
        return packet
    }

    /// What the Pod wrote. Only its own yes counts as paired. Returns what to send next.
    public mutating func received(_ bytes: [UInt8], clock: ClusterClock) -> [[UInt8]] {
        guard step == .checkingPIN, TripperFrame.isValid(bytes), bytes[0] == 0x20 else { return [] }
        guard bytes[1] == 0x01 else {
            step = .needsPIN(wasWrong: true)
            return [TripperFrame.showPIN]
        }
        step = .done
        return [TripperFrame.time(clock), TripperFrame.ping, TripperFrame.askIdentity]
    }

    /// The Pod never answered the code.
    public mutating func gaveNoAnswer() {
        if step == .checkingPIN { step = .needsPIN(wasWrong: false) }
    }

    /// Keeps the link open while the rider types.
    public static let keepOpen = TripperFrame.ping
}
