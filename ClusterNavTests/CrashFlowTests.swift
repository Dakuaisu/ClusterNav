import Foundation
import Observation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class CrashFlowHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let motion = FakeCrashMotion()
    let notifications = FakeCrashNotifications()
    let alarm = FakeCrashAlarm()
    let activity = FakeActivitySink()
    let relay = FakeRelay()
    let spy = SpyProvider()
    let defaults = UserDefaults(suiteName: "CrashFlowTests-\(UUID())")!
    let destination = Coordinate(latitude: 12.9716, longitude: 77.5946)!
    lazy var transport = FakeGroupTransport(relay: relay)
    lazy var model: AppModel = {
        var dependencies = AppDependencies.virtual(timers, activities: activity, groupTransport: transport)
        dependencies.crashMotion = motion
        dependencies.crashNotifications = notifications
        dependencies.crashAlarm = alarm
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                              liveNavigationAuthorized: false, provenStatusProfile: nil,
                                                              groupRelayHost: "relay.test"), defaults: defaults,
                             provider: spy, dependencies: dependencies)
        model.locationAuthorization = { .authorizedWhenInUse }
        return model
    }()

    func startRide() {
        model.propose(destination, label: "Office")
        model.confirmDestination(label: "Office", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
    }

    func fix(speed: Double) {
        let sample = LocationSample(coordinate: destination, horizontalAccuracy: 5, timestamp: timers.clock.wallNow, speed: speed)
        let fix = AdmittedFix(sample: sample, measuredAt: timers.clock.now, expiresAt: timers.clock.now + .seconds(5))
        spy.lastFix = fix
        spy.onFix?(fix)
    }

    func replayCrash() {
        for index in 0...100 {
            if index > 0 { timers.advance(by: .milliseconds(100)) }
            if index.isMultiple(of: 10) { fix(speed: index <= 10 ? 9 : 0) }
            let total = CrashVector(x: 0, y: 0, z: index == 10 ? -5 : -1)
            let sample = CrashMotionSample(measuredAt: timers.clock.now, totalAccelerationG: total,
                                           gravityG: .init(x: 0, y: 0, z: -1), rotationRadians: .init(x: 0, y: 0, z: 0.05))
            motion.onSample?(sample)
            if model.crashWatch.incident != nil { break }
        }
    }
}

@MainActor
private final class ReentryOnce {
    var didRun = false
}

@MainActor
struct CrashFlowTests {
    @Test func emergencyDraftIncludesOnlyCurrentAccurateCoordinates() throws {
        let clock = ManualClock(), point = try #require(Coordinate(latitude: 12.5, longitude: -3))
        let sample = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: clock.wallNow)
        var fix = AdmittedFix(sample: sample, measuredAt: clock.now, expiresAt: clock.now + .seconds(5))
        let plain = CrashMessageComposer.draft(fix: nil, now: clock.now)
        #expect(CrashMessageComposer.draft(fix: fix, now: clock.now).contains("12.500000,-3.000000"))
        #expect(CrashMessageComposer.draft(fix: fix, now: fix.expiresAt) == plain)
        fix.sample.horizontalAccuracy = 51
        #expect(CrashMessageComposer.draft(fix: fix, now: clock.now) == plain)
    }

    @Test func syntheticCrashUsesInjectedServicesAndReachesTheCompanionFeed() throws {
        let h = CrashFlowHarness()
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        #expect(h.motion.starts == 1 && h.notifications.permissionRequests == 1)
        h.replayCrash()
        let incident = try #require(h.model.crashWatch.incident)
        #expect(!incident.rehearsal && h.notifications.posted == [incident.id])
        #expect(h.model.companion.state.crash?.id == incident.id)
        h.timers.advance(by: .seconds(1))
        #expect(h.model.companion.state.crash?.text.contains("Are you OK?") == true)
        #expect(h.model.crashWatch.incident?.remainingSeconds == 29)
        h.model.crashWatch.okay(incident.id)
        #expect(h.model.companion.state.crash == nil && h.notifications.cleared == [incident.id])
        h.model.stopNavigation()
        #expect(h.motion.stops == 1)
    }

    @Test func freeRideCrashReachesTheFeedWithoutANavigationSession() throws {
        let h = CrashFlowHarness()
        h.model.crashWatch.setEnabled(true)
        h.model.startFreeRide()
        #expect(h.motion.starts == 1)
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident)
        #expect(h.model.companion.state.crash?.id == incident.id)
        h.model.crashWatch.okay(incident.id)
        h.model.stopNavigation()
        #expect(h.motion.stops == 1 && h.model.companion.state.crash == nil)
    }

    @Test func simulationDoesNotArmMotionAndArrivalStopsLiveMonitoring() throws {
        let h = CrashFlowHarness()
        h.model.crashWatch.setEnabled(true)
        h.model.setSimulationMode(true)
        h.startRide()
        #expect(h.model.isRiding && h.motion.starts == 0)
        h.model.stopNavigation()
        h.model.setSimulationMode(false)
        h.startRide()
        #expect(h.model.isRiding && h.motion.starts == 1)
        let session = try #require(h.spy.requests.last?.session)
        h.fix(speed: 0)
        h.spy.onSnapshot?(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: h.timers.clock.now,
                                             state: .arrived, remainingMetres: 0, measurementAt: h.timers.clock.now))
        #expect(h.motion.stops == 1 && !h.model.crashWatch.monitoring)
    }

    @Test func rehearsalInAnActiveFakeGroupNeverPostsOrRequestsHelp() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let friend = RideHarness(relay: h.relay)
        friend.model.group.name = "Ravi"
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        friend.model.group.dismissBanner()
        #expect(h.model.crashWatch.rehearse())
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.phase == .rehearsalFinished)
        #expect(h.notifications.posted.isEmpty && h.model.companion.state.crash == nil)
        #expect(friend.model.group.banner?.urgent != true)
    }

    @Test func timeoutAndOkayUseOnlyTheInjectedInMemoryGroup() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let friend = RideHarness(relay: h.relay)
        friend.model.group.name = "Ravi"
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident.id)
        #expect(h.model.crashWatch.incident?.helpRequested == true)
        #expect(friend.model.group.banner?.text == "Asha: needs help")
        h.model.crashWatch.okay(incident.id, confirmed: true)
        #expect(friend.model.group.banner?.text == "Asha: all good")
    }

    @Test func offlineGroupHelpIsQueuedByTheExistingFakeTransport() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        h.transport.reachable = false
        h.transport.drop()
        h.transport.onClose?(nil)
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident.id)
        #expect(h.model.crashWatch.incident?.helpRequested == true)
        #expect(h.model.group.banner?.text.contains("Waiting for signal") == true)
        h.model.crashWatch.okay(incident.id, confirmed: true)
    }

    @Test func okayAfterChangingGroupsNeverSendsAllGoodToTheNewGroup() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let original = RideHarness(relay: h.relay)
        original.model.group.name = "Ravi"
        original.model.joinGroup(try #require(h.model.group.membership?.invite))
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        #expect(original.model.group.banner?.text == "Asha: needs help")

        h.model.group.leave()
        h.model.startGroup()
        let replacement = RideHarness(relay: h.relay)
        replacement.model.group.name = "Mira"
        replacement.model.joinGroup(try #require(h.model.group.membership?.invite))
        replacement.model.group.dismissBanner()
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(replacement.model.group.banner?.text != "Asha: all good")
        #expect(h.model.group.banner?.text != "Sent: all good")
    }

    @Test func offlineCrashHelpReachesTheFakeGroupAfterReconnect() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let friend = RideHarness(relay: h.relay)
        friend.model.group.name = "Ravi"
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        friend.model.group.dismissBanner()
        h.transport.reachable = false
        h.transport.drop()
        h.transport.onClose?(nil)
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        #expect(h.model.group.noteIsWaiting && friend.model.group.banner?.urgent != true)

        h.transport.reachable = true
        h.model.group.networkChanged(online: true)
        #expect(!h.model.group.noteIsWaiting && friend.model.group.banner?.text == "Asha: needs help")
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(friend.model.group.banner?.text == "Asha: all good")
    }

    @Test func okayAfterRejoiningTheOriginalMembershipStillUsesThatMembership() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let original = try #require(h.model.group.membership?.rider)
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        h.model.group.leave()
        h.model.group.rejoin()
        #expect(h.model.group.membership?.rider == original)
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(h.model.group.banner?.text == "Sent: all good")
    }

    @Test func changingGroupsDuringAllGoodCannotSendToTheReplacement() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let original = try #require(h.model.group.membership?.rider)
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        let replacement = RideHarness(relay: h.relay)
        replacement.model.group.name = "Mira"
        let once = ReentryOnce()
        withObservationTracking {
            _ = h.model.group.banner
        } onChange: {
            MainActor.assumeIsolated {
                guard !once.didRun else { return }
                once.didRun = true
                h.model.group.leave()
                h.model.startGroup()
                if let invite = h.model.group.membership?.invite { replacement.model.joinGroup(invite) }
                replacement.model.group.dismissBanner()
            }
        }
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(once.didRun && h.model.group.membership?.rider != original)
        #expect(replacement.model.group.banner?.text != "Asha: all good")
        #expect(h.model.group.banner?.text != "Sending: all good")
    }

    @Test func changingGroupsDuringQueueingDoesNotLeaveANewGroupWaiting() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let original = try #require(h.model.group.membership?.rider)
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        #expect(!h.model.group.noteIsWaiting)
        let replacement = RideHarness(relay: h.relay)
        replacement.model.group.name = "Mira"
        let once = ReentryOnce()
        withObservationTracking {
            _ = h.model.group.noteIsWaiting
        } onChange: {
            MainActor.assumeIsolated {
                guard !once.didRun else { return }
                once.didRun = true
                h.model.group.leave()
                h.model.startGroup()
                if let invite = h.model.group.membership?.invite { replacement.model.joinGroup(invite) }
                replacement.model.group.dismissBanner()
            }
        }
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(once.didRun && h.model.group.membership?.rider != original)
        #expect(!h.model.group.noteIsWaiting && replacement.model.group.banner?.text != "Asha: all good")
    }

    @Test func reentrantReplacementKeepsItsOwnOfflineNote() throws {
        let h = CrashFlowHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident?.id)
        h.timers.advance(by: .seconds(30))
        #expect(h.model.crashWatch.incident?.helpRequested == false)
        h.model.crashWatch.requestHelp(incident)
        let replacement = RideHarness(relay: h.relay)
        replacement.model.group.name = "Mira"
        let once = ReentryOnce()
        withObservationTracking {
            _ = h.model.group.noteIsWaiting
        } onChange: {
            MainActor.assumeIsolated {
                guard !once.didRun else { return }
                once.didRun = true
                h.model.group.leave()
                h.model.startGroup()
                if let invite = h.model.group.membership?.invite { replacement.model.joinGroup(invite) }
                replacement.model.group.dismissBanner()
                h.transport.reachable = false
                h.transport.drop()
                h.transport.onClose?(nil)
                h.model.group.say(.fuel)
            }
        }
        h.model.crashWatch.okay(incident, confirmed: true)
        #expect(once.didRun && h.model.group.noteIsWaiting)
        h.transport.reachable = true
        h.model.group.networkChanged(online: true)
        #expect(!h.model.group.noteIsWaiting && replacement.model.group.banner?.text == "Asha: stopping for fuel")
    }

    @Test func medicalLineIsPublishedOnlyForAnOptedInRealIncident() async throws {
        let h = CrashFlowHarness()
        #expect(h.model.crashEmergency.save(.init(emergencyNumber: "112", contactNumber: "", medicalLine: "Allergy",
                                                   showMedicalOnLockScreen: true)))
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.fix(speed: 9)
        await h.model.liveActivity.settle()
        #expect(h.activity.updatedStates.last?.medicalLine == nil)
        h.model.crashWatch.possibleCrash()
        let id = try #require(h.model.crashWatch.incident?.id)
        await h.model.liveActivity.settle()
        #expect(h.activity.updatedStates.last?.medicalLine == "Allergy")
        h.model.crashWatch.okay(id)
        await h.model.liveActivity.settle()
        #expect(h.activity.updatedStates.last?.medicalLine == nil)
    }
}
