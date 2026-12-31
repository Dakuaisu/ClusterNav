import Foundation

public struct CompanionCall: Sendable, Equatable, Identifiable {
    public let id: UUID
    public let text: String

    public init(id: UUID, text: String) { self.id = id; self.text = text }
}

public struct CompanionCrashAlert: Sendable, Equatable, Identifiable {
    public let id: UUID
    public let text: String

    public init(id: UUID, text: String) { self.id = id; self.text = text }
}

public struct CompanionFeed: Sendable {
    public struct State: Sendable, Equatable {
        public var session: SessionID?
        public var generation: RouteGeneration?
        public var navigation: NavigationSnapshot?
        public var bend: SharpBend?
        public var calls: [CompanionCall] = []
        public var weather: [WeatherHazard] = []
        public var crash: CompanionCrashAlert?

        public init() {}
    }

    public enum Event: Sendable, Equatable {
        case newStep(GuidanceStep)
        case approach(GuidanceStep)
        case sharpBend(SharpBend)
        case groupSOS(CompanionCall)
        case weather(WeatherHazard)
        case crash(CompanionCrashAlert)
        case distanceMilestone(Int)
        case arrival
        case stopped
    }

    private enum StepKey: Sendable, Hashable {
        case sequence(Int)
        case details(Maneuver, RoundaboutDirection?, Int?, String?)

        init(_ step: GuidanceStep) {
            if let sequence = step.sequence { self = .sequence(sequence) }
            else { self = .details(step.maneuver, step.roundaboutDirection, step.roundaboutExit, step.roadText) }
        }
    }

    private struct BendKey: Sendable, Hashable {
        let along: Int
        let left: Bool
        let hairpin: Bool
    }

    public private(set) var state = State()
    private var lastObserved: MonotonicInstant?
    private var lastMeasurement: MonotonicInstant?
    private var lastTrusted: NavigationSnapshot?
    private var steps: Set<StepKey> = []
    private var approaches: Set<StepKey> = []
    private var bends: [BendKey] = []
    private var leastRemaining: Int?
    private var arrived = false
    private var activeCalls: Set<UUID> = []
    private var activeWeather: Set<WeatherHazard> = []
    private var activeCrash: UUID?

    /// A jump across several milestones emits only the nearest one, not a burst of old cues.
    public static let distanceMilestones = [100_000, 50_000, 20_000, 10_000, 5_000, 2_000, 1_000, 500]

    public init() {}

    public mutating func update(session: SessionID?, generation: RouteGeneration, snapshot: NavigationSnapshot?,
                                at now: MonotonicInstant, eligible: Bool, bend: SharpBend? = nil,
                                calls: [CompanionCall] = [], weather: [WeatherHazard] = [],
                                crash: CompanionCrashAlert? = nil) -> [Event] {
        guard let session else { return end() }
        if state.session == session, let current = state.generation, generation < current { return [] }
        if state.session != session {
            self = CompanionFeed()
            state.session = session
            state.generation = generation
        } else if state.generation != generation {
            resetNavigation()
            state.generation = generation
        }
        var events = updateAlerts(calls: calls, weather: weather, crash: crash)
        var acceptedMeasurement = false
        if let snapshot, snapshot.session == session, snapshot.generation == generation,
           snapshot.observedAt <= now, lastObserved.map({ snapshot.observedAt >= $0 }) ?? true {
            lastObserved = snapshot.observedAt
            if eligible, snapshot.state == .active || snapshot.state == .arrived, !arrived || snapshot.state == .arrived,
               let measured = snapshot.measurementAt, measured <= snapshot.observedAt, measured <= now,
               lastMeasurement.map({ measured > $0 }) ?? true,
               now < measured + RideHealthEvaluator.maxMeasurementAge {
                lastMeasurement = measured
                lastTrusted = snapshot
                acceptedMeasurement = true
                events += navigationEvents(snapshot)
            }
        }
        let pauses = snapshot.map { $0.session == session && $0.generation == generation && $0.state != .active && $0.state != .arrived } ?? false
        let trusted: NavigationSnapshot? = lastTrusted.flatMap { snapshot in
            guard eligible, !pauses, snapshot.state == .arrived || Self.isFresh(snapshot, at: now) else { return nil }
            return snapshot
        }
        state.navigation = trusted
        if let trusted, trusted.state == .active {
            if let snapshot, snapshot.session == session, snapshot.generation == generation,
               snapshot.state == .active, snapshot.measurementAt == trusted.measurementAt,
               snapshot.observedAt >= trusted.observedAt, snapshot.observedAt <= now,
               acceptedMeasurement || bend == nil {
                state.bend = bend
            }
        } else {
            state.bend = nil
        }
        if let bend = state.bend, bend.along.isFinite, abs(bend.along) < 1_000_000_000 {
            let key = BendKey(along: Int(bend.along.rounded()), left: bend.isLeft, hairpin: bend.isHairpin)
            if !bends.contains(key) {
                bends.append(key)
                if bends.count > 256 { bends.removeFirst() }
                events.append(.sharpBend(bend))
            }
        }
        return events
    }

    public mutating func end() -> [Event] {
        let wasActive = state.session != nil
        self = CompanionFeed()
        return wasActive ? [.stopped] : []
    }

    private static func isFresh(_ snapshot: NavigationSnapshot, at now: MonotonicInstant) -> Bool {
        guard let measured = snapshot.measurementAt, measured <= now else { return false }
        return now < measured + RideHealthEvaluator.maxMeasurementAge
    }

    private mutating func navigationEvents(_ snapshot: NavigationSnapshot) -> [Event] {
        if snapshot.state == .arrived {
            guard !arrived else { return [] }
            arrived = true
            return [.arrival]
        }
        guard snapshot.state == .active else { return [] }
        var events: [Event] = []
        if let step = snapshot.step, step.maneuver != .unsupported {
            let key = StepKey(step)
            if steps.insert(key).inserted { events.append(.newStep(step)) }
            if (0...VoicePromptPlanner.midMetres).contains(step.distanceMetres), approaches.insert(key).inserted {
                events.append(.approach(step))
            }
        }
        if let remaining = snapshot.remainingMetres, remaining >= 0 {
            if let previous = leastRemaining, remaining < previous,
               let milestone = Self.distanceMilestones.filter({ remaining <= $0 && $0 < previous }).min() {
                events.append(.distanceMilestone(milestone))
            }
            leastRemaining = min(leastRemaining ?? remaining, remaining)
        }
        return events
    }

    private mutating func updateAlerts(calls: [CompanionCall], weather: [WeatherHazard],
                                       crash: CompanionCrashAlert?) -> [Event] {
        var events: [Event] = [], seenCalls = activeCalls, seenWeather = activeWeather
        for call in calls where seenCalls.insert(call.id).inserted { events.append(.groupSOS(call)) }
        for hazard in weather where seenWeather.insert(hazard).inserted { events.append(.weather(hazard)) }
        if let crash, crash.id != activeCrash { events.append(.crash(crash)) }
        activeCalls = Set(calls.map(\.id))
        activeWeather = Set(weather)
        activeCrash = crash?.id
        state.calls = calls
        state.weather = weather
        state.crash = crash
        return events
    }

    private mutating func resetNavigation() {
        lastObserved = nil
        lastMeasurement = nil
        lastTrusted = nil
        steps = []
        approaches = []
        bends = []
        leastRemaining = nil
        arrived = false
        state.navigation = nil
        state.bend = nil
    }
}
