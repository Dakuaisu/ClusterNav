import Foundation

/// Privacy-restricted event log for the shareable diagnostics export.
///
/// Events are typed and carry only categories, counts and states: there is no
/// free-text field, so coordinates, road names, keys and bike identifiers cannot
/// be recorded even by mistake.
public struct DiagnosticsLog: Sendable, Equatable {
    public enum Event: Sendable, Equatable {
        case appLaunched(live: Bool)
        case navigationState(NavigationState)
        case dashboard(DashboardSummary)
        case link(LinkSummary)
        case write(WriteSummary)
        case routeRequest(RouteRequestSummary)
        case permission(PermissionSummary)
        /// Seconds without a position during a ride.
        case gpsGap(seconds: Int)
        case estimate(on: Bool)
        case group(GroupLinkSummary)
        case network(online: Bool)
        case heat(hot: Bool)
        /// The bike took unusually long to answer.
        case slowWrite(milliseconds: Int)
    }

    public enum GroupLinkSummary: Sendable, Equatable {
        case connecting, online, offline
        /// With the relay's or the system's WebSocket close code, when there was one.
        case closed(code: Int?)
    }

    public static let slowWriteMilliseconds = 500

    public enum DashboardSummary: String, Sendable, Equatable {
        case guidance, clearedNoSession, clearedNotGuiding, clearedNoStep, clearedUnsupported
        case clearedMissingProgress, clearedStale, clearedInvalid

        public init(_ intent: DashboardIntent) {
            switch intent {
            case .guidance, .display: self = .guidance
            case .clear(.noSession): self = .clearedNoSession
            case .clear(.notGuiding): self = .clearedNotGuiding
            case .clear(.noStep): self = .clearedNoStep
            case .clear(.unsupportedManeuver): self = .clearedUnsupported
            case .clear(.missingProgress): self = .clearedMissingProgress
            case .clear(.stale): self = .clearedStale
            case .clear(.invalidValues): self = .clearedInvalid
            }
        }
    }

    public enum LinkSummary: String, Sendable, Equatable {
        case unavailable, idle, scanning, connecting, discovering, ready, reconnecting
        case failedServiceNotFound, failedCharacteristic, failedWriteLength, failedTimeout, gaveUp

        public init(_ state: BikeLinkState) {
            switch state {
            case .unavailable: self = .unavailable
            case .idle: self = .idle
            case .scanning: self = .scanning
            case .connecting: self = .connecting
            case .discovering, .needsCode, .checkingCode, .needsModel: self = .discovering
            case .ready: self = .ready
            case .reconnecting: self = .reconnecting
            case .failed(.serviceNotFound): self = .failedServiceNotFound
            case .failed(.characteristicNotFound), .failed(.characteristicNotWritable): self = .failedCharacteristic
            case .failed(.writeLengthTooSmall): self = .failedWriteLength
            case .failed(.connectTimeout): self = .failedTimeout
            case .failed(.refused): self = .failedCharacteristic
            case .failed(.gaveUp): self = .gaveUp
            }
        }
    }

    public enum WriteSummary: String, Sendable, Equatable {
        case rejectedTooLarge, failed, timedOut, clearAcknowledged, clearHandedOff, unhealthy

        public init(_ event: ClusterWriteEvent) {
            switch event {
            case .rejectedTooLarge: self = .rejectedTooLarge
            case .failed: self = .failed
            case .timedOut: self = .timedOut
            case .clearAcknowledged: self = .clearAcknowledged
            case .clearHandedOff: self = .clearHandedOff
            case .unhealthy: self = .unhealthy
            }
        }
    }

    public enum RouteRequestSummary: String, Sendable, Equatable {
        case authorized, deniedDisabled, deniedInFlight, deniedTooSoon, deniedLimit, deniedInvalid
        case succeeded, failedNoRoute, failedNetwork, failedQuota, failedKey, failedOther, cancelled

        public init(_ denial: RouteRequestDenial) {
            switch denial {
            case .providerDisabled: self = .deniedDisabled
            case .requestInFlight: self = .deniedInFlight
            case .tooSoon: self = .deniedTooSoon
            case .dailyLimitReached, .monthlyLimitReached: self = .deniedLimit
            case .invalidDestinationCount: self = .deniedInvalid
            }
        }
    }

    public enum PermissionSummary: String, Sendable, Equatable {
        case bluetoothDenied, locationDenied, locationWhenInUse, locationAlways
    }

    public struct Entry: Sendable, Equatable {
        public var offset: Duration
        public var event: Event
    }

    public private(set) var entries: [Entry] = []
    private var writes = (count: 0, total: 0, slowest: 0)

    public static func == (a: Self, b: Self) -> Bool { a.entries == b.entries && a.capacity == b.capacity && a.writes == b.writes }

    /// Ordinary answers are only counted, or they would push everything else out.
    public mutating func recordWrite(milliseconds: Int, at instant: MonotonicInstant) {
        writes = (writes.count + 1, writes.total + milliseconds, max(writes.slowest, milliseconds))
        if milliseconds >= Self.slowWriteMilliseconds { record(.slowWrite(milliseconds: milliseconds), at: instant) }
    }

    public let capacity: Int

    public init(capacity: Int = 500) {
        self.capacity = max(capacity, 0)
    }

    public mutating func record(_ event: Event, at instant: MonotonicInstant) {
        if let last = entries.last, last.event == event { return }
        entries.append(Entry(offset: instant.offset, event: event))
        if entries.count > capacity { entries.removeFirst(entries.count - capacity) }
    }

    public mutating func removeAll() {
        entries.removeAll()
        writes = (0, 0, 0)
    }

    /// Plain-text export: versions, per-category counts and the event timeline.
    public func export(appVersion: String, sdkVersion: String?, osVersion: String, openedAt: Date? = nil) -> String {
        var lines = [
            "ClusterNav diagnostics",
            "app \(appVersion)",
            "os \(osVersion)",
            "navigation sdk \(sdkVersion ?? "not initialised")",
            "events \(entries.count) (capacity \(capacity))",
        ]
        // Lets "it happened around half past four" be found in the timeline.
        if let openedAt { lines.append("+0ms is \(openedAt.formatted(.iso8601))") }
        if writes.count > 0 {
            lines.append("bike answers \(writes.count), average \(writes.total / writes.count) ms, slowest \(writes.slowest) ms")
        }
        lines.append("")
        var counts: [String: Int] = [:]
        for entry in entries { counts[Self.category(entry.event), default: 0] += 1 }
        lines += counts.keys.sorted().map { "count \($0) \(counts[$0]!)" }
        lines.append("")
        lines += entries.map { entry in
            let ms = entry.offset.components.seconds * 1000 + entry.offset.components.attoseconds / 1_000_000_000_000_000
            return "+\(ms)ms \(Self.describe(entry.event))"
        }
        return lines.joined(separator: "\n") + "\n"
    }

    static func category(_ event: Event) -> String {
        switch event {
        case .appLaunched: "app"
        case .navigationState: "navigation"
        case .dashboard: "dashboard"
        case .link: "link"
        case .write: "write"
        case .routeRequest: "route"
        case .permission: "permission"
        case .gpsGap: "gps gap"
        case .estimate: "estimate"
        case .group: "group"
        case .network: "network"
        case .heat: "heat"
        case .slowWrite: "slow write"
        }
    }

    static func describe(_ event: Event) -> String {
        switch event {
        case .appLaunched(let live): "app launched mode=\(live ? "live" : "simulation")"
        case .navigationState(let state): "navigation \(describe(state))"
        case .dashboard(let s): "dashboard \(s.rawValue)"
        case .link(let s): "link \(s.rawValue)"
        case .write(let s): "write \(s.rawValue)"
        case .routeRequest(let s): "route \(s.rawValue)"
        case .permission(let s): "permission \(s.rawValue)"
        case .gpsGap(let seconds): "gps gap \(seconds) s"
        case .estimate(let on): "estimate \(on ? "started" : "ended")"
        case .group(.connecting): "group connecting"
        case .group(.online): "group online"
        case .group(.offline): "group offline"
        case .group(.closed(let code)): "group closed code=\(code.map(String.init) ?? "none")"
        case .network(let online): "network \(online ? "online" : "offline")"
        case .heat(let hot): "phone \(hot ? "hot" : "cooled down")"
        case .slowWrite(let ms): "bike answered after \(ms) ms"
        }
    }

    static func describe(_ state: NavigationState) -> String {
        switch state {
        case .idle: "idle"
        case .preview: "preview"
        case .active: "active"
        case .rerouting: "rerouting"
        case .noLocation: "noLocation"
        case .arrived: "arrived"
        case .stopped: "stopped"
        case .failed(.locationPermissionDenied): "failed.locationDenied"
        case .failed(.travelModeUnsupported): "failed.travelModeUnsupported"
        case .failed(.routeUnavailable): "failed.routeUnavailable"
        case .failed(.providerDisabled): "failed.providerDisabled"
        }
    }
}
