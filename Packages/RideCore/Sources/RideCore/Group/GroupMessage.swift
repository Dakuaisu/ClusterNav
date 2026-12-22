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
        case fuel, wait, goOn, help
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

    public static let version = 1
    public static let maxNameLength = 24

    public var v = GroupMessage.version
    public var rider: UUID
    /// Sender's clock in milliseconds, always increasing: an older message is a replay.
    public var sent: Int64
    public var name: String
    public var position: Position?
    public var note: SentNote?
    public var meet: Meet?
    public var leaving: Bool?

    public init(rider: UUID, sent: Int64, name: String, position: Position? = nil, note: SentNote? = nil,
                meet: Meet? = nil, leaving: Bool? = nil) {
        self.rider = rider
        self.sent = sent
        self.name = Self.cleaned(name)
        self.position = position
        self.note = note
        self.meet = meet
        self.leaving = leaving
    }

    public static func cleaned(_ name: String) -> String {
        let oneLine = name.components(separatedBy: .controlCharacters).joined(separator: " ")
            .trimmingCharacters(in: .whitespaces)
        return String(oneLine.prefix(maxNameLength))
    }

    public func sealed(for invite: GroupInvite) throws -> String {
        let box = try AES.GCM.seal(JSONEncoder().encode(self), using: invite.key)
        guard let combined = box.combined else { throw CryptoKitError.incorrectParameterSize }
        return combined.base64EncodedString()
    }

    /// One relay frame: `<milliseconds the relay held it> <base64 of nonce, ciphertext and tag>`.
    /// Nil for anything not sealed with this group's key or not sensible.
    public static func open(frame: String, invite: GroupInvite) -> (message: GroupMessage, heldFor: Duration)? {
        let parts = frame.split(separator: " ", maxSplits: 1)
        guard parts.count == 2, let held = Int64(parts[0]), held >= 0, held < 86_400_000,
              let data = Data(base64Encoded: String(parts[1])), let box = try? AES.GCM.SealedBox(combined: data),
              let plain = try? AES.GCM.open(box, using: invite.key),
              var message = try? JSONDecoder().decode(GroupMessage.self, from: plain),
              message.v == version, message.sent > 0, message.sent < Int64.max / 2 else { return nil }
        message.name = cleaned(message.name)
        if let by = message.meet?.by { message.meet?.by = cleaned(by) }
        if let p = message.position {
            guard p.accuracy.isFinite, (0...10_000).contains(p.accuracy), p.age.isFinite, (0...86_400).contains(p.age)
            else { return nil }
            if !(p.speed.map { $0.isFinite && (0...150).contains($0) } ?? true) { message.position?.speed = nil }
            if !(p.course.map { $0.isFinite && (0..<360).contains($0) } ?? true) { message.position?.course = nil }
        }
        return (message, .milliseconds(held))
    }
}
