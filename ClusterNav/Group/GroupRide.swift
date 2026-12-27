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
    private(set) var connection = Connection.offline {
        didSet { if connection != oldValue { onConnection?(connection, nil) } }
    }
    /// For the diagnostics log: the state, or the code a connection was closed with.
    @ObservationIgnored var onConnection: ((Connection, _ closeCode: Int?) -> Void)?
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
    /// How far apart is worth a warning; 0 turns it off.
    var warnMetres: Double {
        didSet { defaults.set(warnMetres, forKey: Self.warnKey) }
    }
    /// This rider's place in the group, until they leave it.
    var role: GroupMessage.Role? {
        didSet { if role != oldValue { send() } }
    }
    /// What this rider offered the group to follow.
    private(set) var offeredPlan: GroupMessage.Plan?
    /// Shared here but not yet known to have reached the relay.
    private(set) var planIsWaiting = false
    private(set) var meetIsWaiting = false
    private(set) var noteIsWaiting = false
    /// A ping sent after a message is answered only once the relay has that message too.
    @ObservationIgnored private var pings = (sent: 0, answered: 0)
    @ObservationIgnored private var planPing: Int?
    @ObservationIgnored private var meetPing: Int?

    /// Location sharing should start or stop.
    @ObservationIgnored var onSharingChange: ((Bool) -> Void)?
    /// Riders or the meeting point changed and the map should follow.
    @ObservationIgnored var onMapChange: (() -> Void)?
    @ObservationIgnored var speak: ((SpokenLine) -> Void)?
    @ObservationIgnored var routeProgress: () -> (line: RouteLine, along: Double)? = { nil }
    @ObservationIgnored var savesEnergy: () -> Bool = { false }

    let relayHost: String?
    @ObservationIgnored private let transport: GroupTransport
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let file: RecordFile<Membership>
    @ObservationIgnored private var position: LocationSample?
    @ObservationIgnored private var note: OutgoingNote?
    /// The network changed; the connection has until then to prove it still works.
    @ObservationIgnored private var probe: (ping: Int, until: MonotonicInstant)?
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
    @ObservationIgnored private var apartSince: [UUID: MonotonicInstant] = [:]
    @ObservationIgnored private var planSentAt: MonotonicInstant?

    private struct OutgoingNote {
        let sent: GroupMessage.SentNote
        let kind: GroupMessage.Note
        let written: MonotonicInstant
        /// It is repeated for a while from here on. Nil while there is no connection.
        var firstSent: MonotonicInstant?
        /// The ping whose answer means that the relay has it.
        var ping: Int?

        @MainActor func isOver(at now: MonotonicInstant) -> Bool {
            if let firstSent { return now.duration(since: firstSent) >= (kind == .help ? GroupRoster.helpLifetime : GroupRide.noteLifetime) }
            // Old news isn't worth sending, except that someone needs help.
            let limit = GroupRide.unsentNoteLifetime
            return kind != .help && now.duration(since: written) >= limit
        }
    }

    static let unsentNoteLifetime: Duration = .seconds(300)
    static let probeLimit: Duration = .seconds(5)
    static let pingInterval: Duration = .seconds(10)
    static let lifetime: TimeInterval = 12 * 3_600
    static let warnChoices = [0.0, 1_000, 2_000, 5_000]
    /// Apart for this long, not just for the moment a light takes to change.
    static let apartFor: Duration = .seconds(15)
    static let planInterval: Duration = .seconds(10)
    static let tickInterval: Duration = .seconds(2)
    static let noteLifetime: Duration = .seconds(45)
    static let silenceLimit: Duration = .seconds(25)
    static let connectLimit: Duration = .seconds(12)
    static let groupFull = 4_001
    private static let nameKey = "groupRiderName"
    private static let warnKey = "groupWarnMetres"

    init(relayHost: String?, transport: GroupTransport, clock: RideClock, timers: RideTimers, storage: URL,
         defaults: UserDefaults) {
        self.relayHost = relayHost
        self.transport = transport
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        now = clock.now
        name = defaults.string(forKey: Self.nameKey) ?? ""
        warnMetres = defaults.object(forKey: Self.warnKey) as? Double ?? 2_000
        file = RecordFile(directory: storage, name: "group.json", schemaVersion: 1, maxBytes: 10_000)
        if let saved = (try? file.load()) ?? nil {
            if Self.isCurrent(saved, at: clock.wallNow) { rejoinable = saved } else { try? file.delete() }
        }
        transport.onOpen = { [weak self] in self?.opened() }
        transport.onText = { [weak self] in self?.received($0) }
        transport.onAlive = { [weak self] in self?.answered() }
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
        // The clock may have been corrected a little since.
        (-300..<lifetime).contains(now.timeIntervalSince(membership.joinedAt))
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
        apartSince = [:]
        role = nil
        offeredPlan = nil
        planIsWaiting = false
        meetIsWaiting = false
        noteIsWaiting = false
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

    /// False when it isn't taken: nothing but "all good" takes the place of a call for help that hasn't got out.
    @discardableResult
    func say(_ kind: GroupMessage.Note) -> Bool {
        guard isActive else { return false }
        if noteIsWaiting, note?.kind == .help, kind != .help, kind != .allGood {
            show("Still sending: \(Self.label(.help))")
            return false
        }
        note = OutgoingNote(sent: GroupMessage.SentNote(kind: kind), kind: kind, written: clock.now)
        noteIsWaiting = true
        show(connection == .online ? "Sending: \(Self.label(kind))" : Self.later(kind))
        send()
        return true
    }

    private static func later(_ kind: GroupMessage.Note) -> String { "Will send when you're back online: \(label(kind))" }

    /// Nil calls the meeting point off.
    func meet(at place: Coordinate?) {
        guard isActive else { return }
        meetIsWaiting = true
        meetPing = nil
        roster.setMeet(GroupMessage.Meet(at: place, by: GroupMessage.cleaned(name), set: stamp()))
        send()
        onMapChange?()
    }

    func offer(_ places: [GroupMessage.Plan.Place]) {
        guard isActive else { return }
        offeredPlan = roster.offer(.init(places: places, by: GroupMessage.cleaned(name), set: stamp()))
        planSentAt = nil
        planIsWaiting = true
        planPing = nil
        send()
        show(connection == .online ? "Shared your route with the group" : "Will share your route when you're back online")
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
        forgetOldNote()
        return GroupMessage(rider: membership?.rider ?? UUID(), sent: stamp(), name: name,
                            position: leaving == true ? nil : current, note: note?.sent, meet: roster.meet, leaving: leaving, role: role)
    }

    private func forgetOldNote() {
        guard let note, note.isOver(at: clock.now) else { return }
        self.note = nil
        noteIsWaiting = false
    }

    private func sendIfDue() {
        let moving = position.map { ($0.speed ?? 2) > 1 } ?? false
        let interval: Duration = moving ? (savesEnergy() ? .seconds(5) : .seconds(2)) : .seconds(10)
        // Half a tick of slack, or every other tick would be skipped.
        if let lastSent, clock.now.duration(since: lastSent) + .seconds(1) <= interval { return }
        send()
    }

    private func send() {
        guard connection == .online, let membership else { return }
        let message = message()
        func seal(_ message: GroupMessage) -> String? {
            (try? message.sealed(for: membership.invite)).flatMap { $0.count <= GroupMessage.maxSealedLength ? $0 : nil }
        }
        var withPlan: String?
        if let offeredPlan, planSentAt.map({ clock.now.duration(since: $0) >= Self.planInterval }) ?? true {
            var full = message
            full.plan = offeredPlan
            withPlan = seal(full)
            planSentAt = clock.now
        }
        // Where the rider is and whether they need help matter more than a plan that won't fit.
        guard let sealed = withPlan ?? seal(message) else { return }
        lastSent = clock.now
        transport.send(sealed)
        let isNewNote = note != nil && note?.firstSent == nil
        if planIsWaiting && planPing == nil && withPlan != nil || meetIsWaiting && meetPing == nil || isNewNote {
            if withPlan != nil { planPing = pings.sent + 1 }
            if meetPing == nil { meetPing = pings.sent + 1 }
            if isNewNote {
                note?.firstSent = clock.now
                note?.ping = pings.sent + 1
            }
            ping()
        }
    }

    // MARK: Connection

    /// The phone's network came, went or changed. A connection made over the old one can look
    /// fine while nothing gets through, and waiting out a retry with signal back helps nobody.
    func networkChanged(online: Bool) {
        guard isActive else { return }
        switch connection {
        case .online:
            // A friend's message may still have been on its way, so only the answer to this ping counts.
            if probe == nil { probe = (pings.sent + 1, clock.now + Self.probeLimit) }
            ping()
        case .connecting, .offline:
            guard online else { return }
            attempts = 0
            retry?.cancel()
            connect()
        }
    }

    /// The app is in front again, perhaps after iOS had paused it.
    func checkConnection() {
        // That may have been for longer than a group lasts.
        ticked()
        networkChanged(online: true)
    }

    private func connect() {
        guard let membership, let relayHost,
              let url = URL(string: "wss://\(relayHost)/v1/room/\(membership.invite.room)") else { return }
        connection = .connecting
        probe = nil
        // Whatever the old connection didn't answer for is sent again on this one.
        pings = (0, 0)
        planPing = nil
        meetPing = nil
        if noteIsWaiting {
            note?.firstSent = nil
            note?.ping = nil
        }
        lastHeard = clock.now
        transport.connect(to: url)
    }

    private func opened() {
        guard isActive else { return }
        connection = .online
        lastHeard = clock.now
        planSentAt = nil
        send()
    }

    private func ping() {
        pings.sent += 1
        transport.ping()
    }

    private func answered() {
        pings.answered += 1
        if let planPing, pings.answered >= planPing { planIsWaiting = false }
        if let meetPing, pings.answered >= meetPing { meetIsWaiting = false }
        if noteIsWaiting, let note, let ping = note.ping, pings.answered >= ping {
            noteIsWaiting = false
            show("Sent: \(Self.label(note.kind))")
        }
        heard()
    }

    private func heard() {
        lastHeard = clock.now
        attempts = 0
        admitted = true
    }

    private func closed(_ code: Int?) {
        guard isActive else { return }
        if let code { onConnection?(.offline, code) }
        // Someone already in keeps trying: their own lost connection can still hold their place.
        if code == Self.groupFull, !admitted {
            leave()
            if !returning { forget() }
            problem = "That group already has 16 riders."
            return
        }
        connection = .offline
        probe = nil
        if noteIsWaiting, let note, note.firstSent != nil { show(Self.later(note.kind)) }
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
        forgetOldNote()
        if let probe, now >= probe.until {
            self.probe = nil
            if connection == .online, pings.answered < probe.ping {
                attempts = 0
                transport.close(after: nil)
                closed(nil)
            }
        }
        if connection != .offline, now.duration(since: lastHeard) > (connection == .connecting ? Self.connectLimit : Self.silenceLimit) {
            transport.close(after: nil)
            closed(nil)
        } else if connection == .online {
            sendIfDue()
            if now.duration(since: lastPing) >= Self.pingInterval {
                lastPing = now
                ping()
            }
        }
        warnAboutSeparation()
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
        let line: SpokenLine
        var urgent = false
        switch event {
        case .joined(let rider): return show("\(Self.called(rider)) joined")
        case .left(let rider): return show("\(Self.called(rider)) left the group")
        case .note(let rider, let kind):
            line = SpokenLine("\(Self.called(rider)): \(Self.label(kind))",
                              "\(Self.called(rider, in: .spanish)): \(Self.label(kind, in: .spanish))")
            urgent = kind == .help
            if kind == .allGood { withdrawHelp(rider) }
        case .meet(let rider):
            meetIsWaiting = false
            line = SpokenLine("\(Self.called(rider)) set a meeting point", "\(Self.called(rider, in: .spanish)) puso un punto de encuentro")
        case .meetCleared(let rider):
            meetIsWaiting = false
            line = SpokenLine("\(Self.called(rider)) called off the meeting point",
                              "\(Self.called(rider, in: .spanish)) canceló el punto de encuentro")
        case .plan(let rider):
            // Someone else's newer plan replaces the one offered here.
            offeredPlan = nil
            planIsWaiting = false
            line = SpokenLine("\(Self.called(rider)) shared a route to follow", "\(Self.called(rider, in: .spanish)) compartió una ruta para seguir")
        }
        show(line.english, urgent: urgent)
        speak?(line)
    }

    private func show(_ text: String, urgent: Bool = false) {
        // A call for help stays until it is dismissed, also when somebody else needs help too.
        if let banner, banner.urgent {
            guard urgent, !banner.text.components(separatedBy: "\n").contains(text) else { return }
            self.banner = Banner(text: banner.text + "\n" + text, urgent: true)
            return
        }
        bannerTimer?.cancel()
        banner = Banner(text: text, urgent: urgent)
        guard !urgent else { return }
        bannerTimer = timers.schedule(after: .seconds(8)) { [weak self] in self?.banner = nil }
    }

    private func withdrawHelp(_ rider: String) {
        guard let banner, banner.urgent else { return }
        let others = banner.text.components(separatedBy: "\n").filter { $0 != "\(Self.called(rider)): \(Self.label(.help))" }
        if others.isEmpty { dismissBanner() } else { self.banner = Banner(text: others.joined(separator: "\n"), urgent: true) }
    }

    func dismissBanner() {
        bannerTimer?.cancel()
        banner = nil
    }

    /// Once per separation: a friend far behind, or the lead far ahead.
    private func warnAboutSeparation() {
        let knowsWhere = position.map { clock.wallNow.timeIntervalSince($0.timestamp) < GroupRoster.staleAfter.seconds } ?? false
        for rider in roster.riders {
            guard knowsWhere, !rider.isStale(at: now), let gap = gap(to: rider) else {
                apartSince[rider.id] = nil
                continue
            }
            if gap.metres < warnMetres / 2 { warned.remove(rider.id) }
            let apart = warnMetres > 0 && gap.metres > warnMetres
                && (gap.side == .behind || gap.side == .ahead && rider.role == .lead)
            guard apart else {
                apartSince[rider.id] = nil
                continue
            }
            let since = apartSince[rider.id] ?? now
            apartSince[rider.id] = since
            guard now.duration(since: since) >= Self.apartFor, warned.insert(rider.id).inserted else { continue }
            let far = Int((gap.metres / 1_000).rounded()), plural = gap.metres < 1_500 ? "" : "s"
            let name = Self.called(rider.name), nombre = Self.called(rider.name, in: .spanish)
            let line = gap.side == .ahead
                ? SpokenLine("You are \(far) kilometre\(plural) behind \(name), the lead",
                             "Vas \(far) kilómetro\(plural) detrás de \(nombre), que va al frente")
                : SpokenLine("\(name)\(rider.role == .sweep ? ", the sweep," : "") is \(far) kilometre\(plural) behind",
                             "\(nombre)\(rider.role == .sweep ? ", que cierra el grupo," : "") va \(far) kilómetro\(plural) atrás")
            show(line.english)
            speak?(line)
        }
    }

    static func title(_ role: GroupMessage.Role) -> String { role == .lead ? "Lead" : "Sweep" }

    /// "Ravi · Lead", for the map and lists.
    static func titled(_ rider: GroupRider) -> String {
        called(rider.name) + (rider.role.map { " · \(title($0))" } ?? "")
    }

    static func called(_ name: String, in language: SpeechLanguage = .english) -> String {
        name.isEmpty ? (language == .spanish ? "Alguien del grupo" : "A rider") : name
    }

    static func label(_ kind: GroupMessage.Note, in language: SpeechLanguage = .english) -> String {
        let line = switch kind {
        case .fuel: SpokenLine("stopping for fuel", "paro por combustible")
        case .wait: SpokenLine("wait for me", "espérame")
        case .goOn: SpokenLine("go on without me", "sigue sin mí")
        case .pullOver: SpokenLine("pulling over", "me detengo a un lado")
        case .allGood: SpokenLine("all good", "todo bien")
        case .help: SpokenLine("needs help", "necesita ayuda")
        }
        return line.text(in: language)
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
            return GroupMarker(id: rider.id, name: Self.titled(rider), detail: detail(rider), slot: rider.slot,
                               coordinate: place.at, course: moving ? place.course : nil, stale: stale)
        }
    }
}
