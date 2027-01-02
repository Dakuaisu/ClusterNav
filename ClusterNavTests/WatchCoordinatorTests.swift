import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
final class FakeWatchLink: WatchLink {
    var isReachable = true
    var onOkay: ((WatchOkay) -> Void)?
    var snapshots: [WatchSnapshot] = []
    var immediateSnapshots: [WatchSnapshot] = []
    var events: [WatchEvent] = []
    func update(_ snapshot: WatchSnapshot) { snapshots.append(snapshot) }
    func sendSnapshot(_ snapshot: WatchSnapshot) { immediateSnapshots.append(snapshot) }
    func send(_ event: WatchEvent) { events.append(event) }
}

@MainActor
private final class WatchHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let companion = CompanionCoordinator()
    let link = FakeWatchLink()
    let motion = FakeCrashMotion()
    let notifications = FakeCrashNotifications()
    let alarm = FakeCrashAlarm()
    let defaults = UserDefaults(suiteName: "WatchCoordinatorTests-\(UUID())")!
    let session = SessionID()
    lazy var crash = CrashWatch(clock: timers.clock, timers: timers, motion: motion, notifications: notifications,
                                alarm: alarm, defaults: defaults, sendHelp: { nil }, sendAllGood: { _ in })
    lazy var watch = WatchCoordinator(companion: companion, clock: timers.clock, crash: crash, link: link)

    func emit(_ maneuver: Maneuver, sequence: Int, distance: Int = 800) {
        let now = timers.clock.now
        let step = GuidanceStep(maneuver: maneuver, distanceMetres: distance, sequence: sequence)
        let snapshot = NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: now,
                                          state: .active, step: step, measurementAt: now)
        companion.update(session: session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                         eligible: true, bend: nil, calls: [], weather: [])
    }
}

@MainActor
struct WatchCoordinatorTests {
    @Test func unchangedFreeRidesAndRepeatedMeasurementsDoNotFloodTheWatch() {
        let h = WatchHarness()
        _ = h.watch
        for _ in 0..<5 {
            h.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: nil, at: h.timers.clock.now,
                               eligible: false, bend: nil, calls: [], weather: [])
            h.timers.advance(by: .seconds(1))
        }
        #expect(h.link.snapshots.count == 2)
        for distance in 790...795 {
            h.emit(.turnLeft, sequence: 1, distance: distance)
            h.timers.advance(by: .milliseconds(100))
        }
        #expect(h.link.snapshots.count == 3)
        h.companion.end()
        #expect(h.link.snapshots.last?.scope == nil)
    }

    @Test func reachableWatchReceivesFreshGuidanceEvenIfContextIsDelayed() {
        let h = WatchHarness()
        _ = h.watch
        for _ in 0..<7 {
            h.emit(.turnLeft, sequence: 1)
            h.timers.advance(by: .seconds(1))
        }
        #expect(h.link.immediateSnapshots.last?.guidanceIsFresh(at: h.timers.clock.wallNow) == true)
        #expect(h.link.events.isEmpty)
    }

    @Test func contextsUpdateButOnlyReachableTransitionsAreSent() {
        let h = WatchHarness()
        _ = h.watch
        h.link.isReachable = false
        h.emit(.turnLeft, sequence: 1)
        #expect(h.link.events.isEmpty)
        #expect(h.link.snapshots.last?.scope?.session == h.session.raw)
        #expect(h.link.snapshots.last?.symbol == TurnCard.symbol(for: .turnLeft))
        h.link.isReachable = true
        h.timers.advance(by: .seconds(1))
        h.emit(.turnLeft, sequence: 1)
        #expect(h.link.events.isEmpty)
        h.timers.advance(by: .seconds(1))
        h.emit(.turnRight, sequence: 2)
        #expect(h.link.events.isEmpty)
        #expect(h.link.immediateSnapshots.last?.symbol == TurnCard.symbol(for: .turnRight))
        h.timers.advance(by: .seconds(1))
        h.emit(.turnRight, sequence: 2, distance: 300)
        #expect(h.link.events.map(\.cue) == [.right])
        #expect(h.link.events.last?.snapshot == h.link.snapshots.last)
        h.companion.end()
        #expect(h.link.events.last?.cue == .stopped && h.link.snapshots.last?.scope == nil)
    }

    @Test func okayMustBeFreshAndMatchTheCurrentRealIncident() throws {
        let h = WatchHarness()
        _ = h.watch
        h.crash.setEnabled(true)
        h.crash.setRideActive(true)
        h.crash.possibleCrash()
        let old = try #require(h.crash.incident?.id)
        h.crash.okay(old)
        h.crash.possibleCrash()
        let current = try #require(h.crash.incident?.id)
        let now = h.timers.clock.wallNow
        h.link.onOkay?(WatchOkay(incident: old, sentAt: now))
        h.link.onOkay?(WatchOkay(incident: current, sentAt: now.addingTimeInterval(-5.001)))
        h.link.onOkay?(WatchOkay(incident: current, sentAt: now.addingTimeInterval(1.001)))
        #expect(h.crash.incident?.id == current)
        h.link.onOkay?(WatchOkay(incident: current, sentAt: now))
        #expect(h.crash.incident == nil)
    }

    @Test func aWatchActionCannotAcknowledgeARehearsal() throws {
        let h = WatchHarness()
        _ = h.watch
        #expect(h.crash.rehearse())
        let id = try #require(h.crash.incident?.id)
        h.link.onOkay?(WatchOkay(incident: id, sentAt: h.timers.clock.wallNow))
        #expect(h.crash.incident?.id == id)
        #expect(h.link.snapshots.last?.crash == nil)
    }

    @Test func destinationStepAndApproachAreNotArrivalSuccess() {
        let h = WatchHarness()
        _ = h.watch
        h.emit(.arrival, sequence: 1)
        #expect(h.link.events.isEmpty)
        h.timers.advance(by: .seconds(1))
        h.emit(.arrival, sequence: 1, distance: 200)
        #expect(h.link.events.map(\.cue) == [.maneuver])
        #expect(!h.link.events.contains { $0.cue == .arrival })
        #expect(h.link.snapshots.last?.confirmedArrival == nil)
        #expect(h.link.snapshots.last?.directionAccessibilityLabel == "Approaching destination")

        h.timers.advance(by: .seconds(1))
        let now = h.timers.clock.now
        let arrived = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: now,
                                         state: .arrived, measurementAt: now)
        h.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: arrived, at: now,
                           eligible: true, bend: nil, calls: [], weather: [])
        #expect(h.link.events.last?.cue == .arrival)
        #expect(h.link.snapshots.last?.confirmedArrival == true)
        #expect(h.link.snapshots.last?.directionAccessibilityLabel == "Arrived")
    }

    @Test func newStepsSendSilentImmediateSnapshotsAndApproachOncePerTurn() {
        let h = WatchHarness()
        _ = h.watch
        h.emit(.turnLeft, sequence: 1, distance: 301)
        #expect(h.link.events.isEmpty)
        #expect(h.link.snapshots.last?.distance == Format.distance(301))
        #expect(h.link.immediateSnapshots.count == 1)
        if let first = h.link.immediateSnapshots.last {
            #expect(first == h.link.snapshots.last && first.symbol == TurnCard.symbol(for: .turnLeft))
            var inbox = WatchInbox()
            #expect(inbox.receive(.snapshot(first), at: h.timers.clock.wallNow) == nil)
            #expect(inbox.snapshot == first)
        }

        h.timers.advance(by: .seconds(1))
        h.emit(.turnLeft, sequence: 1, distance: 300)
        #expect(h.link.events.map(\.cue) == [.left])
        for distance in [299, 350, 300] {
            h.timers.advance(by: .seconds(1))
            h.emit(.turnLeft, sequence: 1, distance: distance)
        }
        #expect(h.link.events.map(\.cue) == [.left])

        h.timers.advance(by: .seconds(1))
        h.emit(.turnLeft, sequence: 2, distance: 650)
        #expect(h.link.immediateSnapshots.count == 2 && h.link.immediateSnapshots.last?.distance == Format.distance(650))
        #expect(h.link.events.map(\.cue) == [.left])
        h.timers.advance(by: .seconds(1))
        h.emit(.turnLeft, sequence: 2, distance: 301)
        #expect(h.link.events.map(\.cue) == [.left])
        h.timers.advance(by: .seconds(1))
        h.emit(.turnLeft, sequence: 2, distance: 300)
        #expect(h.link.events.map(\.cue) == [.left, .left])
    }

    @Test func simultaneousNewStepAndApproachSendOneCueWithAnImmediateSnapshot() {
        let h = WatchHarness()
        _ = h.watch
        h.emit(.turnRight, sequence: 1, distance: 300)
        #expect(h.link.immediateSnapshots.count == 1)
        #expect(h.link.events.map(\.cue) == [.right])
        if let snapshot = h.link.immediateSnapshots.first, let event = h.link.events.first {
            #expect(event.snapshot == snapshot && snapshot == h.link.snapshots.last)
            var inbox = WatchInbox()
            #expect(inbox.receive(.snapshot(snapshot), at: h.timers.clock.wallNow) == nil)
            #expect(inbox.snapshot == snapshot)
            #expect(inbox.receive(.event(event), at: h.timers.clock.wallNow) == .right)
        }
    }

    @Test func currentCrashEventReachesTheDistinctWatchHapticPlan() throws {
        let h = WatchHarness()
        _ = h.watch
        h.crash.setEnabled(true)
        h.crash.setRideActive(true)
        h.crash.possibleCrash()
        let incident = try #require(h.crash.incident)
        let now = h.timers.clock.now
        let navigation = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: now,
                                            state: .active, measurementAt: now)
        let alert = CompanionCrashAlert(id: incident.id, text: "Possible crash")
        h.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: navigation, at: now,
                           eligible: true, bend: nil, calls: [], weather: [], crash: alert)
        let event = try #require(h.link.events.first { $0.cue == .crash })
        #expect(event.snapshot.crash?.id == incident.id)
        var inbox = WatchInbox()
        let cue = inbox.receive(.event(event), at: h.timers.clock.wallNow)
        #expect(cue == .crash)
        #expect(cue?.haptic(navigationActive: true)?.pulses == [
            .init(haptic: .failure, delay: .zero), .init(haptic: .failure, delay: .seconds(1))
        ])
        #expect(cue?.haptic(navigationActive: false) == nil)
    }
}
