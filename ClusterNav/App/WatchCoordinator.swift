import Foundation
import RideCore

@MainActor
protocol WatchLink: AnyObject {
    var isReachable: Bool { get }
    var onOkay: ((WatchOkay) -> Void)? { get set }
    func update(_ snapshot: WatchSnapshot)
    func sendSnapshot(_ snapshot: WatchSnapshot)
    func send(_ event: WatchEvent)
}

extension WatchLink {
    func sendSnapshot(_ snapshot: WatchSnapshot) {}
}

@MainActor
final class WatchCoordinator {
    private let clock: RideClock
    private let crash: CrashWatch
    private let link: any WatchLink
    private let stream = UUID()
    private var revision: UInt64 = 0
    private var latest: WatchSnapshot?
    private var lastMeasurement: MonotonicInstant?
    private var lastContext: MonotonicInstant?
    private var lastImmediate: MonotonicInstant?
    private var immediateRevision: UInt64?

    init(companion: CompanionCoordinator, clock: RideClock, crash: CrashWatch, link: any WatchLink) {
        self.clock = clock
        self.crash = crash
        self.link = link
        _ = companion.observeState { [weak self] in self?.publish($0) }
        _ = companion.observeEvents { [weak self] in self?.send($0) }
        link.onOkay = { [weak self] in self?.acknowledge($0) }
        publish(companion.state)
    }

    private func publish(_ state: CompanionFeed.State) {
        let now = clock.now
        let wall = clock.wallNow
        let scope = state.session.map { WatchScope(session: $0.raw, generation: state.generation?.value ?? 0) }
        let navigation = state.navigation
        let expiry = navigation?.measurementAt.map {
            wall.addingTimeInterval(max(0, ($0 + RideHealthEvaluator.maxMeasurementAge).duration(since: now).seconds))
        }
        let symbol = navigation?.state == .arrived ? TurnCard.symbol(for: .arrival)
            : navigation?.step.map { TurnCard.symbol(for: $0.maneuver) }
        let distance = navigation?.state == .arrived ? "Arrived"
            : navigation?.step.map { Format.distance(Double($0.distanceMetres)) }
        let incident = crash.incident.flatMap { incident -> WatchCrash? in
            guard !incident.rehearsal, state.crash?.id == incident.id else { return nil }
            let deadline = incident.phase == .countdown
                ? wall.addingTimeInterval(max(0, incident.deadline.duration(since: now).seconds)) : nil
            return WatchCrash(id: incident.id, deadline: deadline)
        }
        let transition = latest == nil || latest?.scope != scope || latest?.symbol != symbol
            || latest?.crash?.id != incident?.id || (latest?.crash?.deadline == nil) != (incident?.deadline == nil)
            || (lastMeasurement == nil) != (navigation?.measurementAt == nil)
        guard transition || lastMeasurement != navigation?.measurementAt || latest?.distance != distance else { return }
        lastMeasurement = navigation?.measurementAt
        revision += 1
        let snapshot = WatchSnapshot(stream: stream, revision: revision, capturedAt: wall, scope: scope,
                                     symbol: symbol, distance: distance, guidanceExpiresAt: expiry, crash: incident,
                                     confirmedArrival: navigation?.state == .arrived ? true : nil)
        let clearing = latest?.crash != nil && incident == nil || latest?.symbol != nil && symbol == nil
        latest = snapshot
        if transition || lastContext.map({ now.duration(since: $0) >= .seconds(1) }) ?? true {
            lastContext = now
            link.update(snapshot)
        }
        let refreshDue = lastImmediate.map { now.duration(since: $0) >= .seconds(4) } ?? true
        if link.isReachable, clearing || (snapshot.guidanceIsFresh(at: wall) && refreshDue) { sendSnapshot(snapshot) }
    }

    private func sendSnapshot(_ snapshot: WatchSnapshot) {
        guard immediateRevision != snapshot.revision else { return }
        immediateRevision = snapshot.revision
        lastImmediate = clock.now
        link.sendSnapshot(snapshot)
    }

    private func send(_ events: [CompanionFeed.Event]) {
        guard link.isReachable, let latest else { return }
        lastImmediate = clock.now
        for event in events {
            if case .newStep = event {
                sendSnapshot(latest)
            } else if let cue = Self.cue(for: event) {
                link.send(WatchEvent(id: UUID(), sentAt: clock.wallNow, snapshot: latest, cue: cue))
            }
        }
    }

    private func acknowledge(_ okay: WatchOkay) {
        guard okay.isFresh(at: clock.wallNow), let incident = crash.incident,
              !incident.rehearsal, incident.id == okay.incident else { return }
        crash.okay(okay.incident)
    }

    private static func cue(for event: CompanionFeed.Event) -> WatchCue? {
        switch event {
        case .newStep: nil
        case .approach(let step):
            switch step.maneuver {
            case .turnLeft, .sharpLeft, .slightLeft, .keepLeft, .forkLeft, .rampLeft, .uTurnLeft: .left
            case .turnRight, .sharpRight, .slightRight, .keepRight, .forkRight, .rampRight, .uTurnRight: .right
            case .arrival: .maneuver
            case .straight, .merge, .roundaboutClockwise, .roundaboutCounterClockwise, .ferry, .ferryTrain, .unsupported: .maneuver
            }
        case .sharpBend: .sharpBend
        case .groupSOS: .groupSOS
        case .weather: .weather
        case .crash: .crash
        case .distanceMilestone: .distance
        case .arrival: .arrival
        case .stopped: .stopped
        }
    }
}
