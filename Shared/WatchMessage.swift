import Foundation

struct WatchScope: Codable, Equatable, Sendable {
    let session: UUID
    let generation: Int
}

struct WatchCrash: Codable, Equatable, Sendable {
    let id: UUID
    let deadline: Date?
}

struct WatchSnapshot: Codable, Equatable, Sendable {
    let stream: UUID
    let revision: UInt64
    let capturedAt: Date
    let scope: WatchScope?
    let symbol: String?
    let distance: String?
    let guidanceExpiresAt: Date?
    var crash: WatchCrash?
    var confirmedArrival: Bool? = nil

    func positionIsFresh(at now: Date) -> Bool {
        guard scope != nil, let guidanceExpiresAt else { return false }
        return now < guidanceExpiresAt
    }

    func guidanceIsFresh(at now: Date) -> Bool {
        symbol != nil && distance != nil && positionIsFresh(at: now)
    }

    func currentCrash(at now: Date) -> WatchCrash? {
        let age = now.timeIntervalSince(capturedAt)
        return age.isFinite && age >= -1 ? crash : nil
    }

    var directionAccessibilityLabel: String {
        switch symbol {
        case "arrow.turn.up.left", "arrow.up.left": "Turn left"
        case "arrow.turn.up.right", "arrow.up.right": "Turn right"
        case "arrow.uturn.left": "U-turn left"
        case "arrow.uturn.right": "U-turn right"
        case "arrow.triangle.merge": "Merge"
        case "arrow.triangle.turn.up.right.circle": "Roundabout"
        case "ferry": "Ferry"
        case "flag.checkered": confirmedArrival == true ? "Arrived" : "Approaching destination"
        case "arrow.up": "Continue straight"
        default: "Follow directions on the phone"
        }
    }
}

enum WatchCue: String, Codable, Equatable, Sendable {
    case left, right, maneuver, sharpBend, groupSOS, weather, crash, distance, arrival, stopped
}

struct WatchEvent: Codable, Equatable, Sendable {
    let id: UUID
    let sentAt: Date
    let snapshot: WatchSnapshot
    let cue: WatchCue
}

struct WatchOkay: Codable, Equatable, Sendable {
    let incident: UUID
    let sentAt: Date

    func isFresh(at now: Date) -> Bool { WatchTiming.isFresh(sentAt, at: now) }
}

enum WatchMessage: Codable, Equatable, Sendable {
    case snapshot(WatchSnapshot)
    case event(WatchEvent)
    case okay(WatchOkay)
}

enum WatchTiming {
    static func isFresh(_ sentAt: Date, at now: Date) -> Bool {
        let age = now.timeIntervalSince(sentAt)
        return age.isFinite && (-1...5).contains(age)
    }
}

struct WatchInbox {
    private(set) var snapshot: WatchSnapshot?
    private var recentEvents: [UUID] = []

    mutating func receive(_ message: WatchMessage, at now: Date) -> WatchCue? {
        switch message {
        case .snapshot(let incoming):
            _ = accept(incoming, at: now)
            return nil
        case .event(let event):
            guard WatchTiming.isFresh(event.sentAt, at: now), !recentEvents.contains(event.id),
                  accept(event.snapshot, at: now) else { return nil }
            switch event.cue {
            case .left, .right, .maneuver, .sharpBend, .distance, .arrival:
                guard event.snapshot.positionIsFresh(at: now) else { return nil }
            case .groupSOS, .weather, .crash, .stopped:
                break
            }
            recentEvents.append(event.id)
            if recentEvents.count > 256 { recentEvents.removeFirst() }
            return event.cue
        case .okay:
            return nil
        }
    }

    private mutating func accept(_ incoming: WatchSnapshot, at now: Date) -> Bool {
        let age = now.timeIntervalSince(incoming.capturedAt)
        guard age.isFinite, age >= -1 else { return false }
        if let current = snapshot {
            if current.stream == incoming.stream {
                guard incoming.revision >= current.revision else { return false }
                if incoming.revision == current.revision, incoming != current { return false }
            } else {
                guard incoming.capturedAt > current.capturedAt else { return false }
                recentEvents.removeAll()
            }
        }
        snapshot = incoming
        return true
    }
}
