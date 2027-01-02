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
        var role: GroupMessage.Role?
        /// The relay has let this rider in. Older versions didn't write that down.
        var wasAdmitted: Bool?
        var reservedThrough: Int64?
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
    private(set) var offered: GroupInvite?
    /// There is a position to share or to meet at.
    private(set) var knowsPosition = false
    var name: String {
        didSet { defaults.set(GroupMessage.cleaned(name), forKey: Self.nameKey) }
    }
    var announcesArrivals: Bool {
        didSet {
            defaults.set(announcesArrivals, forKey: Self.arrivalKey)
            if !announcesArrivals { arrivalWatch = GroupArrivalWatch() }
        }
    }
    /// How far apart is worth a warning; 0 turns it off.
    var warnMetres: Double {
        didSet {
            defaults.set(warnMetres, forKey: Self.warnKey)
            // Who was near enough before may be too far away now, and the other way round.
            if warnMetres != oldValue { (warned, apartSince) = ([], [:]) }
        }
    }
    /// This rider's place in the group, also when they come back to it.
    var role: GroupMessage.Role? {
        get { membership?.role }
        set {
            guard newValue != role else { return }
            change { $0.role = newValue }
            send()
        }
    }
    /// What this rider offered the group to follow.
    private(set) var offeredPlan: GroupMessage.Plan?
    /// Shared here but not yet known to have reached the relay.
    private(set) var planIsWaiting = false
    private(set) var meetIsWaiting = false
    private(set) var noteIsWaiting = false
    /// This relay confirms the messages it has passed on. An older one doesn't.
    @ObservationIgnored private var confirms = false
    /// Sent on this connection while something in them was still waiting for the relay.
    @ObservationIgnored private var unproven: [SentMessage] = []
    @ObservationIgnored private var pings = 0

    /// Location sharing should start or stop.
    @ObservationIgnored var onSharingChange: ((Bool) -> Void)?
    /// Riders or the meeting point changed and the map should follow.
    @ObservationIgnored var onMapChange: (() -> Void)?
    @ObservationIgnored private var shownMarkers: [GroupMarker] = []
    @ObservationIgnored private var shownMeeting: Coordinate?
    @ObservationIgnored private var shownHazards: [HazardPin] = []
    @ObservationIgnored var speak: ((SpokenLine, VoiceGuide.Importance, _ whileRelevant: (() -> Bool)?) -> Void)?
    /// Nil while the rider isn't on the route: what is ahead on it isn't ahead of them.
    @ObservationIgnored var progressOnRoute: () -> (line: RouteLine, along: Double)? = { nil }
    @ObservationIgnored var onUrgentCallsChanged: (() -> Void)?
    @ObservationIgnored var routeProgress: () -> (line: RouteLine, along: Double)? = { nil }
    @ObservationIgnored var savesEnergy: () -> Bool = { false }
    @ObservationIgnored var arrivalPlaces: () -> [GroupArrivalWatch.Place] = { [] }

    let relayHost: String?
    @ObservationIgnored private let transport: GroupTransport
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let file: RecordFile<Membership>
    @ObservationIgnored private var position: LocationSample? {
        didSet { if knowsPosition != (position != nil) { knowsPosition = position != nil } }
    }
    @ObservationIgnored private var markedHazards: [MarkedHazard] = []
    /// A long plan took the place of some pins, so the next message is theirs.
    @ObservationIgnored private var pinsAreWaiting = false
    @ObservationIgnored private var lastHazardMark: MonotonicInstant?
    @ObservationIgnored private var note: OutgoingNote?
    /// A call for help, or its taking back, that goes on once the newer message is over.
    @ObservationIgnored private var interrupted: OutgoingNote?
    /// The network changed; the connection has until then to prove it still works.
    @ObservationIgnored private var probe: (ping: Int, until: MonotonicInstant)?
    @ObservationIgnored private var lastStamp: Int64 = 0
    @ObservationIgnored private var lastRider: UUID?
    @ObservationIgnored private var lastSent: MonotonicInstant?
    @ObservationIgnored private var lastHeard = MonotonicInstant(offset: .zero)
    @ObservationIgnored private var lastPing = MonotonicInstant(offset: .zero)
    @ObservationIgnored private var attempts = 0
    /// Not a date: the phone's clock may be corrected in the middle of a ride.
    @ObservationIgnored private var endsAt = MonotonicInstant(offset: .zero)
    /// The relay has let this rider in since they joined.
    @ObservationIgnored private var admitted = false
    @ObservationIgnored private var returning = false
    @ObservationIgnored private var tick: TimerToken?
    @ObservationIgnored private var retry: TimerToken?
    @ObservationIgnored private var bannerTimer: TimerToken?
    /// Who needs help, in the order they asked. By rider, because two can have the same name and one can change it.
    @ObservationIgnored private var calls: [(rider: UUID, text: String)] = []
    var companionCalls: [CompanionCall] { calls.map { CompanionCall(id: $0.rider, text: $0.text) } }
    @ObservationIgnored private var warned: Set<UUID> = []
    @ObservationIgnored private var apartSince: [UUID: MonotonicInstant] = [:]
    @ObservationIgnored private var arrivalWatch = GroupArrivalWatch()
    @ObservationIgnored private var hazardPlanner = RoadAlertPlanner<UUID>(leastLead: 250)
    @ObservationIgnored private var planSentAt: MonotonicInstant?
    /// The relay has a message with this rider's plan for whoever joins later.
    @ObservationIgnored private var planIsKept = false

    private struct SentMessage {
        let id: String
        /// Sent right after it to a relay that doesn't confirm: answered only once the connection has carried both.
        let ping: Int?
        let note: UUID?
        let meet: Int64?
        let plan: Int64?
        /// Takes the place of a plan the relay kept.
        let clearsKept: Bool
    }

    private struct MarkedHazard {
        let hazard: GroupMessage.Hazard
        let markedAt: MonotonicInstant
    }

    private struct OutgoingNote {
        let sent: GroupMessage.SentNote
        let kind: GroupMessage.Note
        /// Somebody needs help, or no longer does.
        let isAboutHelp: Bool
        let written: MonotonicInstant
        /// The relay has it since then. It is repeated for a while longer, for friends who were without signal.
        var provenAt: MonotonicInstant?

        @MainActor func isOver(at now: MonotonicInstant) -> Bool {
            if let provenAt { return now.duration(since: provenAt) >= (isAboutHelp ? GroupRoster.helpLifetime : GroupRide.noteLifetime) }
            // Other old news isn't worth sending.
            return !isAboutHelp && now.duration(since: written) >= GroupRide.unsentNoteLifetime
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
    private static let maxUnproven = 30
    static let groupFull = 4_001
    private static let nameKey = "groupRiderName"
    private static let warnKey = "groupWarnMetres"
    private static let arrivalKey = "groupAnnouncesArrivals"

    init(relayHost: String?, transport: GroupTransport, clock: RideClock, timers: RideTimers, storage: URL,
         defaults: UserDefaults) {
        self.relayHost = relayHost
        self.transport = transport
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        now = clock.now
        name = defaults.string(forKey: Self.nameKey) ?? ""
        announcesArrivals = defaults.bool(forKey: Self.arrivalKey)
        warnMetres = defaults.object(forKey: Self.warnKey) as? Double ?? 2_000
        file = RecordFile(directory: storage, name: "group.json", schemaVersion: 1, maxBytes: 10_000)
        if let saved = (try? file.load()) ?? nil {
            if Self.isCurrent(saved, at: clock.wallNow) { rejoinable = saved } else { try? file.delete() }
        }
        transport.onOpen = { [weak self] in self?.opened() }
        transport.onText = { [weak self] in self?.received($0) }
        transport.onAlive = { [weak self] in self?.answered($0) }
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

    func reopen() {
        guard file.isUnavailable, membership == nil else { return }
        if let saved = (try? file.load()) ?? nil {
            if Self.isCurrent(saved, at: clock.wallNow) { rejoinable = saved } else { try? file.delete() }
        }
    }

    // MARK: Joining and leaving

    /// From a link somebody sent.
    func open(_ link: GroupLink) {
        (offered, problem) = (nil, nil)
        switch link {
        case .invitation(let invite, let relay):
            if invite != membership?.invite { offered = invite }
            if let relay, let relayHost, relay != relayHost.lowercased() {
                problem = "Your friends' app uses another relay (\(relay)). You see each other only if yours uses the same one."
            }
        case .incomplete:
            problem = "That invitation is incomplete. Ask for it to be sent again."
        }
    }

    /// It was turned down, or the sheet that showed it was closed.
    func dismissOffer() { (offered, problem) = (nil, nil) }

    func start() { join(Membership(invite: GroupInvite(), rider: UUID(), joinedAt: clock.wallNow, wasAdmitted: false)) }

    func join(_ invite: GroupInvite) {
        if invite == membership?.invite {
            offered = nil
            return
        }
        // The same rider coming back, not a second one beside their own ghost.
        if let rejoinable, rejoinable.invite == invite { return rejoin() }
        join(Membership(invite: invite, rider: UUID(), joinedAt: clock.wallNow, wasAdmitted: false))
    }

    func rejoin() {
        guard let rejoinable, Self.isCurrent(rejoinable, at: clock.wallNow) else {
            forget()
            return
        }
        join(rejoinable, returning: rejoinable.wasAdmitted ?? true)
    }

    private func change(_ edit: (inout Membership) -> Void) {
        guard var changed = membership else { return }
        edit(&changed)
        membership = changed
        try? file.replace(with: changed)
    }

    private func join(_ new: Membership, returning: Bool = false) {
        guard relayHost != nil, hasName else { return }
        leave()
        self.returning = returning
        admitted = false
        endsAt = clock.now + .seconds(Self.lifetime - max(clock.wallNow.timeIntervalSince(new.joinedAt), 0))
        // Friends have heard nothing from a new rider yet, so a clock that was ahead before doesn't matter any more.
        if new.rider != lastRider { lastStamp = new.reservedThrough ?? 0 }
        lastRider = new.rider
        offered = nil
        rejoinable = nil
        problem = nil
        roster = GroupRoster()
        membership = new
        try? file.replace(with: new)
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
        let left = endsAt.duration(since: clock.now).seconds
        // Dated by the phone's clock as it is now, which may have been corrected since.
        rejoinable = left <= 0 ? nil : Membership(invite: membership.invite, rider: membership.rider,
                                                  joinedAt: clock.wallNow.addingTimeInterval(left - Self.lifetime),
                                                  role: membership.role, wasAdmitted: membership.wasAdmitted, reservedThrough: lastStamp)
        if let rejoinable { try? file.replace(with: rejoinable) }
        tick?.cancel()
        retry?.cancel()
        dismissBanner()
        connection = .offline
        roster = GroupRoster()
        position = nil
        markedHazards = []
        pinsAreWaiting = false
        lastHazardMark = nil
        (note, interrupted) = (nil, nil)
        lastSent = nil
        warned = []
        apartSince = [:]
        arrivalWatch = GroupArrivalWatch()
        hazardPlanner = RoadAlertPlanner<UUID>(leastLead: 250)
        offeredPlan = nil
        planIsWaiting = false
        meetIsWaiting = false
        noteIsWaiting = false
        onSharingChange?(false)
        showMapChange()
    }

    func forget() {
        rejoinable = nil
        try? file.delete()
    }

    // MARK: Telling the group

    func moved(to sample: LocationSample) {
        guard isActive else { return }
        position = sample
        alertForHazards(from: sample)
        if lastSent == nil { sendIfDue() }
    }

    @discardableResult
    func mark(_ kind: GroupMessage.HazardKind) -> Bool {
        guard isActive, let position,
              lastHazardMark.map({ clock.now.duration(since: $0) >= .seconds(3) }) ?? true else { return false }
        let stands = position.speed.map { $0 < 1 } ?? false
        guard FixRequirement(maxAge: stands ? 30 : 5, maxAccuracy: 50).accepts(position, now: clock.wallNow) else {
            show("No current position. Nothing was marked.")
            return false
        }
        let pin = GroupMessage.Hazard(kind: kind, at: position.coordinate, age: 0)
        markedHazards = Array(([MarkedHazard(hazard: pin, markedAt: clock.now)] + markedHazards).prefix(4))
        lastHazardMark = clock.now
        if let rider = membership?.rider {
            roster.addHazard(pin, by: GroupMessage.cleaned(name), rider: rider, heldFor: .zero, now: clock.now)
            showMapChange()
        }
        let label = kind.rawValue
        show(connection == .online ? "Marked \(label)" : "Marked \(label) - sends when you're back online")
        send()
        return true
    }

    /// False when it isn't taken: nothing but "all good" takes the place of a call for help that hasn't got out.
    @discardableResult
    func say(_ kind: GroupMessage.Note, for rider: UUID? = nil) -> Bool {
        guard let membership, rider == nil || membership.rider == rider else { return false }
        if noteIsWaiting, note?.kind == .help, kind != .help, kind != .allGood {
            show("Still sending: \(Self.label(.help))")
            return false
        }
        forgetOldNote()
        let isAboutHelp = kind == .help || kind == .allGood && (note?.isAboutHelp == true || interrupted != nil)
        interrupted = isAboutHelp ? nil : note?.isAboutHelp == true ? note : interrupted
        let outgoing = OutgoingNote(sent: GroupMessage.SentNote(kind: kind), kind: kind, isAboutHelp: isAboutHelp, written: clock.now)
        note = outgoing
        noteIsWaiting = true
        guard membershipStillCurrent(membership.rider, pendingNote: outgoing.sent.id) else { return false }
        show(connection == .online ? "Sending: \(Self.label(kind))" : Self.later(kind), for: membership.rider)
        guard membershipStillCurrent(membership.rider, pendingNote: outgoing.sent.id) else { return false }
        send()
        return true
    }

    private func membershipStillCurrent(_ rider: UUID, pendingNote id: UUID) -> Bool {
        guard membership?.rider != rider else { return true }
        if note?.sent.id == id { note = nil }
        let waiting = note.map { $0.provenAt == nil } ?? false
        if noteIsWaiting != waiting { noteIsWaiting = waiting }
        return false
    }

    private static func later(_ kind: GroupMessage.Note) -> String {
        "Waiting for signal: \(label(kind)). Delivery isn't guaranteed."
    }

    /// Nil calls the meeting point off.
    func meet(at place: Coordinate?) {
        guard isActive else { return }
        meetIsWaiting = true
        roster.setMeet(GroupMessage.Meet(at: place, by: GroupMessage.cleaned(name), set: stamp()))
        send()
        showMapChange()
    }

    func offer(_ places: [GroupMessage.Plan.Place]) {
        guard isActive else { return }
        offeredPlan = roster.offer(.init(places: places, by: GroupMessage.cleaned(name), set: stamp()))
        planSentAt = nil
        planIsWaiting = true
        send()
        show(connection == .online ? "Sharing destination and stops" : "Waiting for signal to share destination and stops")
    }

    var here: Coordinate? { position?.coordinate }

    func meetHere() {
        guard let position, clock.wallNow.timeIntervalSince(position.timestamp) <= Self.meetingFixAge else {
            problem = "No current position. Try again in a moment."
            return
        }
        problem = nil
        meet(at: position.coordinate)
    }

    private static let meetingFixAge: TimeInterval = 30

    private func stamp() -> Int64 {
        lastStamp = max(Int64(clock.wallNow.timeIntervalSince1970 * 1_000), lastStamp + 1)
        // Reserve a minute ahead so a restart cannot repeat a stamp, without writing on every fix.
        if lastStamp > (membership?.reservedThrough ?? 0) {
            change { $0.reservedThrough = lastStamp + 60_000 }
        }
        return lastStamp
    }

    private func message(leaving: Bool? = nil) -> GroupMessage {
        let current = position.flatMap { sample -> GroupMessage.Position? in
            let age = max(clock.wallNow.timeIntervalSince(sample.timestamp), 0)
            guard (0...10_000).contains(sample.horizontalAccuracy), (0...86_400).contains(age) else { return nil }
            return GroupMessage.Position(at: sample.coordinate, accuracy: sample.horizontalAccuracy,
                                         speed: sample.speed, course: sample.course, age: age)
        }
        forgetOldNote()
        markedHazards.removeAll { clock.now.duration(since: $0.markedAt) >= .seconds(1_800) }
        let hazards = markedHazards.map { marked in
            var hazard = marked.hazard
            hazard.age = max(clock.now.duration(since: marked.markedAt).seconds, 0)
            return hazard
        }
        return GroupMessage(rider: membership?.rider ?? UUID(), sent: stamp(), name: name,
                            position: leaving == true ? nil : current, note: note?.sent, meet: roster.meet, leaving: leaving,
                            role: role, hazards: hazards.isEmpty ? nil : hazards)
    }

    private func forgetOldNote() {
        if interrupted?.isOver(at: clock.now) == true { interrupted = nil }
        guard let old = note, old.isOver(at: clock.now) else { return }
        (note, interrupted) = (interrupted, nil)
        noteIsWaiting = note.map { $0.provenAt == nil } ?? false
    }

    private func sendIfDue() {
        let moving = position.map { ($0.speed ?? 2) > 1 } ?? false
        let interval: Duration = isWaiting || pinsAreWaiting ? Self.tickInterval : moving ? (savesEnergy() ? .seconds(6) : .seconds(2)) : .seconds(10)
        // Half a tick of slack, or every other tick would be skipped.
        if let lastSent, clock.now.duration(since: lastSent) + .seconds(1) <= interval { return }
        send()
    }

    private var isWaiting: Bool { noteIsWaiting || meetIsWaiting || planIsWaiting || keepsOldPlan }
    /// The relay still hands out a plan that is no longer offered.
    private var keepsOldPlan: Bool { planIsKept && offeredPlan == nil }

    private func send() {
        guard connection == .online, let membership else { return }
        let message = message()
        func seal(_ message: GroupMessage) -> String? {
            (try? message.sealed(for: membership.invite)).flatMap { $0.count <= GroupMessage.maxSealedLength ? $0 : nil }
        }
        var planToSend: GroupMessage.Plan?
        // Until the relay has it, it goes along each time: a busy relay drops messages.
        if let offeredPlan, planIsWaiting || planSentAt.map({ clock.now.duration(since: $0) >= Self.planInterval }) ?? true {
            planToSend = offeredPlan
        }
        let pins: [[GroupMessage.Hazard]?] = message.hazards.map { [$0, Array($0.prefix(1)), nil] } ?? [nil]
        var choices: [(plan: GroupMessage.Plan?, pins: [[GroupMessage.Hazard]?])] = [(nil, pins)]
        if let planToSend {
            choices = pinsAreWaiting ? [(planToSend, [pins[0]]), (nil, pins)] : [(planToSend, pins), (nil, pins)]
        }
        var selected: (sealed: String, hasPlan: Bool, pins: Int)?
        choose: for (plan, pins) in choices {
            for hazards in pins {
                var candidate = message
                candidate.plan = plan
                candidate.hazards = hazards
                if let sealed = seal(candidate) {
                    selected = (sealed, plan != nil, hazards?.count ?? 0)
                    break choose
                }
                if plan != nil, hazards == nil, candidate.position != nil {
                    candidate.position?.speed = nil
                    candidate.position?.course = nil
                    if let sealed = seal(candidate) {
                        selected = (sealed, true, 0)
                        break choose
                    }
                }
            }
        }
        guard let selected else { return }
        if planToSend != nil, selected.hasPlan || !pinsAreWaiting { planSentAt = clock.now }
        pinsAreWaiting = selected.hasPlan && selected.pins < message.hazards?.count ?? 0
        let sealed = selected.sealed
        lastSent = clock.now
        let asks = isWaiting && !confirms
        let clearsKept = keepsOldPlan
        if isWaiting {
            unproven.append(SentMessage(id: RelayFrame.id(of: sealed), ping: asks ? pings + 1 : nil, note: message.note?.id,
                                        meet: message.meet?.set, plan: selected.hasPlan ? offeredPlan?.set : nil, clearsKept: clearsKept))
            // Of a relay that never answers, the newest are enough.
            if unproven.count > Self.maxUnproven { unproven.removeFirst() }
        }
        let keeps = confirms && (selected.hasPlan || clearsKept)
        if keeps, selected.hasPlan { planIsKept = true }
        transport.send(keeps ? RelayFrame.keep(sealed) : sealed)
        if asks { ping() }
    }

    /// The relay has these messages, so nothing in them has to wait any longer.
    private func prove(_ isProven: (SentMessage) -> Bool) {
        guard let last = unproven.lastIndex(where: isProven) else { return }
        let proven = unproven[...last].filter(isProven)
        // The ones before it were proven earlier, or dropped by the relay.
        unproven.removeFirst(last + 1)
        if let plan = offeredPlan?.set, proven.contains(where: { $0.plan == plan }) { planIsWaiting = false }
        if keepsOldPlan, proven.contains(where: \.clearsKept) { planIsKept = false }
        if let meet = roster.meet?.set, proven.contains(where: { $0.meet == meet }) { meetIsWaiting = false }
        if noteIsWaiting, let note, proven.contains(where: { $0.note == note.sent.id }) {
            self.note?.provenAt = clock.now
            noteIsWaiting = false
            show("Sent: \(Self.label(note.kind))")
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
            if probe == nil { probe = (pings + 1, clock.now + Self.probeLimit) }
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
        unproven = []
        (confirms, planIsKept) = (false, false)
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
        pings += 1
        transport.ping(pings)
    }

    private func answered(_ number: Int) {
        if let probe, number >= probe.ping { self.probe = nil }
        // Cloudflare answers for the relay, also when that has just dropped a message.
        if !confirms { prove { $0.ping.map { $0 <= number } ?? false } }
        heard()
    }

    private func heard() {
        lastHeard = clock.now
        attempts = 0
        admitted = true
        if membership?.wasAdmitted != true { change { $0.wasAdmitted = true } }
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
        if noteIsWaiting, let note, unproven.contains(where: { $0.note == note.sent.id }) { show(Self.later(note.kind)) }
        unproven = []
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
        guard isActive else { return }
        now = clock.now
        guard now < endsAt else {
            leave()
            forget()
            problem = "The group ride ended after 12 hours."
            return
        }
        scheduleTick()
        roster.prune(now: now)
        checkArrivals()
        forgetOldNote()
        if let probe, now >= probe.until {
            self.probe = nil
            if connection == .online {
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
        if markers != shownMarkers || meetingPoint?.at != shownMeeting || roster.hazards != shownHazards { showMapChange() }
    }

    private func received(_ frame: String) {
        switch RelayFrame(frame) {
        case .version(let version):
            confirms = version >= 2
            heard()
            // What was sent before this couldn't ask the relay to keep the plan, so it proves nothing about that.
            if confirms, offeredPlan != nil {
                unproven = []
                planIsWaiting = true
                send()
            }
            return
        case .got(let id):
            prove { $0.id == id }
            return heard()
        case nil: break
        }
        guard let membership, let (message, held) = GroupMessage.open(frame: frame, invite: membership.invite, now: clock.wallNow),
              message.rider != membership.rider else { return }
        heard()
        now = clock.now
        for event in roster.receive(message, heldFor: held, now: now) { announce(event) }
        checkArrivals()
        showMapChange()
    }

    private func showMapChange() {
        guard let onMapChange else { return }
        shownMarkers = markers
        shownMeeting = meetingPoint?.at
        shownHazards = roster.hazards
        onMapChange()
    }

    // MARK: News

    private func announce(_ event: GroupRoster.Event) {
        let line: SpokenLine
        var importance = VoiceGuide.Importance.routine
        var relevant: (() -> Bool)?
        switch event {
        case .joined(let rider): return show("\(Self.called(rider)) joined")
        case .left(let rider): return show("\(Self.called(rider)) left the group")
        case .note(let id, let rider, let kind):
            if kind == .help {
                importance = .urgent
                // Taken back or read meanwhile, it isn't said any more.
                relevant = { [weak self] in self?.calls.contains { $0.rider == id } ?? false }
            }
            line = SpokenLine("\(Self.called(rider)): \(Self.label(kind))",
                              "\(Self.called(rider, in: .spanish)): \(Self.label(kind, in: .spanish))")
            if kind == .help {
                if let index = calls.firstIndex(where: { $0.rider == id }) { calls[index].text = line.english } else { calls.append((id, line.english)) }
                showCalls()
            } else if kind == .allGood, calls.contains(where: { $0.rider == id }) {
                calls.removeAll { $0.rider == id }
                showCalls()
            }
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
        case .hazard(let id, let rider, let kind):
            let words = Self.hazardWords(kind)
            let article = kind == .pothole || kind == .roadblock ? "a " : ""
            let text = "\(Self.called(rider)) marked \(article)\(words.english)"
            show(text)
            if let pin = roster.hazards.first(where: { $0.id == id }), isAhead(pin) {
                speak?(SpokenLine(text + " ahead", "\(Self.called(rider, in: .spanish)) marcó \(words.spanish) adelante"), .essential) { [weak self] in self?.isAhead(pin) ?? false }
            }
            return
        }
        show(line.english)
        speak?(line, importance, relevant)
    }

    private func show(_ text: String, for rider: UUID? = nil) {
        // A call for help stays until it is dismissed or taken back.
        guard calls.isEmpty, rider == nil || membership?.rider == rider else { return }
        bannerTimer?.cancel()
        let next = Banner(text: text, urgent: false)
        banner = next
        guard rider == nil || membership?.rider == rider else {
            if banner?.id == next.id { banner = nil }
            return
        }
        bannerTimer = timers.schedule(after: .seconds(8)) { [weak self] in self?.banner = nil }
    }

    /// As long as the red banner is up.
    var someoneNeedsHelp: Bool { !calls.isEmpty }

    private func showCalls() {
        bannerTimer?.cancel()
        banner = calls.isEmpty ? nil : Banner(text: calls.map(\.text).joined(separator: "\n"), urgent: true)
        onUrgentCallsChanged?()
    }

    func dismissBanner() {
        calls = []
        showCalls()
    }

    private static func hazardWords(_ kind: GroupMessage.HazardKind) -> SpokenLine {
        switch kind {
        case .pothole: SpokenLine("pothole", "un bache")
        case .gravel: SpokenLine("gravel", "gravilla")
        case .water: SpokenLine("water", "agua")
        case .police: SpokenLine("police", "policía")
        case .roadblock: SpokenLine("roadblock", "una vía cortada")
        }
    }

    private func isAhead(_ pin: HazardPin) -> Bool {
        guard let position, clock.wallNow.timeIntervalSince(position.timestamp) < GroupRoster.staleAfter.seconds else { return false }
        if let route = progressOnRoute(), let along = route.line.along(pin.at, near: route.along, within: 40) {
            return along > route.along
        }
        guard let course = position.course, position.coordinate.distance(to: pin.at) <= 5_000 else { return false }
        let bearing = position.coordinate.bearing(to: pin.at)
        let difference = (bearing - course + 540).truncatingRemainder(dividingBy: 360) - 180
        return abs(difference) <= 60
    }

    private func alertForHazards(from sample: LocationSample) {
        let others = roster.hazards.filter { $0.rider != membership?.rider }
        let candidates = others.map { RoadAlertPlanner<UUID>.Candidate(id: $0.id, at: $0.at) }
        for alert in hazardPlanner.check(candidates, from: sample, route: progressOnRoute()) {
            guard let pin = others.first(where: { $0.id == alert.id }) else { continue }
            let words = Self.hazardWords(pin.kind)
            let name = Self.called(pin.by), nombre = Self.called(pin.by, in: .spanish)
            let line = SpokenLine("\(words.english.capitalized) in \(VoicePromptPlanner.spoken(alert.metres)), marked by \(name).",
                                  "\(words.spanish.capitalized) en \(VoicePromptPlanner.spoken(alert.metres, in: .spanish)), marcado por \(nombre).")
            show(line.english)
            speak?(line, .essential) { [weak self] in self?.isAhead(pin) ?? false }
        }
    }

    private func checkArrivals() {
        guard announcesArrivals else { return }
        var places = arrivalPlaces()
        if let point = meetingPoint?.at { places.append(.init(at: point, label: "the meeting point")) }
        places += ((roster.plan?.places ?? []) + (offeredPlan?.places ?? [])).map { .init(at: $0.at, label: $0.label) }
        var seen: Set<GroupArrivalWatch.Place> = []
        places = places.filter { seen.insert($0).inserted }
        for arrival in arrivalWatch.check(riders: roster.riders, places: places, now: now) {
            let spanishPlace = arrival.place == "the meeting point" ? "al punto de encuentro" : "a \(arrival.place)"
            let line = SpokenLine("\(Self.called(arrival.rider)) reached \(arrival.place)",
                                  "\(Self.called(arrival.rider, in: .spanish)) llegó \(spanishPlace)")
            show(line.english)
            speak?(line, .routine, nil)
        }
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
            let isFar = warnMetres > 0 && gap.metres > warnMetres
            // In slow traffic it can't be told who is ahead. That neither starts nor ends a separation.
            if isFar, gap.side == nil { continue }
            guard isFar, gap.side == .behind || rider.role == .lead else {
                apartSince[rider.id] = nil
                continue
            }
            let since = apartSince[rider.id] ?? now
            apartSince[rider.id] = since
            guard now.duration(since: since) >= Self.apartFor, warned.insert(rider.id).inserted else { continue }
            let metres = Int(gap.metres.rounded())
            let far = VoicePromptPlanner.spoken(metres), lejos = VoicePromptPlanner.spoken(metres, in: .spanish)
            let name = Self.called(rider.name), nombre = Self.called(rider.name, in: .spanish)
            let line = gap.side == .ahead
                ? SpokenLine("You are \(far) behind \(name), the lead",
                             "Vas \(lejos) detrás de \(nombre), que va al frente")
                : SpokenLine("\(name)\(rider.role == .sweep ? ", the sweep," : "") is \(far) behind",
                             "\(nombre)\(rider.role == .sweep ? ", que cierra el grupo," : "") va \(lejos) atrás")
            show(line.english)
            speak?(line, .routine, nil)
        }
    }

    static func title(_ role: GroupMessage.Role) -> String { role == .lead ? "Lead" : "Sweep" }

    /// "Ravi · Lead", for the map and lists.
    static func titled(_ rider: GroupRider) -> String {
        called(rider.name) + " · " + (rider.role.map { title($0) } ?? "Rider")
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
            let seen = seconds < 60 ? "Seen \(seconds) s ago" : "Seen \(seconds / 60) min ago"
            let distance = gap(to: rider).map { " · about \(Format.distance($0.metres)) away" } ?? ""
            return "\(seen), last known\(distance)"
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
