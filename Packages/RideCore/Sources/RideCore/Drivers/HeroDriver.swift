import Foundation

/// Hero Xpulse 210: text between two line feeds. Layout after EasyTurnbyTurn; see
/// docs/protocol/provenance.md. It never drops an old picture by itself.
struct HeroDriver: ClusterDriver {
    var profile: ClusterProfile { .hero }
    var keepaliveInterval: Duration { .seconds(3) }
    /// Its phone status takes the place of the arrow.
    var keepaliveOnlyWhenQuiet: Bool { true }
    var repeatInterval: Duration { .milliseconds(800) }

    /// Only letters that two riders independently saw drawn the same way.
    static func letter(_ maneuver: Maneuver) -> Character? {
        switch maneuver {
        case .straight: "G"
        case .turnLeft: "I"
        case .turnRight: "J"
        case .slightLeft: "C"
        case .slightRight: "D"
        case .sharpLeft: "E"
        case .sharpRight: "F"
        case .uTurnLeft: "O"
        case .uTurnRight: "P"
        case .keepLeft, .forkLeft: "Q"
        case .keepRight, .forkRight: "R"
        case .rampLeft: "K"
        case .rampRight: "L"
        case .ferry: "Y"
        case .arrival: "H"
        case .roundaboutClockwise, .roundaboutCounterClockwise, .merge, .ferryTrain, .unsupported: nil
        }
    }

    /// Five characters and a unit, in the steps the maker's app uses: "0500 " 1, "01.2 " k.
    static func distance(_ metres: Int) -> String {
        let m = min(max(metres, 0), 9_999_000)
        if m >= 975 { return pad(kilometres(m) + " ") + "k" }
        let step = m <= 100 ? 5 : m <= 300 ? 10 : 50
        return pad("\(max(Int((Double(m) / Double(step)).rounded()) * step, step)) ") + "1"
    }

    static func remaining(_ metres: Int) -> String {
        let m = min(max(metres, 0), 9_999_000)
        return m <= 999 ? pad("\(m)") + "1" : pad(kilometres(m)) + "k"
    }

    private static func kilometres(_ m: Int) -> String {
        let km = Double(m) / 1_000
        if m > 9_500 { return "\(Int(km.rounded(.toNearestOrEven)))" }
        // A half goes the way the stored number leans (1.05 is a little more, 1.15 a little less), as in the maker's app.
        let lean = (-Double(m)).addingProduct(km, 1_000), tenths = m / 100
        let up = m % 100 > 50 || m % 100 == 50 && (lean > 0 || lean == 0 && tenths % 2 == 1)
        let shown = tenths + (up ? 1 : 0)
        return shown % 10 == 0 ? "\(shown / 10)" : "\(shown / 10).\(shown % 10)"
    }

    private static func pad(_ text: String) -> String { String(repeating: "0", count: max(5 - text.count, 0)) + text }

    /// Letters, digits and . , - only: a "/" sends the dashboard back to its start page.
    static func road(_ name: String) -> String {
        let plain = name.folding(options: .diacriticInsensitive, locale: nil).map { c -> Character in
            c.isASCII && (c.isLetter || c.isNumber) || ".,-".contains(c) ? c : " "
        }
        let text = String(String(plain).split(separator: " ").joined(separator: " ").prefix(18)).trimmingCharacters(in: .whitespaces)
        return text + String(repeating: "~", count: 18 - text.count)
    }

    static func navigation(_ letter: Character, step: Int, clock: ClusterClock?, remaining: Int, road: String) -> [UInt8] {
        let still = letter == "G" || letter == "H"
        let time = clock.map { String(format: "%02d", $0.hour12) + ($0.isPM ? "p" : "a") + String(format: "%02d", $0.minute) } ?? "00a00"
        return frame("1\(letter)" + (still ? "000001" : distance(step)) + time + "m000" + self.remaining(remaining) + "~~~~~04" + self.road(road))
    }

    private static func frame(_ body: String) -> [UInt8] { [0x0A] + Array(body.utf8) + [0x0A] }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        let clock = ClusterClock(hour24: g.arrivalHour24, minute: g.arrivalMinute, second: 0)
        switch g.phase {
        case .rerouting: return ClusterDisplay(name: "Finding a new route", packets: [Self.navigation("B", step: 0, clock: nil, remaining: 0, road: "")])
        case .arrived: return ClusterDisplay(name: "Destination", packets: [Self.navigation("H", step: 0, clock: clock, remaining: 0, road: "")])
        case .turn:
            return Self.letter(g.maneuver).map {
                ClusterDisplay(name: g.maneuver.rawValue, packets: [Self.navigation($0, step: g.stepMetres, clock: clock, remaining: g.remainingMetres,
                                                                                   road: g.roadText ?? "")])
            }
        }
    }

    /// The maker's "cancelled" alone leaves a straight arrow; the phone status then replaces it.
    var clear: [[UInt8]] { [Self.navigation("G", step: 0, clock: nil, remaining: 0, road: ""), Self.phone(batteryBars: 2)] }

    static func phone(batteryBars: Int) -> [UInt8] { frame("3\(min(max(batteryBars, 0), 4))0" + String(repeating: "~", count: 18)) }
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { Self.phone(batteryBars: batteryBars) }
    func session(key: [UInt8]?) -> (any ClusterSession)? { HeroSession() }
}

/// The dashboard's serial link: each side allows the other a number of packets.
struct HeroSession: ClusterSession {
    static let data = "B792A4BB-DB87-436A-9066-DB63C5FB3F00"
    static let credits = "F535DD6E-7975-4ABD-9719-491E38A81179"
    static let bikeCredits = "36E8614B-2DED-45C1-9AD3-C9F59A01F21E"

    mutating func start() -> [ClusterStep] {
        [.listen(Self.bikeCredits), .listen(Self.data), .write([10], to: Self.credits, response: true), .ready]
    }

    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep] {
        characteristic == Self.data ? [.write([1], to: Self.credits, response: true)] : []
    }
}
