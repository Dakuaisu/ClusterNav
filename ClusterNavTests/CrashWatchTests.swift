import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class CrashWatchHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let motion = FakeCrashMotion()
    let notifications = FakeCrashNotifications()
    let alarm = FakeCrashAlarm()
    let defaults = UserDefaults(suiteName: "CrashWatchTests-\(UUID())")!
    var helps = 0
    var allGoods = 0
    var helpMembership = UUID()
    var allGoodMemberships: [UUID] = []
    var onHelp: (() -> Void)?
    lazy var watch = CrashWatch(clock: timers.clock, timers: timers, motion: motion, notifications: notifications,
                                alarm: alarm, defaults: defaults,
                                sendHelp: { [weak self] in
                                    guard let self else { return nil }
                                    let membership = helpMembership
                                    helps += 1
                                    onHelp?()
                                    return membership
                                }, sendAllGood: { [weak self] membership in
                                    self?.allGoods += 1
                                    self?.allGoodMemberships.append(membership)
                                })
}

@MainActor
struct CrashWatchTests {
    @Test func delayedTicksAnnounceOnceAndDoNotSendPerSecondCompanionUpdates() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        var changes = 0
        var alarmChanges: [Bool] = []
        h.watch.onAlarmChange = { alarmChanges.append($0) }
        h.watch.onChange = { changes += 1 }
        h.watch.possibleCrash()
        h.timers.clock.advance(by: .seconds(12))
        h.watch.catchUp()
        #expect(h.alarm.spoken.count == 2 && h.watch.incident?.remainingSeconds == 18)
        h.timers.advance(by: .seconds(18))
        #expect(changes <= 5 && h.alarm.stops == 1)
        #expect(alarmChanges == [true, false] && h.notifications.emergencies == h.notifications.posted)
        #expect(h.notifications.cleared.isEmpty && h.helps == 0)
    }

    @Test func altitudeAndTraceGapsAreLimitedToRecordingDuringARide() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        #expect(h.motion.onAltitude == nil)
        h.watch.trace.setEnabled(true)
        #expect(h.motion.onAltitude != nil)
        func sample() {
            let g = CrashVector(x: 0, y: 0, z: 1)
            h.motion.onSample?(CrashMotionSample(measuredAt: h.timers.clock.now, totalAccelerationG: g, gravityG: g, rotationRadians: g))
        }
        sample()
        h.watch.setRideActive(false)
        h.timers.advance(by: .seconds(900))
        h.watch.setRideActive(true)
        sample()
        let text = try #require(h.watch.trace.export())
        #expect(text.contains("maximum_gap_seconds=0.000"))
        h.watch.trace.setEnabled(false)
        #expect(h.motion.onAltitude == nil)
    }

    @Test func monitoringAndPermissionAreOffUntilExplicitlyEnabledAndRiding() {
        let h = CrashWatchHarness()
        h.watch.setRideActive(true)
        #expect(!h.watch.enabled && h.motion.starts == 0 && h.notifications.permissionRequests == 0)
        h.watch.setRideActive(false)
        h.watch.setEnabled(true)
        #expect(h.notifications.permissionRequests == 1 && h.motion.starts == 0)
        h.watch.setRideActive(true)
        #expect(h.motion.starts == 1)
        h.watch.setRideActive(false)
        #expect(h.motion.stops == 1)
    }

    @Test func rehearsalCanNeverPostNotifyOrSendHelpEvenAfterItsDeadline() throws {
        let h = CrashWatchHarness()
        #expect(h.watch.rehearse())
        let id = try #require(h.watch.incident?.id)
        #expect(h.watch.companionAlert == nil && h.notifications.posted.isEmpty)
        h.timers.advance(by: .seconds(30))
        #expect(h.watch.incident?.phase == .rehearsalFinished && h.helps == 0 && h.allGoods == 0)
        #expect(h.alarm.spoken.count > 1)
        #expect(h.notifications.posted.isEmpty && h.notifications.cleared.isEmpty && h.alarm.stops == 1)
        h.watch.okay(id)
        #expect(h.watch.incident == nil && h.helps == 0 && h.allGoods == 0)
    }

    @Test func countdownSpokenWarningsUseSparseMilestones() {
        let h = CrashWatchHarness()
        #expect(h.watch.rehearse())
        #expect(h.alarm.spoken.count == 1)
        h.timers.advance(by: .seconds(9))
        #expect(h.alarm.spoken.count == 1)
        h.timers.advance(by: .seconds(1))
        #expect(h.alarm.spoken.count == 2)
        h.timers.advance(by: .seconds(10))
        #expect(h.alarm.spoken.count == 3)
        h.timers.advance(by: .seconds(5))
        #expect(h.alarm.spoken.count == 4)
        h.timers.advance(by: .seconds(5))
        #expect(h.alarm.spoken.count == 4 && h.helps == 0)
    }

    @Test func rehearsalCannotSuppressDetectionOnAnActiveRide() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        #expect(!h.watch.rehearse())
        h.watch.possibleCrash()
        #expect(h.watch.incident?.rehearsal == false && h.notifications.posted.count == 1)
    }

    @Test func startingARideEndsAnExistingRehearsalWithoutSending() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        #expect(h.watch.rehearse())
        h.watch.setRideActive(true)
        #expect(h.watch.incident == nil && h.helps == 0 && h.notifications.posted.isEmpty)
        h.watch.possibleCrash()
        #expect(h.watch.incident?.rehearsal == false && h.notifications.posted.count == 1)
    }

    @Test func oldNotificationActionsCannotCancelANewerIncident() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.watch.possibleCrash()
        let old = try #require(h.watch.incident?.id)
        h.watch.okay(old)
        h.watch.possibleCrash()
        let current = try #require(h.watch.incident?.id)
        #expect(current != old)
        h.notifications.onOkay?(old)
        #expect(h.watch.incident?.id == current && h.watch.incident?.phase == .countdown)
        h.notifications.onFailure?(old)
        #expect(h.watch.notificationProblem == nil)
        h.notifications.onFailure?(current)
        #expect(h.watch.notificationProblem != nil)
        h.notifications.onOkay?(current)
        #expect(h.watch.incident == nil && h.helps == 0 && h.allGoods == 0)
    }

    @Test func theRiderAsksForGroupHelpOnceAndOkayAfterwardsSendsAllGoodOnce() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.watch.possibleCrash()
        let id = try #require(h.watch.incident?.id)
        #expect(h.watch.companionAlert?.id == id && h.notifications.posted == [id])
        h.timers.advance(by: .seconds(30))
        #expect(h.watch.incident?.phase == .emergency && h.helps == 0, "nothing is sent by itself")
        h.watch.requestHelp(id)
        h.watch.requestHelp(id)
        #expect(h.watch.incident?.helpRequested == true && h.helps == 1)
        h.watch.catchUp()
        #expect(h.helps == 1 && h.notifications.cleared.isEmpty)
        h.notifications.onOkay?(id)
        #expect(h.watch.incident?.helpRequested == true && h.allGoods == 0)
        #expect(h.watch.confirmingAllClear == id)
        h.watch.confirmingAllClear = nil
        h.watch.okay(id)
        #expect(h.watch.confirmingAllClear == id && h.allGoods == 0)
        h.watch.okay(id, confirmed: true)
        h.watch.okay(id, confirmed: true)
        #expect(h.allGoods == 1 && h.watch.incident == nil && h.notifications.cleared == [id])
    }

    @Test func acknowledgingBeforeTheDeadlineSendsNothing() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.watch.possibleCrash()
        let id = try #require(h.watch.incident?.id)
        h.timers.advance(by: .seconds(29))
        h.watch.okay(id)
        h.timers.advance(by: .seconds(5))
        #expect(h.helps == 0 && h.allGoods == 0 && h.watch.incident == nil && h.notifications.cleared == [id])
    }

    @Test func acknowledgingInsideHelpDispatchCannotResurrectTheIncident() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.watch.possibleCrash()
        let id = try #require(h.watch.incident?.id)
        h.onHelp = { h.watch.okay(id, confirmed: true) }
        h.timers.advance(by: .seconds(30))
        h.watch.requestHelp(id)
        #expect(h.watch.incident == nil && h.helps == 1 && h.allGoods == 1)
        h.timers.advance(by: .seconds(5))
        #expect(h.helps == 1 && h.allGoods == 1)
    }

    @Test func reentrantOkayKeepsTheMembershipThatRequestedHelp() throws {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.watch.possibleCrash()
        let id = try #require(h.watch.incident?.id)
        let original = h.helpMembership
        h.onHelp = { h.watch.okay(id, confirmed: true); h.helpMembership = UUID() }
        h.timers.advance(by: .seconds(30))
        h.watch.requestHelp(id)
        #expect(h.watch.incident == nil && h.allGoodMemberships == [original])
    }

    @Test func motionFailureStopsTheClientAndRecoveryRearmsIt() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.motion.onStatus?(.unavailable)
        #expect(!h.watch.monitoring && h.motion.stops == 1)
        h.motion.onStatus?(.authorized)
        #expect(h.watch.monitoring && h.motion.starts == 2)
        h.watch.setRideActive(false)
        #expect(!h.watch.monitoring && h.motion.stops == 2)
    }

    @Test func returningFromSettingsRechecksMotionAuthorization() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        h.watch.setRideActive(true)
        h.motion.status = .denied
        h.motion.onStatus?(.denied)
        #expect(!h.watch.monitoring)
        h.motion.status = .authorized
        h.watch.refreshMotionStatus()
        #expect(h.watch.monitoring && h.motion.starts == 2)
    }

    @Test func notificationSettingsCanChangeWithoutAnotherPermissionPrompt() {
        let h = CrashWatchHarness()
        h.watch.setEnabled(true)
        #expect(h.notifications.permissionRequests == 1 && h.watch.notificationsAllowed == true)
        h.notifications.allowed = false
        h.watch.refreshNotificationStatus()
        #expect(h.watch.notificationsAllowed == false && h.notifications.permissionRequests == 1)
        h.notifications.allowed = true
        h.watch.refreshNotificationStatus()
        #expect(h.watch.notificationsAllowed == true && h.notifications.permissionRequests == 1)
    }
}
