import Foundation

public enum ClusterDriverID: String, Codable, CaseIterable, Sendable {
    case bajajOTC = "bajaj_otc"
    case suzukiConnect = "suzuki_connect"
    case tvsNtorq = "tvs_ntorq"
    case tripperPod = "re_tripper_pod"
    case kawasaki = "kawasaki_ble5"
    case heroXpulse = "hero_xpulse_210"
    case honda = "honda_roadsync"
    case mvAgusta = "mv_agusta"
    case openHUD = "open_hud"
}

/// One moment of navigation in no dashboard's own terms.
public struct ClusterGuidance: Sendable, Equatable {
    public enum Phase: Sendable, Equatable { case turn, rerouting, arrived }

    public var phase: Phase
    public var maneuver: Maneuver
    /// Which exit, counted from the entry.
    public var roundaboutExit: Int?
    /// Where that exit leaves, seen from the entry.
    public var roundaboutDirection: RoundaboutDirection?
    public var stepMetres: Int
    public var remainingMetres: Int
    public var remainingMinutes: Int
    public var arrivalHour24: Int
    public var arrivalMinute: Int
    public var roadText: String?
    public struct Bend: Sendable, Equatable {
        public var isLeft: Bool
        public var isHairpin: Bool

        public init(isLeft: Bool, isHairpin: Bool) {
            self.isLeft = isLeft
            self.isHairpin = isHairpin
        }
    }
    /// A bend close ahead that calls for slowing down. Only dashboards with a sign for it show it.
    public var bend: Bend?
    /// Somebody in the rider's group has asked for help.
    public var groupNeedsHelp: Bool

    public init(phase: Phase = .turn, maneuver: Maneuver, roundaboutExit: Int? = nil, roundaboutDirection: RoundaboutDirection? = nil,
                stepMetres: Int, remainingMetres: Int, remainingMinutes: Int, arrivalHour24: Int, arrivalMinute: Int,
                roadText: String? = nil, bend: Bend? = nil, groupNeedsHelp: Bool = false) {
        self.phase = phase
        self.maneuver = maneuver
        self.roundaboutExit = roundaboutExit
        self.roundaboutDirection = roundaboutDirection
        self.stepMetres = stepMetres
        self.remainingMetres = remainingMetres
        self.remainingMinutes = remainingMinutes
        self.arrivalHour24 = arrivalHour24
        self.arrivalMinute = arrivalMinute
        self.roadText = roadText
        self.bend = bend
        self.groupNeedsHelp = groupNeedsHelp
    }
}

/// What a dashboard is asked to show: packets that belong together, sent in order.
public struct ClusterDisplay: Sendable, Equatable {
    public let name: String
    /// Words that go first, but only when they change and now and then: repeating them
    /// every time makes a Ntorq's arrow flicker.
    public let words: [[UInt8]]
    public let packets: [[UInt8]]
    /// Sent once, before the first arrow after the dashboard was cleared.
    public let opening: [[UInt8]]

    init(name: String, opening: [[UInt8]] = [], words: [[UInt8]] = [], packets: [[UInt8]]) {
        self.name = name
        self.opening = opening
        self.words = words
        self.packets = packets
    }
}

public struct ClusterClock: Sendable, Equatable {
    public var hour24: Int
    public var minute: Int
    public var second: Int
    public var day: Int
    public var month: Int
    public var year: Int

    public init(hour24: Int, minute: Int, second: Int, day: Int = 1, month: Int = 1, year: Int = 2026) {
        // Every dashboard gets these as single bytes.
        self.hour24 = min(max(hour24, 0), 23)
        self.minute = min(max(minute, 0), 59)
        self.second = min(max(second, 0), 59)
        self.day = min(max(day, 1), 31)
        self.month = min(max(month, 1), 12)
        self.year = min(max(year, 0), 9_999)
    }

    public init(_ date: Date, _ calendar: Calendar) {
        let c = calendar.dateComponents([.hour, .minute, .second, .day, .month, .year], from: date)
        self.init(hour24: c.hour ?? 0, minute: c.minute ?? 0, second: c.second ?? 0, day: c.day ?? 1, month: c.month ?? 1,
                  year: c.year ?? 2026)
    }

    var hour12: Int { hour24 % 12 == 0 ? 12 : hour24 % 12 }
    var isPM: Bool { hour24 >= 12 }
}

/// Where a kind of dashboard is found and what it needs from the link.
public struct ClusterProfile: Sendable, Equatable {
    public let id: ClusterDriverID
    /// For the rider, such as "Suzuki Ride Connect".
    public let name: String
    /// Not confirmed with this app on a real bike. Changed only as docs/dashboard-validation.md says.
    public let isExperimental: Bool
    /// Bluetooth identifiers, the short form where there is one.
    public let service: String
    public let write: String
    public let notify: String?
    public let minimumWriteLength: Int
    /// The bike answers by writing to a service on the phone.
    public let answersOnPhone: Bool
    /// Services needed besides `service`.
    public var otherServices: [String] = []
    /// Its session passes presses of its buttons on.
    public var reportsButtons = false

    public static let all: [ClusterProfile] = [.bajaj, .suzuki, .tvs, .tripper, .kawasaki, .hero, .honda, .mvAgusta, .openHUD]

    public static let bajaj = ClusterProfile(
        id: .bajajOTC, name: "Bajaj Ride Connect", isExperimental: false, service: ClusterGATT.service,
        write: ClusterGATT.navigation, notify: nil, minimumWriteLength: TbtFrame.length, answersOnPhone: false)
    public static let suzuki = ClusterProfile(
        id: .suzukiConnect, name: "Suzuki Ride Connect", isExperimental: true, service: "FFF0", write: "FFF1", notify: "FFF2",
        minimumWriteLength: SuzukiFrame.length, answersOnPhone: false)
    public static let tvs = ClusterProfile(
        id: .tvsNtorq, name: "TVS SmartXonnect", isExperimental: true, service: "5456534D-5647-5341-5342-454E544F5251",
        write: "5352", notify: "5354", minimumWriteLength: 20, answersOnPhone: false)
    public static let tripper = ClusterProfile(
        id: .tripperPod, name: "Royal Enfield Tripper Pod", isExperimental: true,
        service: "01FF0100-BA5E-F4EE-5CA1-EB1E5E4B1CE0", write: "01FF0101-BA5E-F4EE-5CA1-EB1E5E4B1CE0", notify: nil,
        minimumWriteLength: TripperFrame.length, answersOnPhone: true)

    public static let kawasaki = ClusterProfile(
        id: .kawasaki, name: "Kawasaki Rideology", isExperimental: true, service: "92FAEC07-C075-4B7C-A6C2-BBD1D1A150F5",
        write: KawasakiFrame.control, notify: nil, minimumWriteLength: 45, answersOnPhone: false)
    public static let hero = ClusterProfile(
        id: .heroXpulse, name: "Hero Xpulse 210", isExperimental: true, service: "E837D9A2-9C49-4493-9547-8E6918A59CA8",
        write: "64AECB40-849A-44F1-934F-ADDC4B316423", notify: nil, minimumWriteLength: 50, answersOnPhone: false)
    public static let honda = ClusterProfile(
        id: .honda, name: "Honda RoadSync", isExperimental: true, service: "8536E103-6771-4D4B-9702-287CB5E1340F",
        write: HondaGATT.screen, notify: nil, minimumWriteLength: 60, answersOnPhone: false,
        otherServices: [HondaGATT.security, HondaGATT.assignment], reportsButtons: true)
    public static let mvAgusta = ClusterProfile(
        id: .mvAgusta, name: "MV Agusta", isExperimental: true, service: "3719", write: "2345", notify: "1234",
        minimumWriteLength: 120, answersOnPhone: false)

    /// A display the rider has built, in the place of the bike's own dashboard. See hud/SPEC.md.
    public static let openHUD = ClusterProfile(
        id: .openHUD, name: "Open HUD", isExperimental: true, service: OpenHUD.service, write: OpenHUD.frame, notify: OpenHUD.events,
        minimumWriteLength: 20, answersOnPhone: false, reportsButtons: true)

    public static func profile(_ id: ClusterDriverID) -> ClusterProfile { all.first { $0.id == id } ?? .bajaj }

    /// Whether a device of this name may be written to once it also has the service. The
    /// Suzuki and Royal Enfield service numbers are used by unrelated gadgets, so for those the
    /// name has to fit as well.
    public func accepts(name: String?) -> Bool {
        switch id {
        case .bajajOTC, .kawasaki, .honda, .openHUD: true
        // The iQube numbers its arrows differently, and there is no known way to take one away.
        case .tvsNtorq: !(name?.uppercased().contains("IQUBE") ?? false)
        case .heroXpulse: name?.uppercased().hasPrefix("MDL01") ?? false
        case .mvAgusta: name.map { $0.uppercased().contains("BRUTALE") || $0.uppercased().hasPrefix("MV") } ?? false
        case .suzukiConnect: SuzukiModel(name: name) != nil
        case .tripperPod: name?.trimmingCharacters(in: .whitespaces).uppercased() == "RE_DISP"
        }
    }

    /// A device can advertise one name and give another once connected. One that fits is enough; an iQube is refused by either.
    public func accepts(names: [String]) -> Bool {
        id == .tvsNtorq ? names.allSatisfy { accepts(name: $0) } : accepts(name: nil) || names.contains { accepts(name: $0) }
    }

    public func driver(names: [String], tvsModel: TVSModel? = nil) -> (any ClusterDriver)? {
        accepts(names: names) ? driver(name: names.first { accepts(name: $0) }, tvsModel: tvsModel) : nil
    }

    /// A guess from the advertised name alone, to label a scan. Never enough to write anything.
    public static func likely(name: String?) -> ClusterProfile? {
        if tripper.accepts(name: name) { return .tripper }
        if SuzukiModel(name: name) != nil { return .suzuki }
        if hero.accepts(name: name) { return .hero }
        let upper = name?.uppercased() ?? ""
        if upper.contains("IQUBE") { return nil }
        if upper.hasPrefix("KAWASAKI") { return .kawasaki }
        if upper.hasPrefix("HONDA BTU") { return .honda }
        if upper.contains("BRUTALE") || upper.hasPrefix("MV AGUSTA") { return .mvAgusta }
        if upper.hasPrefix("OPENHUD") { return .openHUD }
        return upper.hasPrefix("TVS") || upper.contains("NTORQ") ? .tvs : nil
    }

    /// The driver for a connected dashboard, or nil when this app must not write to it.
    /// For a TVS that includes one whose model the rider hasn't named yet.
    public func driver(name: String?, tvsModel: TVSModel? = nil) -> (any ClusterDriver)? {
        guard accepts(name: name) else { return nil }
        switch id {
        case .bajajOTC: return nil
        case .suzukiConnect: return SuzukiModel(name: name).map(SuzukiDriver.init)
        case .tvsNtorq:
            switch tvsModel {
            case .ntorq, .jupiter, .raider: return NtorqDriver()
            case .apache160: return ApacheDriver()
            case nil: return nil
            }
        case .tripperPod: return TripperDriver()
        case .kawasaki: return KawasakiDriver()
        case .heroXpulse: return HeroDriver()
        case .honda: return HondaDriver()
        case .mvAgusta: return MVAgustaDriver()
        case .openHUD: return OpenHUDDriver()
        }
    }
}

/// TVS models share a Bluetooth service and say nothing about which they are, but don't all take
/// the same packets, so the rider has to say.
public enum TVSModel: String, Codable, CaseIterable, Sendable {
    case ntorq, jupiter, raider, apache160

    public var name: String {
        switch self {
        case .ntorq: "Ntorq 125"
        case .jupiter: "Jupiter 125"
        case .raider: "Raider 125"
        case .apache160: "Apache RTR 160 2V (2025 on)"
        }
    }
}

/// Turns guidance into one kind of dashboard's packets. The Bajaj dashboard has its own path
/// through `TbtFrame`; these are the others.
public protocol ClusterDriver: Sendable {
    var profile: ClusterProfile { get }
    /// Nil when the dashboard has no faithful picture for it; it is then cleared, never shown wrong.
    func display(_ guidance: ClusterGuidance) -> ClusterDisplay?
    /// Takes the last arrow away.
    var clear: [[UInt8]] { get }
    /// False when a fresh connection already starts without an arrow.
    var clearsOnConnect: Bool { get }
    /// Sent once, before anything else on a new link.
    func greeting(firstTime: Bool, clock: ClusterClock) -> [[UInt8]]
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8]
    /// The same, for dashboards that can show that somebody needs help.
    func keepalive(clock: ClusterClock, batteryBars: Int, groupNeedsHelp: Bool) -> [UInt8]
    var keepaliveInterval: Duration { get }
    /// Only while nothing else is being sent.
    var keepaliveOnlyWhenQuiet: Bool { get }
    /// How often an unchanged arrow is repeated.
    var repeatInterval: Duration { get }
    /// What the bike says that makes going on pointless; nil for everything else.
    func refusal(_ bytes: [UInt8]) -> String?
    /// Nil when subscribing to `profile.notify` is all it takes. `key` is what the bike gave last time.
    func session(key: [UInt8]?) -> (any ClusterSession)?
    /// The packet as sent, for dashboards that number them.
    func numbered(_ packet: [UInt8], _ count: Int) -> [UInt8]
}

extension ClusterDriver {
    public var clearsOnConnect: Bool { true }
    public var keepaliveOnlyWhenQuiet: Bool { false }
    public func greeting(firstTime: Bool, clock: ClusterClock) -> [[UInt8]] { [] }
    public func keepalive(clock: ClusterClock, batteryBars: Int, groupNeedsHelp: Bool) -> [UInt8] { keepalive(clock: clock, batteryBars: batteryBars) }
    public func refusal(_ bytes: [UInt8]) -> String? { nil }
    public func session(key: [UInt8]?) -> (any ClusterSession)? { nil }
    public func numbered(_ packet: [UInt8], _ count: Int) -> [UInt8] { packet }
}
