import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class WatchAppHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let link = FakeWatchLink()
    let motion = FakeCrashMotion()
    let notifications = FakeCrashNotifications()
    let alarm = FakeCrashAlarm()
    let spy = SpyProvider()
    let destination = Coordinate(latitude: 12.9716, longitude: 77.5946)!
    let defaults = UserDefaults(suiteName: "WatchAppFlowTests-\(UUID())")!
    lazy var model: AppModel = {
        var dependencies = AppDependencies.virtual(timers)
        dependencies.watchLink = link
        dependencies.crashMotion = motion
        dependencies.crashNotifications = notifications
        dependencies.crashAlarm = alarm
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                              liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: spy, dependencies: dependencies)
        model.locationAuthorization = { .authorizedWhenInUse }
        return model
    }()

    func startRide() {
        model.propose(destination, label: "Office")
        model.confirmDestination(label: "Office", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
    }
}

@MainActor
struct WatchAppFlowTests {
    @Test func endingGuidanceDoesNotEndAnEmergency() throws {
        let h = WatchAppHarness()
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        h.timers.advance(by: .seconds(30))
        let incident = try #require(h.model.crashWatch.incident)
        h.model.stopNavigation()
        #expect(h.link.snapshots.last?.crash?.id == incident.id)
        h.link.onOkay?(WatchOkay(incident: incident.id, sentAt: h.timers.clock.wallNow))
        #expect(h.model.crashWatch.incident == nil && h.link.snapshots.last?.crash == nil)
    }

    @Test func rideTransitionsReachTheInjectedLinkAndStopClearsIt() throws {
        let h = WatchAppHarness()
        h.startRide()
        let session = try #require(h.spy.requests.last?.session)
        let now = h.timers.clock.now
        h.spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: h.destination, horizontalAccuracy: 5,
                                                           timestamp: h.timers.clock.wallNow),
                                    measuredAt: now, expiresAt: now + .seconds(5))
        h.spy.onSnapshot?(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: now,
                                             state: .active, step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 800,
                                                                                sequence: 1), measurementAt: now))
        #expect(h.link.snapshots.last?.scope?.session == session.raw)
        #expect(h.link.immediateSnapshots.last?.symbol == TurnCard.symbol(for: .turnLeft))
        #expect(h.link.events.isEmpty)
        for distance in [300, 290] {
            h.timers.advance(by: .seconds(1))
            let at = h.timers.clock.now
            let step = GuidanceStep(maneuver: .turnLeft, distanceMetres: distance, sequence: 1)
            h.spy.onSnapshot?(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: at,
                                                 state: .active, step: step, measurementAt: at))
            #expect(h.link.events.filter { $0.cue == .left }.count == 1)
        }
        h.model.stopNavigation()
        #expect(h.link.snapshots.last?.scope == nil && h.link.events.last?.cue == .stopped)
    }

    @Test func watchOkayOnlyDismissesTheMatchingRealAppIncident() throws {
        let h = WatchAppHarness()
        h.model.crashWatch.setEnabled(true)
        h.model.crashWatch.setRideActive(true)
        h.model.crashWatch.possibleCrash()
        let old = try #require(h.model.crashWatch.incident?.id)
        h.model.crashWatch.okay(old)
        h.model.crashWatch.possibleCrash()
        let current = try #require(h.model.crashWatch.incident?.id)
        #expect(h.link.snapshots.last?.crash?.id == current)
        h.link.onOkay?(WatchOkay(incident: old, sentAt: h.timers.clock.wallNow))
        #expect(h.model.crashWatch.incident?.id == current)
        h.link.onOkay?(WatchOkay(incident: current, sentAt: h.timers.clock.wallNow))
        #expect(h.model.crashWatch.incident == nil && h.link.snapshots.last?.crash == nil)
    }
}
