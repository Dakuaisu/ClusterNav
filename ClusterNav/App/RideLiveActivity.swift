import ActivityKit
import Foundation
import RideCore

/// Where Live Activity requests go: ActivityKit in the app, a recorder in tests.
@MainActor
protocol ActivitySink: AnyObject {
    func start(destination: String, state: RideActivityAttributes.ContentState, staleDate: Date?) -> String?
    /// False once the rider has swiped it away or iOS has ended it.
    func isShowing(_ id: String) -> Bool
    func update(_ id: String, state: RideActivityAttributes.ContentState, staleDate: Date?) async
    func end(_ id: String) async
    /// Every activity but the current one, asked for last: a ride may have started meanwhile.
    func endAll(except current: @MainActor () -> String?) async
}

@MainActor
final class ActivityKitSink: ActivitySink {
    func start(destination: String, state: RideActivityAttributes.ContentState, staleDate: Date?) -> String? {
        // UI tests pass -disableLiveActivity YES: the simulator's activity renderer is
        // too heavy for repeated automated rides.
        guard ActivityAuthorizationInfo().areActivitiesEnabled,
              !UserDefaults.standard.bool(forKey: "disableLiveActivity") else { return nil }
        return (try? Activity.request(attributes: RideActivityAttributes(destination: destination),
                                      content: ActivityContent(state: state, staleDate: staleDate)))?.id
    }

    func isShowing(_ id: String) -> Bool {
        Activity<RideActivityAttributes>.activities.contains { $0.id == id && [.active, .stale].contains($0.activityState) }
    }

    func update(_ id: String, state: RideActivityAttributes.ContentState, staleDate: Date?) async {
        await Self.update(id, state: state, staleDate: staleDate)
    }

    func end(_ id: String) async {
        await Self.end(id)
    }

    func endAll(except current: @MainActor () -> String?) async {
        for id in await Self.ids() where id != current() { await Self.end(id) }
    }

    // ActivityKit objects are not Sendable: each is used only where it was found.
    nonisolated private static func update(_ id: String, state: RideActivityAttributes.ContentState,
                                           staleDate: Date?) async {
        await Activity<RideActivityAttributes>.activities.first { $0.id == id }?
            .update(ActivityContent(state: state, staleDate: staleDate))
    }

    nonisolated private static func end(_ id: String) async {
        await Activity<RideActivityAttributes>.activities.first { $0.id == id }?.end(nil, dismissalPolicy: .immediate)
    }

    nonisolated private static func ids() async -> [String] { Activity<RideActivityAttributes>.activities.map(\.id) }
}

/// Starts, updates and ends the ride's Live Activity. All requests run one after
/// another on a single chain, so a late update can never overwrite End. Content is
/// derived from ride health: no direction is shown unless guidance is current.
///
/// Two independent clocks decide when to submit:
/// - freshness: a newer measurement's stale date is submitted at most every
///   `renewalInterval` (inside the five-second evidence lifetime), even when the
///   text is unchanged or a text change is still being held back;
/// - text: changes are throttled to `minimumInterval` (longer in energy saving);
///   warnings, buttons, symbol changes and new maneuvers go out at once. A held change that becomes equal
///   to what is shown again is dropped.
@MainActor
final class RideLiveActivity {
    private typealias State = RideActivityAttributes.ContentState

    private struct StepIdentity: Equatable {
        let session: SessionID
        let generation: RouteGeneration
        let sequence: Int?
    }

    private var activityID: String?
    private var changedDestination: String?
    private var shownState: State?
    private var stepIdentity: StepIdentity?
    private var shownStaleDate: Date?
    private var lastSubmit = Date.distantPast
    private var lastTextChange = Date.distantPast
    private var pendingText: State?
    private var latestStaleDate: Date?
    private var medicalLine: String?
    private var flush: TimerToken?
    private var chain: Task<Void, Never>?
    private let enabled: Bool
    private let sink: ActivitySink
    private let timers: RideTimers
    private let now: () -> Date
    private(set) var updates = 0
    var minimumInterval: TimeInterval = 2
    static let renewalInterval: TimeInterval = 2

    init(enabled: Bool, sink: ActivitySink, timers: RideTimers, now: @escaping () -> Date) {
        self.enabled = enabled
        self.sink = sink
        self.timers = timers
        self.now = now
    }

    /// Also when the ride now leads somewhere else. iOS starts an activity only while the app is open, and a
    /// stop can be skipped from the Lock Screen, so one that is showing is kept.
    func start(destination: String) {
        guard enabled else { return }
        var initial = State(symbol: "location.circle", headline: "Starting…", detail: destination, arrival: nil,
                            remaining: "", warning: false)
        initial.medicalLine = medicalLine
        flush?.cancel()
        flush = nil
        pendingText = nil
        stepIdentity = nil
        latestStaleDate = nil
        if let activityID, sink.isShowing(activityID) {
            changedDestination = destination
            initial.destination = destination
            return submit(initial, at: now())
        }
        changedDestination = nil
        activityID = sink.start(destination: destination, state: initial, staleDate: nil)
        shownState = initial
        shownStaleDate = nil
        lastSubmit = now()
        lastTextChange = lastSubmit
    }

    // MARK: Without a destination

    /// Distance changes slowly and the time ticks by itself, so few updates are needed.
    static let freeInterval: TimeInterval = 10
    static let freeRenewal: TimeInterval = 60
    static let freeLifetime: TimeInterval = 180

    func startFree(since: Date, metres: Double = 0, recording: Bool) {
        end()
        guard enabled else { return }
        var state = Self.freeState(since: since, metres: metres, recording: recording)
        state.medicalLine = medicalLine
        lastSubmit = now()
        latestStaleDate = lastSubmit.addingTimeInterval(Self.freeLifetime)
        activityID = sink.start(destination: "Just ride", state: state, staleDate: latestStaleDate)
        shownState = state
        shownStaleDate = latestStaleDate
    }

    /// iOS refuses one for a ride that began in the background.
    func startFreeIfMissing(since: Date, metres: Double, recording: Bool) {
        if activityID == nil { startFree(since: since, metres: metres, recording: recording) }
    }

    func updateFree(metres: Double, recording: Bool) {
        guard activityID != nil, let shown = shownState, let since = shown.since else { return }
        let time = now()
        var state = Self.freeState(since: since, metres: metres, recording: recording)
        state.medicalLine = medicalLine
        let waited = abs(time.timeIntervalSince(lastSubmit))
        let interval = minimumInterval > 2 ? 3 * Self.freeInterval : Self.freeInterval
        guard state.detail != shown.detail || waited >= (state == shown ? Self.freeRenewal : interval) else { return }
        latestStaleDate = time.addingTimeInterval(Self.freeLifetime)
        submit(state, at: time)
    }

    private static func freeState(since: Date, metres: Double, recording: Bool) -> State {
        State(symbol: BikeSymbol.filled, headline: Format.distance(metres), detail: recording ? "Recording" : "Not recording",
              arrival: nil, remaining: "", warning: false, since: since)
    }

    /// `staleDate` is when the current position stops being evidence.
    func update(_ snapshot: NavigationSnapshot, health: RideHealth, linkReady: Bool, staleDate: Date?,
                approach: RouteApproach? = nil, actions: RideActivityAttributes.Actions? = nil) {
        guard activityID != nil, let shown = shownState else { return }
        let time = now()
        var state = Self.state(for: snapshot, health: health, approach: approach, now: time)
        state.medicalLine = medicalLine
        state.actions = health.directionEligible && snapshot.state == .active ? actions : nil
        state.destination = changedDestination
        state.bikeConnected = linkReady
        let step = snapshot.state == .active ? snapshot.step.map {
            StepIdentity(session: snapshot.session, generation: snapshot.generation, sequence: $0.sequence)
        } : nil
        let newManeuver = step != stepIdentity
        stepIdentity = step
        latestStaleDate = staleDate
        if newManeuver || state.symbol != shown.symbol || state.warning != shown.warning || state.actions != shown.actions
            || state.bikeConnected != shown.bikeConnected {
            flush?.cancel()
            flush = nil
            pendingText = nil
            return submit(state, at: time)
        } else if state == shown {
            pendingText = nil
        } else {
            pendingText = state
        }
        reconcile(at: time)
    }

    func routeChanged() {
        guard activityID != nil, let shown = shownState else { return }
        if shown.headline == "Starting…", pendingText == nil { return }
        flush?.cancel()
        flush = nil
        pendingText = nil
        stepIdentity = nil
        latestStaleDate = nil
        var state = State.stale
        state.medicalLine = medicalLine
        state.destination = changedDestination
        state.bikeConnected = shown.bikeConnected
        submit(state, at: now())
    }

    func end() {
        flush?.cancel()
        flush = nil
        pendingText = nil
        guard let id = activityID else { return }
        activityID = nil
        changedDestination = nil
        shownState = nil
        stepIdentity = nil
        shownStaleDate = nil
        latestStaleDate = nil
        enqueue { [sink] in await sink.end(id) }
    }

    func setMedicalLine(_ line: String?) {
        guard medicalLine != line else { return }
        medicalLine = line
        guard var state = shownState else { return }
        state.medicalLine = line
        if var pending = pendingText { pending.medicalLine = line; pendingText = pending }
        submit(state, at: now())
    }

    /// At launch: an activity left by a stopped app shows nothing current.
    func endOrphans() {
        guard enabled else { return }
        enqueue { [weak self, sink] in await sink.endAll { self?.activityID } }
    }

    /// Lets tests wait until every queued request reached the sink.
    func settle() async {
        await chain?.value
    }

    /// Earlier than what is shown after the clock was set back. The same position gives the same date,
    /// but for the moment that passes between reading two clocks.
    private var needsRenewal: Bool {
        guard let latestStaleDate else { return false }
        return shownStaleDate.map { abs(latestStaleDate.timeIntervalSince($0)) > 0.1 } ?? true
    }

    /// Submits whatever is due now and schedules one wake for the next due item.
    private func reconcile(at time: Date) {
        flush?.cancel()
        flush = nil
        guard activityID != nil, let shown = shownState else { return }
        // A clock that was set back must not hold an update for as long as it went back.
        lastTextChange = min(lastTextChange, time)
        lastSubmit = min(lastSubmit, time)
        let textDue = pendingText.map { _ in lastTextChange.addingTimeInterval(minimumInterval) }
        let renewalDue = needsRenewal ? lastSubmit.addingTimeInterval(Self.renewalInterval) : nil
        if let pending = pendingText, let textDue, time >= textDue {
            pendingText = nil
            return submit(pending, at: time)
        }
        if let renewalDue, time >= renewalDue {
            return submit(shown, at: time, textChanged: false)
        }
        guard let due = [textDue, renewalDue].compactMap({ $0 }).min() else { return }
        let delay = max(due.timeIntervalSince(time), 0)
        flush = timers.schedule(after: .milliseconds(Int((delay * 1_000).rounded(.up)))) { [weak self] in
            guard let self else { return }
            self.flush = nil
            self.reconcile(at: self.now())
        }
    }

    private func submit(_ state: State, at time: Date, textChanged: Bool = true) {
        guard let id = activityID else { return }
        let staleDate = latestStaleDate
        shownState = state
        shownStaleDate = staleDate
        lastSubmit = time
        if textChanged { lastTextChange = time }
        updates += 1
        enqueue { [sink] in await sink.update(id, state: state, staleDate: staleDate) }
        if pendingText != nil { reconcile(at: time) }
    }

    private func enqueue(_ work: @escaping @MainActor () async -> Void) {
        let previous = chain
        chain = Task { @MainActor in
            await previous?.value
            await work()
        }
    }

    static func state(for snapshot: NavigationSnapshot, health: RideHealth,
                      approach: RouteApproach?, now: Date) -> RideActivityAttributes.ContentState {
        if snapshot.state == .arrived {
            return .init(symbol: "flag.checkered", headline: "Arrived", detail: "", arrival: nil, remaining: "", warning: false)
        }
        if health.items.contains(where: { $0.kind == .position }) {
            return .init(symbol: "exclamationmark.triangle", headline: "Guidance unavailable", detail: health.primary.message,
                         arrival: nil, remaining: "", warning: true)
        }
        guard health.directionEligible else {
            let headline = switch snapshot.state {
            case .rerouting: health.approaching ? "Ride to route" : "Rerouting…"
            case .noLocation: "No GPS"
            default: "Paused"
            }
            let detail = approach.map { "\(Format.distance($0.metres)) to the \($0.compass)" } ?? health.primary.message
            return .init(symbol: snapshot.state == .rerouting ? "arrow.triangle.branch" : "exclamationmark.triangle",
                         headline: headline, detail: detail, arrival: nil, remaining: "", warning: true)
        }
        let eta = snapshot.destinationETA ?? snapshot.remainingSeconds.map { now + TimeInterval($0) }
        let arrival = eta.map(minute)
        let remaining = [snapshot.remainingMetres.map { Format.distance(Double($0)) },
                         snapshot.remainingSeconds.map { Format.duration(Double($0)) }]
            .compactMap { $0 }.joined(separator: " · ")
        let step = snapshot.step
        return .init(symbol: TurnCard.symbol(for: step?.maneuver),
                     headline: step.map { Format.distance(Double($0.distanceMetres)) } ?? "Follow the route",
                     detail: step?.roadText ?? "", arrival: arrival, remaining: remaining, warning: false)
    }

    /// Arrival to the minute, so a moving ETA does not produce an update every second.
    static func minute(_ date: Date) -> Date {
        Date(timeIntervalSinceReferenceDate: (date.timeIntervalSinceReferenceDate / 60).rounded() * 60)
    }
}
