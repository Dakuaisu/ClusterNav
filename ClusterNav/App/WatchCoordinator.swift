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
final class NoWatchLink: WatchLink {
    let isReachable = false
    var onOkay: ((WatchOkay) -> Void)?
    func update(_ snapshot: WatchSnapshot) {}
    func send(_ event: WatchEvent) {}
}

@MainActor
final class WatchCoordinator {
    private let clock: RideClock
    private let crash: CrashWatch
    private let link: any WatchLink
    private let stream = UUID()
    private var revision: UInt64 = 0
    private var latest: WatchSnapshot?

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
        revision += 1
        let snapshot = WatchSnapshot(stream: stream, revision: revision, capturedAt: wall, scope: scope,
                                     symbol: symbol, distance: distance, guidanceExpiresAt: expiry, crash: incident,
                                     confirmedArrival: navigation?.state == .arrived ? true : nil)
        latest = snapshot
        link.update(snapshot)
    }

    private func send(_ events: [CompanionFeed.Event]) {
        guard link.isReachable, let latest else { return }
        for event in events {
            if case .newStep = event {
                link.sendSnapshot(latest)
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
