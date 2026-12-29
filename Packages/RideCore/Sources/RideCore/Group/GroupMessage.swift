import CryptoKit
import Foundation

/// Everything one rider tells the group, complete every time, so a lost message or a late
/// joiner needs no catching up. The wire format is described in docs/protocol/group-ride.md.
public struct GroupMessage: Sendable, Equatable, Codable {
    public struct Position: Sendable, Equatable, Codable {
        public var at: Coordinate
        /// Metres.
        public var accuracy: Double
        /// Metres per second.
        public var speed: Double?
        /// Degrees clockwise from north.
        public var course: Double?
        /// Seconds between measuring and sending.
        public var age: Double

        public init(at: Coordinate, accuracy: Double, speed: Double? = nil, course: Double? = nil, age: Double = 0) {
            self.at = at
            self.accuracy = accuracy
            self.speed = speed
            self.course = course
            self.age = age
        }
    }

    public enum Note: String, Sendable, Codable, CaseIterable {
        case fuel, wait, goOn, pullOver, allGood, help
    }

    public struct SentNote: Sendable, Equatable, Codable {
        public var id: UUID
        /// Raw, so a kind added by a newer app doesn't make the whole message unreadable.
        public var kind: String
        public init(id: UUID = UUID(), kind: Note) {
            self.id = id
            self.kind = kind.rawValue
        }
    }

    /// Where the group agreed to meet. The newest wins; `at` is nil once it is called off.
    public struct Meet: Sendable, Equatable, Codable {
        public var at: Coordinate?
        public var by: String
        /// Sender's clock, milliseconds since 1970.
        public var set: Int64

        public init(at: Coordinate?, by: String, set: Int64) {
            self.at = at
            self.by = by
            self.set = set
        }
    }

    /// A destination and stops someone offers the group to follow. The newest wins.
    public struct Plan: Sendable, Equatable, Codable {
        /// Short keys, few decimals and short labels: a full plan must fit in one message.
        public struct Place: Sendable, Equatable, Codable {
            public var at: Coordinate
            public var label: String

            public init(at: Coordinate, label: String) {
                func rounded(_ value: Double) -> Double { (value * 100_000).rounded() / 100_000 }
                self.at = Coordinate(latitude: rounded(at.latitude), longitude: rounded(at.longitude)) ?? at
                self.label = Self.shortened(label)
            }

            static func shortened(_ label: String) -> String {
                var short = GroupMessage.cleaned(label)
                while short.utf8.count > GroupMessage.maxNameLength { short.removeLast() }
                return short
            }

            private enum CodingKeys: String, CodingKey { case latitude = "a", longitude = "o", label = "l" }

            public init(from decoder: Decoder) throws {
                let c = try decoder.container(keyedBy: CodingKeys.self)
                guard let at = Coordinate(latitude: try c.decode(Double.self, forKey: .latitude),
                                          longitude: try c.decode(Double.self, forKey: .longitude)) else {
                    throw DecodingError.dataCorruptedError(forKey: .latitude, in: c, debugDescription: "out of range")
                }
                self.init(at: at, label: try c.decode(String.self, forKey: .label))
            }

            public func encode(to encoder: Encoder) throws {
                var c = encoder.container(keyedBy: CodingKeys.self)
                try c.encode(at.latitude, forKey: .latitude)
                try c.encode(at.longitude, forKey: .longitude)
                try c.encode(label, forKey: .label)
            }
        }

        /// Stops in riding order, then the destination.
        public var places: [Place]
        public var by: String
        /// Sender's clock, milliseconds since 1970.
        public var set: Int64

        public init(places: [Place], by: String, set: Int64) {
            self.places = places
            self.by = by
            self.set = set
        }
    }

    public enum Role: String, Sendable, Codable, CaseIterable {
        case lead, sweep
    }

    public enum HazardKind: String, Sendable, Codable, CaseIterable {
        case pothole, gravel, water, police, roadblock
    }

    public struct Hazard: Sendable, Equatable, Codable {
        public var id: UUID
        public var kind: String
        public var at: Coordinate
        public var age: Double

        public init(id: UUID = UUID(), kind: HazardKind, at: Coordinate, age: Double) {
            self.init(id: id, rawKind: kind.rawValue, at: at, age: age)
        }

        private init(id: UUID, rawKind: String, at: Coordinate, age: Double) {
            func rounded(_ value: Double) -> Double { (value * 100_000).rounded() / 100_000 }
            self.id = id
            kind = rawKind
            self.at = Coordinate(latitude: rounded(at.latitude), longitude: rounded(at.longitude)) ?? at
            self.age = age
        }

        private enum CodingKeys: String, CodingKey { case id, kind, at, age }

        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.init(id: try c.decode(UUID.self, forKey: .id), rawKind: try c.decode(String.self, forKey: .kind),
                      at: try c.decode(Coordinate.self, forKey: .at), age: try c.decode(Double.self, forKey: .age))
        }
    }

    private struct LossyHazards: Decodable {
        var items: [Hazard] = []

        init(from decoder: Decoder) {
            guard var array = try? decoder.unkeyedContainer() else { return }
            while !array.isAtEnd {
                let index = array.currentIndex
                if let item = try? array.decode(Hazard.self) {
                    items.append(item)
                } else if (try? array.decodeNil()) != true {
                    _ = try? array.superDecoder()
                }
                if array.currentIndex == index { break }
            }
        }
    }

    public static let version = 1
    /// The relay ends the connection of anyone sending more than this.
    public static let maxSealedLength = 2_048
    public static let maxNameLength = 24
    /// One character can be 25 bytes long, and a message has room for only so many.
    static let maxNameBytes = 96

    public var v = GroupMessage.version
    public var rider: UUID
    /// Sender's clock in milliseconds, always increasing: an older message is a replay.
    public var sent: Int64
    public var name: String
    public var position: Position?
    public var note: SentNote?
    public var meet: Meet?
    public var leaving: Bool?
    /// Only in some messages: it is large and rarely changes.
    public var plan: Plan?
    /// Raw, like a note's kind. See `Role`.
    public var role: String?
    public var hazards: [Hazard]?

    public init(rider: UUID, sent: Int64, name: String, position: Position? = nil, note: SentNote? = nil,
                meet: Meet? = nil, leaving: Bool? = nil, plan: Plan? = nil, role: Role? = nil, hazards: [Hazard]? = nil) {
        self.rider = rider
        self.sent = sent
        self.name = Self.cleaned(name)
        self.position = position
        self.note = note
        self.meet = meet
        self.leaving = leaving
        self.plan = plan
        self.role = role?.rawValue
        self.hazards = hazards
    }

    private enum CodingKeys: String, CodingKey { case v, rider, sent, name, position, note, meet, leaving, plan, role, hazards }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        v = try c.decode(Int.self, forKey: .v)
        rider = try c.decode(UUID.self, forKey: .rider)
        sent = try c.decode(Int64.self, forKey: .sent)
        name = try c.decode(String.self, forKey: .name)
        position = try c.decodeIfPresent(Position.self, forKey: .position)
        note = try c.decodeIfPresent(SentNote.self, forKey: .note)
        meet = try c.decodeIfPresent(Meet.self, forKey: .meet)
        leaving = try c.decodeIfPresent(Bool.self, forKey: .leaving)
        plan = try c.decodeIfPresent(Plan.self, forKey: .plan)
        role = try c.decodeIfPresent(String.self, forKey: .role)
        hazards = try c.decodeIfPresent(LossyHazards.self, forKey: .hazards)?.items
    }

    /// Joiners count as control characters, but emoji and Indian scripts are written with them.
    private static let unwanted = CharacterSet.controlCharacters.subtracting(CharacterSet(charactersIn: "\u{200C}\u{200D}"))

    public static func cleaned(_ name: String) -> String {
        let oneLine = name.components(separatedBy: unwanted).joined(separator: " ")
            .trimmingCharacters(in: .whitespaces)
        var name = String(oneLine.prefix(maxNameLength))
        while name.utf8.count > maxNameBytes { name.removeLast() }
        return name
    }

    public func sealed(for invite: GroupInvite) throws -> String {
        let box = try AES.GCM.seal(JSONEncoder().encode(self), using: invite.key)
        guard let combined = box.combined else { throw CryptoKitError.incorrectParameterSize }
        return combined.base64EncodedString()
    }

    /// Leaves room to count on from it.
    private static func isTime(_ milliseconds: Int64) -> Bool { milliseconds > 0 && milliseconds < Int64.max / 2 }

    /// More than any wrong time zone puts a clock ahead.
    static let furthestAhead: TimeInterval = 86_400

    /// One relay frame: `<milliseconds the relay held it> <base64 of nonce, ciphertext and tag>`.
    /// Nil for anything not sealed with this group's key or not sensible.
    public static func open(frame: String, invite: GroupInvite, now: Date) -> (message: GroupMessage, heldFor: Duration)? {
        /// The newest meeting point and route win, so none may come from the far future.
        func isNow(_ milliseconds: Int64) -> Bool {
            isTime(milliseconds) && Double(milliseconds) / 1_000 < now.timeIntervalSince1970 + furthestAhead
        }
        let parts = frame.split(separator: " ", maxSplits: 1)
        guard parts.count == 2, let held = Int64(parts[0]), held >= 0, held < 86_400_000,
              let data = Data(base64Encoded: String(parts[1])), let box = try? AES.GCM.SealedBox(combined: data),
              let plain = try? AES.GCM.open(box, using: invite.key),
              var message = try? JSONDecoder().decode(GroupMessage.self, from: plain),
              message.v == version, isTime(message.sent) else { return nil }
        message.name = cleaned(message.name)
        if let meet = message.meet { message.meet = isNow(meet.set) ? Meet(at: meet.at, by: cleaned(meet.by), set: meet.set) : nil }
        if let plan = message.plan {
            message.plan?.by = cleaned(plan.by)
            if plan.places.isEmpty || plan.places.count > Itinerary.maxStops + 1 || !isNow(plan.set) { message.plan = nil }
        }
        if let hazards = message.hazards {
            message.hazards = Array(hazards.filter { $0.age.isFinite && (0...1_800).contains($0.age)
                && HazardKind(rawValue: $0.kind) != nil }.prefix(4))
        }
        if let p = message.position {
            guard p.accuracy.isFinite, (0...10_000).contains(p.accuracy), p.age.isFinite, (0...86_400).contains(p.age)
            else { return nil }
            if !(p.speed.map { $0.isFinite && (0...150).contains($0) } ?? true) { message.position?.speed = nil }
            if !(p.course.map { $0.isFinite && (0..<360).contains($0) } ?? true) { message.position?.course = nil }
        }
        return (message, .milliseconds(held))
    }
}
