import Foundation
import Observation
import RideCore

/// A friend as drawn on the map.
struct GroupMarker: Equatable, Identifiable {
    let id: UUID
    let name: String
    let detail: String
    let slot: Int
    let coordinate: Coordinate
    /// Degrees; nil when they aren't moving or it isn't known.
    let course: Double?
    let stale: Bool
}

/// The group this rider shares their position with. Nothing is sent before the rider
/// joins, and nothing after they leave, end the ride, or twelve hours pass.
@MainActor
@Observable
final class GroupRide {
    enum Connection: Equatable {
        case connecting, online, offline
    }

    struct Banner: Equatable, Identifiable {
        let id = UUID()
        let text: String
        let urgent: Bool
    }

    /// Kept on the phone so a crash or an early goodbye can be undone; never rejoined by itself.
    struct Membership: Codable, Equatable {
        let invite: GroupInvite
        let rider: UUID
        let joinedAt: Date
    }

    private(set) var membership: Membership?
    private(set) var connection = Connection.offline
    private(set) var roster = GroupRoster()
    private(set) var banner: Banner?
    private(set) var problem: String?
    private(set) var rejoinable: Membership?
    /// Ticks while in a group, so ages on screen keep counting.
    private(set) var now: MonotonicInstant
    /// A link that was opened; joining still needs a tap.
    var offered: GroupInvite?
    var name: String {
        didSet { defaults.set(GroupMessage.cleaned(name), forKey: Self.nameKey) }
    }
    var warnsWhenFarBehind: Bool {
        didSet { defaults.set(warnsWhenFarBehind, forKey: Self.warnKey) }
    }

    /// Location sharing should start or stop.
    @ObservationIgnored var onSharingChange: ((Bool) -> Void)?
    /// Riders or the meeting point changed and the map should follow.
    @ObservationIgnored var onMapChange: (() -> Void)?
    @ObservationIgnored var speak: ((String) -> Void)?
    @ObservationIgnored var routeProgress: () -> (line: RouteLine, along: Double)? = { nil }
    @ObservationIgnored var savesEnergy: () -> Bool = { false }

    let relayHost: String?
    @ObservationIgnored private let transport: GroupTransport
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let file: RecordFile<Membership>
    @ObservationIgnored private var position: LocationSample?
    @ObservationIgnored private var note: (sent: GroupMessage.SentNote, until: MonotonicInstant)?
    @ObservationIgnored private var lastStamp: Int64 = 0
    @ObservationIgnored private var lastSent: MonotonicInstant?
    @ObservationIgnored private var lastHeard = MonotonicInstant(offset: .zero)
    @ObservationIgnored private var lastPing = MonotonicInstant(offset: .zero)
    @ObservationIgnored private var attempts = 0
    /// The relay has let this rider in since they joined.
    @ObservationIgnored private var admitted = false
    @ObservationIgnored private var returning = false
    @ObservationIgnored private var tick: TimerToken?
    @ObservationIgnored private var retry: TimerToken?
    @ObservationIgnored private var bannerTimer: TimerToken?
    @ObservationIgnored private var warned: Set<UUID> = []

    static let lifetime: TimeInterval = 12 * 3_600
    static let farBehindMetres = 2_000.0
    static let caughtUpMetres = 1_000.0
    static let tickInterval: Duration = .seconds(2)
    static let noteLifetime: Duration = .seconds(45)
    static let silenceLimit: Duration = .seconds(40)
    static let connectLimit: Duration = .seconds(12)
    static let groupFull = 4_001
    private static let nameKey = "groupRiderName"
    private static let warnKey = "groupFarBehindWarning"

    init(relayHost: String?, transport: GroupTransport, clock: RideClock, timers: RideTimers, storage: URL,
         defaults: UserDefaults) {
        self.relayHost = relayHost
        self.transport = transport
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        now = clock.now
        name = defaults.string(forKey: Self.nameKey) ?? ""
        warnsWhenFarBehind = defaults.object(forKey: Self.warnKey) as? Bool ?? true
        file = RecordFile(directory: storage, name: "group.json", schemaVersion: 1, maxBytes: 10_000)
        if let saved = (try? file.load()) ?? nil {
            if Self.isCurrent(saved, at: clock.wallNow) { rejoinable = saved } else { try? file.delete() }
        }
        transport.onOpen = { [weak self] in self?.opened() }
        transport.onText = { [weak self] in self?.received($0) }
        transport.onAlive = { [weak self] in self?.heard() }
        transport.onClose = { [weak self] in self?.closed($0) }
    }

    var isActive: Bool { membership != nil }
    var hasName: Bool { !GroupMessage.cleaned(name).isEmpty }
    var riders: [GroupRider] { roster.riders.sorted { ($0.name, $0.slot) < ($1.name, $1.slot) } }
    var meetingPoint: GroupMessage.Meet? { roster.meet?.at == nil ? nil : roster.meet }
    var link: URL? {
        guard let membership, let relayHost else { return nil }
        return URL(string: membership.invite.link(relayHost: relayHost))
    }

    private static func isCurrent(_ membership: Membership, at now: Date) -> Bool {
        (0..<lifetime).contains(now.timeIntervalSince(membership.joinedAt))
    }

    // MARK: Joining and leaving

    func start() { join(Membership(invite: GroupInvite(), rider: UUID(), joinedAt: clock.wallNow)) }

    func join(_ invite: GroupInvite) {
        if invite == membership?.invite {
            offered = nil
            return
        }
        // The same rider coming back, not a second one beside their own ghost.
        if let rejoinable, rejoinable.invite == invite { return rejoin() }
        join(Membership(invite: invite, rider: UUID(), joinedAt: clock.wallNow))
    }

    func rejoin() {
        guard let rejoinable, Self.isCurrent(rejoinable, at: clock.wallNow) else {
            forget()
            return
        }
        join(rejoinable, returning: true)
    }

    private func join(_ new: Membership, returning: Bool = false) {
        guard relayHost != nil, hasName else { return }
        leave()
        self.returning = returning
        admitted = false
        offered = nil
        rejoinable = nil
        problem = nil
        roster = GroupRoster()
        membership = new
        try? file.save(new)
        attempts = 0
        onSharingChange?(true)
        connect()
        scheduleTick()
    }

    func leave() {
        guard let membership else { return }
        let goodbye = try? message(leaving: true).sealed(for: membership.invite)
        transport.close(after: connection == .online ? goodbye : nil)
        self.membership = nil
        rejoinable = Self.isCurrent(membership, at: clock.wallNow) ? membership : nil
        tick?.cancel()
        retry?.cancel()
        dismissBanner()
        connection = .offline
        roster = GroupRoster()
        position = nil
        note = nil
        lastSent = nil
        warned = []
        onSharingChange?(false)
        onMapChange?()
    }

    func forget() {
        rejoinable = nil
        try? file.delete()
    }

    // MARK: Telling the group

    func moved(to sample: LocationSample) {
        guard isActive else { return }
        position = sample
        if lastSent == nil { sendIfDue() }
    }

    func say(_ kind: GroupMessage.Note) {
        guard isActive else { return }
        note = (GroupMessage.SentNote(kind: kind), clock.now + Self.noteLifetime)
        send()
        show(connection == .online ? "Sent: \(Self.label(kind))" : "Will send when you're back online: \(Self.label(kind))")
    }

    /// Nil calls the meeting point off.
    func meet(at place: Coordinate?) {
        guard isActive else { return }
        roster.setMeet(GroupMessage.Meet(at: place, by: GroupMessage.cleaned(name), set: stamp()))
        send()
        onMapChange?()
    }

    var here: Coordinate? { position?.coordinate }

    private func stamp() -> Int64 {
        lastStamp = max(Int64(clock.wallNow.timeIntervalSince1970 * 1_000), lastStamp + 1)
        return lastStamp
    }

    private func message(leaving: Bool? = nil) -> GroupMessage {
        let current = position.map {
            GroupMessage.Position(at: $0.coordinate, accuracy: max($0.horizontalAccuracy, 0), speed: $0.speed, course: $0.course,
                                  age: max(clock.wallNow.timeIntervalSince($0.timestamp), 0))
        }
        if let note, clock.now >= note.until { self.note = nil }
        return GroupMessage(rider: membership?.rider ?? UUID(), sent: stamp(), name: name,
                            position: leaving == true ? nil : current, note: note?.sent, meet: roster.meet, leaving: leaving)
    }

    private func sendIfDue() {
        let moving = position.map { ($0.speed ?? 2) > 1 } ?? false
        let interval: Duration = moving ? (savesEnergy() ? .seconds(5) : .seconds(2)) : .seconds(10)
        // Half a tick of slack, or every other tick would be skipped.
        if let lastSent, clock.now.duration(since: lastSent) + .seconds(1) <= interval { return }
        send()
    }

    private func send() {
        guard connection == .online, let membership, let sealed = try? message().sealed(for: membership.invite) else { return }
        lastSent = clock.now
        transport.send(sealed)
    }

    // MARK: Connection

    private func connect() {
        guard let membership, let relayHost,
              let url = URL(string: "wss://\(relayHost)/v1/room/\(membership.invite.room)") else { return }
        connection = .connecting
        lastHeard = clock.now
        transport.connect(to: url)
    }

    private func opened() {
        guard isActive else { return }
        connection = .online
        lastHeard = clock.now
        send()
    }

    private func heard() {
        lastHeard = clock.now
        attempts = 0
        admitted = true
    }

    private func closed(_ code: Int?) {
        guard isActive else { return }
        // Someone already in keeps trying: their own lost connection can still hold their place.
        if code == Self.groupFull, !admitted {
            leave()
            if !returning { forget() }
            problem = "That group already has 16 riders."
            return
        }
        connection = .offline
        let delay = min(1 << min(attempts, 5), 30)
        attempts += 1
        retry?.cancel()
        retry = timers.schedule(after: .seconds(delay)) { [weak self] in self?.connect() }
    }

    private func scheduleTick() {
        tick?.cancel()
        tick = timers.schedule(after: Self.tickInterval) { [weak self] in self?.ticked() }
    }

    private func ticked() {
        guard let membership else { return }
        now = clock.now
        guard Self.isCurrent(membership, at: clock.wallNow) else {
            leave()
            forget()
            problem = "The group ride ended after 12 hours."
            return
        }
        scheduleTick()
        roster.prune(now: now)
        if connection != .offline, now.duration(since: lastHeard) > (connection == .connecting ? Self.connectLimit : Self.silenceLimit) {
            transport.close(after: nil)
            closed(nil)
        } else if connection == .online {
            sendIfDue()
            if now.duration(since: lastPing) >= .seconds(15) {
                lastPing = now
                transport.ping()
            }
        }
        warnAboutStragglers()
        onMapChange?()
    }

    private func received(_ frame: String) {
        guard let membership, let (message, held) = GroupMessage.open(frame: frame, invite: membership.invite),
              message.rider != membership.rider else { return }
        heard()
        now = clock.now
        for event in roster.receive(message, heldFor: held, now: now) { announce(event) }
        onMapChange?()
    }

    // MARK: News

    private func announce(_ event: GroupRoster.Event) {
        let text: String
        var urgent = false
        switch event {
        case .joined(let rider): return show("\(Self.called(rider)) joined")
        case .left(let rider): return show("\(Self.called(rider)) left the group")
        case .note(let rider, let kind):
            text = "\(Self.called(rider)): \(Self.label(kind))"
            urgent = kind == .help
        case .meet(let rider): text = "\(Self.called(rider)) set a meeting point"
        case .meetCleared(let rider): text = "\(Self.called(rider)) called off the meeting point"
        }
        show(text, urgent: urgent)
        speak?(text)
    }

    private func show(_ text: String, urgent: Bool = false) {
        // A call for help stays until it is dismissed.
        if banner?.urgent == true, !urgent { return }
        bannerTimer?.cancel()
        banner = Banner(text: text, urgent: urgent)
        guard !urgent else { return }
        bannerTimer = timers.schedule(after: .seconds(8)) { [weak self] in self?.banner = nil }
    }

    func dismissBanner() {
        bannerTimer?.cancel()
        banner = nil
    }

    private func warnAboutStragglers() {
        for rider in roster.riders where !rider.isStale(at: now) {
            guard let gap = gap(to: rider), gap.side == .behind else {
                if let gap = gap(to: rider), gap.metres < Self.caughtUpMetres { warned.remove(rider.id) }
                continue
            }
            if gap.metres < Self.caughtUpMetres { warned.remove(rider.id) }
            guard warnsWhenFarBehind, gap.metres > Self.farBehindMetres, warned.insert(rider.id).inserted else { continue }
            let text = "\(Self.called(rider.name)) is \(Int((gap.metres / 1_000).rounded())) kilometres behind"
            show(text)
            speak?(text)
        }
    }

    static func called(_ name: String) -> String { name.isEmpty ? "A rider" : name }

    static func label(_ kind: GroupMessage.Note) -> String {
        switch kind {
        case .fuel: "stopping for fuel"
        case .wait: "wait for me"
        case .goOn: "go on without me"
        case .help: "needs help"
        }
    }

    // MARK: What the screens show

    func gap(to rider: GroupRider) -> GroupGap? {
        guard let position, let place = rider.position?.at else { return nil }
        return GroupGap(from: position, to: place, route: routeProgress())
    }

    func detail(_ rider: GroupRider) -> String {
        guard rider.position != nil else { return "Waiting for GPS" }
        if rider.isStale(at: now) {
            let seconds = rider.age(at: now).components.seconds
            return seconds < 60 ? "Seen \(seconds) s ago" : "Seen \(seconds / 60) min ago"
        }
        var parts: [String] = []
        if let gap = gap(to: rider) {
            let distance = Format.distance(gap.metres)
            let relation = switch gap.side {
            case .ahead: "\(distance) ahead"
            case .behind: "\(distance) behind"
            case nil: gap.metres < 50 ? "With you" : "\(distance) away"
            }
            parts.append(relation)
        }
        if rider.hasStopped(at: now), let since = rider.stoppedSince {
            parts.append("stopped \(now.duration(since: since).components.seconds / 60) min")
        }
        return parts.isEmpty ? "On the map" : parts.joined(separator: " · ")
    }

    var markers: [GroupMarker] {
        riders.compactMap { rider in
            guard let place = rider.position else { return nil }
            let stale = rider.isStale(at: now)
            let moving = !stale && (place.speed ?? 0) > 1
            return GroupMarker(id: rider.id, name: Self.called(rider.name), detail: detail(rider), slot: rider.slot,
                               coordinate: place.at, course: moving ? place.course : nil, stale: stale)
        }
    }
}
