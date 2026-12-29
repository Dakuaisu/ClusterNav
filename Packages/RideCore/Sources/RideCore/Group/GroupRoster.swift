import Foundation

public struct HazardPin: Sendable, Equatable, Identifiable {
    public let id: UUID
    public let rider: UUID
    public let by: String
    public let kind: GroupMessage.HazardKind
    public let at: Coordinate
    public let markedAt: MonotonicInstant
}

public struct GroupRider: Sendable, Equatable, Identifiable {
    public let id: UUID
    public var name: String
    public var position: GroupMessage.Position?
    /// When the position was measured, on this phone's clock.
    public var measuredAt: MonotonicInstant
    /// Since when they haven't moved; nil while moving.
    public var stoppedSince: MonotonicInstant?
    /// Smallest free number when they joined; picks their colour.
    public var slot: Int
    public var role: GroupMessage.Role?
    var sent: Int64
    var heardAt: MonotonicInstant
    var anchor: Coordinate?
    /// The last few, because a call for help goes on after another message.
    var notes: [UUID] = []
    var needsHelp = false

    public func age(at now: MonotonicInstant) -> Duration { max(now.duration(since: measuredAt), .zero) }
    /// Older than this and they are shown where they were last seen, not where they are.
    public func isStale(at now: MonotonicInstant) -> Bool { age(at: now) > GroupRoster.staleAfter }
    public func hasStopped(at now: MonotonicInstant) -> Bool {
        !isStale(at: now) && (stoppedSince.map { now.duration(since: $0) >= GroupRoster.stoppedAfter } ?? false)
    }
}

/// The other riders, as far as their messages say.
public struct GroupRoster: Sendable {
    public enum Event: Sendable, Equatable {
        case joined(String)
        case left(String)
        case note(UUID, String, GroupMessage.Note)
        case meet(String)
        case meetCleared(String)
        case plan(String)
        case hazard(UUID, by: String, kind: GroupMessage.HazardKind)
    }

    public static let staleAfter: Duration = .seconds(25)
    public static let stoppedAfter: Duration = .seconds(60)
    public static let forgetAfter: Duration = .seconds(3_600)
    /// Notes older than this were for someone else's moment.
    static let noteLifetime: Duration = .seconds(60)
    /// Except a call for help: long enough for a friend to come out of a stretch without signal.
    public static let helpLifetime: Duration = .seconds(600)
    static let maxRiders = 32
    static let maxNotes = 10
    static let movedMetres = 30.0

    public private(set) var riders: [GroupRider] = []
    public private(set) var hazards: [HazardPin] = []
    public private(set) var meet: GroupMessage.Meet?
    /// Offered by another rider; nil once this rider offers their own.
    public private(set) var plan: GroupMessage.Plan?
    private var lastPlanSet: Int64 = 0
    /// Whose older messages may still be on their way. The last ones are enough.
    private(set) var departed: [(rider: UUID, sent: Int64)] = []

    public init() {}

    public mutating func receive(_ message: GroupMessage, heldFor: Duration, now: MonotonicInstant) -> [Event] {
        guard heldFor < Self.forgetAfter else { return [] }
        if let left = departed.last(where: { $0.rider == message.rider }), message.sent <= left.sent { return [] }
        let index = riders.firstIndex { $0.id == message.rider }
        if let index, message.sent <= riders[index].sent { return [] }
        if message.leaving == true {
            guard let index else { return [] }
            departed = (departed + [(message.rider, message.sent)]).suffix(Self.maxRiders)
            return [.left(riders.remove(at: index).name)]
        }
        var events: [Event] = []
        let heard = now - heldFor, measured = heard - .seconds(message.position?.age ?? 0)
        var rider: GroupRider
        if let index {
            rider = riders[index]
            // Without signal or GPS for a while, they may have been somewhere else in between.
            if measured.duration(since: rider.measuredAt) > Self.staleAfter { rider.anchor = nil }
        } else {
            // A group is only half as large, so the others have left without a word.
            if riders.count >= Self.maxRiders, let oldest = riders.min(by: { $0.heardAt < $1.heardAt }) { riders.removeAll { $0.id == oldest.id } }
            let slot = (0...).first { slot in !riders.contains { $0.slot == slot } } ?? 0
            rider = GroupRider(id: message.rider, name: message.name, measuredAt: measured, slot: slot, sent: 0, heardAt: heard)
            events.append(.joined(message.name))
        }
        rider.sent = message.sent
        rider.heardAt = heard
        rider.name = message.name
        rider.role = message.role.flatMap(GroupMessage.Role.init(rawValue:))
        if let position = message.position {
            rider.position = position
            rider.measuredAt = measured
            let moved = rider.anchor.map { $0.distance(to: position.at) > max(Self.movedMetres, position.accuracy) } ?? true
            if moved || (position.speed ?? 0) > 3 {
                rider.anchor = position.at
                rider.stoppedSince = nil
            } else if rider.stoppedSince == nil {
                rider.stoppedSince = measured
            }
        }
        if let note = message.note, !rider.notes.contains(note.id) {
            rider.notes = (rider.notes + [note.id]).suffix(Self.maxNotes)
            if let kind = GroupMessage.Note(rawValue: note.kind) {
                let isAboutHelp = kind == .help || kind == .allGood && rider.needsHelp
                if heldFor < (isAboutHelp ? Self.helpLifetime : Self.noteLifetime) {
                    if isAboutHelp { rider.needsHelp = kind == .help }
                    events.append(.note(message.rider, message.name, kind))
                }
            }
        }
        if let index { riders[index] = rider } else { riders.append(rider) }
        if let new = message.plan, new.set > lastPlanSet {
            lastPlanSet = new.set
            plan = new
            events.append(.plan(new.by))
        }
        if let new = message.meet, new.set > meet?.set ?? 0 {
            let had = meet?.at != nil
            meet = new
            if new.at != nil { events.append(.meet(new.by)) } else if had { events.append(.meetCleared(new.by)) }
        }
        for hazard in message.hazards ?? [] {
            if addHazard(hazard, by: message.name, rider: message.rider, heldFor: heldFor, now: now),
               hazard.age + heldFor.seconds <= 600, let kind = GroupMessage.HazardKind(rawValue: hazard.kind) {
                events.append(.hazard(hazard.id, by: message.name, kind: kind))
            }
        }
        return events
    }

    @discardableResult
    public mutating func addHazard(_ hazard: GroupMessage.Hazard, by: String, rider: UUID,
                                   heldFor: Duration, now: MonotonicInstant) -> Bool {
        let age = hazard.age + heldFor.seconds
        guard age.isFinite, age >= 0, age < 1_800, let kind = GroupMessage.HazardKind(rawValue: hazard.kind),
              !hazards.contains(where: { $0.id == hazard.id }) else { return false }
        if hazards.count >= 64, let oldest = hazards.indices.min(by: { hazards[$0].markedAt < hazards[$1].markedAt }) {
            hazards.remove(at: oldest)
        }
        hazards.append(HazardPin(id: hazard.id, rider: rider, by: by, kind: kind, at: hazard.at, markedAt: now - .seconds(age)))
        return true
    }

    /// This phone's rider set or called off the meeting point.
    public mutating func setMeet(_ new: GroupMessage.Meet) {
        // Must beat the one it replaces even when that phone's clock runs ahead.
        meet = GroupMessage.Meet(at: new.at, by: new.by, set: max(new.set, (meet?.set ?? 0) + 1))
    }

    /// This phone's rider offers a plan, which replaces anyone else's.
    public mutating func offer(_ new: GroupMessage.Plan) -> GroupMessage.Plan {
        var new = new
        new.set = max(new.set, lastPlanSet + 1)
        lastPlanSet = new.set
        plan = nil
        return new
    }

    public mutating func prune(now: MonotonicInstant) {
        riders.removeAll { now.duration(since: $0.heardAt) >= Self.forgetAfter }
        hazards.removeAll { now.duration(since: $0.markedAt) >= .seconds(1_800) }
    }
}

private func - (instant: MonotonicInstant, duration: Duration) -> MonotonicInstant {
    MonotonicInstant(offset: instant.offset - duration)
}

/// Where a friend is relative to this rider.
public struct GroupGap: Sendable, Equatable {
    public enum Side: Sendable, Equatable { case ahead, behind }

    public var side: Side?
    public var metres: Double
    /// Measured along this rider's own route, rather than as the crow flies.
    public var alongRoute: Bool

    static let onRouteMetres = 60.0
    static let movingMetresPerSecond = 3.0

    /// `route` is the line being ridden and how far along it this rider is.
    public init(from me: LocationSample, to friend: Coordinate, route: (line: RouteLine, along: Double)?) {
        let direct = me.coordinate.distance(to: friend)
        if let route, let theirs = route.line.along(friend, near: route.along, within: Self.onRouteMetres) {
            let gap = theirs - route.along
            self.init(side: abs(gap) < 30 ? nil : gap > 0 ? .ahead : .behind, metres: abs(gap), alongRoute: true)
            return
        }
        var side: Side?
        if let speed = me.speed, speed >= Self.movingMetresPerSecond, let course = me.course, direct >= 30 {
            let off = abs(RoutePolyline.turn(from: course, to: me.coordinate.bearing(to: friend)))
            side = off <= 60 ? .ahead : off >= 120 ? .behind : nil
        }
        self.init(side: side, metres: direct, alongRoute: false)
    }

    init(side: Side?, metres: Double, alongRoute: Bool) {
        self.side = side
        self.metres = metres
        self.alongRoute = alongRoute
    }
}

public extension Coordinate {
    /// Initial great-circle bearing in degrees clockwise from north.
    func bearing(to other: Coordinate) -> Double {
        let p1 = latitude * .pi / 180, p2 = other.latitude * .pi / 180
        let dl = (other.longitude - longitude) * .pi / 180
        let degrees = atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)) * 180 / .pi
        return degrees < 0 ? degrees + 360 : degrees
    }
}
