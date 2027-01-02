import CoreLocation
import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct AutoRideTests {
    let h = RideHarness(), location = FakeLocation()

    init() {
        h.model.autoRide.makeLocation = { [location] in location }
        h.model.locationAuthorization = { .authorizedAlways }
        h.model.locationAccuracyAuthorization = { .fullAccuracy }
        h.model.isInBackground = { true }
    }

    private func connect() { _ = h.attachBike(RecordingTransport()) }
    private func move(_ speed: Double, accuracy: Double = 5, times: Int = 3) {
        for _ in 0..<times {
            h.wait(1)
            location.deliver(h.office, accuracy: accuracy, speed: speed, clock: h.clock)
        }
    }
    private func ride(_ speed: Double) {
        h.spy.onFix?(AdmittedFix(sample: LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow, speed: speed),
                                 measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
    }

    @Test func disablingAutoRideClearsTheEndAction() {
        final class Notices: AutoRideNotices {
            var onEnd: (() -> Void)?
            var cleared = false
            func requestPermission() {}
            func rideStarted() {}
            func rideEnded() {}
            func clear() { cleared = true }
        }
        let notices = Notices()
        let auto = AutoRide(defaults: h.defaults, clock: h.clock, timers: h.timers, notices: notices)
        auto.setEnabled(true)
        auto.setEnabled(false)
        #expect(notices.cleared)
    }

    @Test func offUntilTurnedOn() {
        #expect(!h.model.autoRide.enabled)
        connect()
        #expect(!location.isRunning)
        h.model.autoRide.setEnabled(true)
        #expect(location.isRunning, "the bike is already connected")
        h.model.autoRide.setEnabled(false)
        #expect(!location.isRunning)
    }

    @Test func startsOnceTheConnectedBikeMoves() {
        h.model.autoRide.setEnabled(true)
        #expect(!location.isRunning)
        connect()
        #expect(location.isRunning && h.model.freeRide == nil, "the ignition alone is no ride")
        move(1.2, times: 10)
        move(9, accuracy: 200)
        move(9, times: 2)
        move(0, times: 1)
        #expect(h.model.freeRide == nil, "a jump of the GPS is no ride either")
        move(9)
        #expect(h.model.freeRide != nil && !location.isRunning && h.model.autoRide.isRunning)
    }

    /// With the phone locked iOS may refuse to begin positions, but lets an app go on with them.
    @Test func positionsNeverPauseWhenTheRideTakesOver() {
        h.model.autoRide.setEnabled(true)
        connect()
        var wasLooking = false
        h.spy.onRoam = { [location] in wasLooking = location.isRunning }
        move(9)
        #expect(wasLooking && !location.isRunning)
    }

    @Test func endsAfterTheBikeIsOffAndTheRiderHasStopped() {
        h.model.autoRide.setEnabled(true)
        connect()
        move(9)
        h.model.bike.disconnect()
        h.wait(100)
        ride(12)
        h.wait(100)
        #expect(h.model.freeRide != nil, "still riding after the link was lost")
        ride(1)
        h.wait(81)
        #expect(h.model.freeRide == nil && h.model.stage == .choosing)
    }

    @Test func aShortStopKeepsTheRide() {
        h.model.autoRide.setEnabled(true)
        connect()
        move(9)
        let id = h.model.freeRide?.id
        h.model.bike.disconnect()
        h.wait(120)
        connect()
        h.wait(600)
        #expect(id != nil && h.model.freeRide?.id == id)
    }

    @Test func aRideEndedByHandIsNotStartedAgainUntilTheNextTimeOut() {
        h.model.autoRide.setEnabled(true)
        connect()
        move(9)
        h.model.stopNavigation()
        #expect(h.model.freeRide == nil && !location.isRunning)
        h.model.foregroundSafetyCheck()
        h.model.bike.disconnect()
        h.wait(20)
        connect()
        #expect(!location.isRunning, "the link only dropped out")
        h.model.bike.disconnect()
        h.wait(200)
        connect()
        #expect(location.isRunning)
    }

    @Test func aRideStartedByHandIsLeftAlone() {
        h.model.autoRide.setEnabled(true)
        h.model.startFreeRide()
        connect()
        h.model.bike.disconnect()
        h.wait(1_000)
        #expect(h.model.freeRide != nil)
    }

    @Test func connectingDuringNavigationCannotArmTheNextRide() {
        h.model.autoRide.setEnabled(true)
        h.startRide()
        connect()
        #expect(!location.isRunning)
        h.model.stopNavigation()
        h.model.foregroundSafetyCheck()
        move(9)
        #expect(h.model.freeRide == nil && !location.isRunning)
    }

    @Test func lookingUpAPlaceOnlyPausesTheWait() {
        h.model.autoRide.setEnabled(true)
        connect()
        h.model.propose(h.office, label: "Office")
        move(1, times: 1)
        #expect(!location.isRunning)
        h.model.cancelDestination()
        #expect(location.isRunning, "the rider only looked")
        move(9)
        #expect(h.model.freeRide != nil)
    }

    @Test func approximateLocationDoesNotRunTheMovementCheck() {
        h.model.locationAccuracyAuthorization = { .reducedAccuracy }
        h.model.autoRide.setEnabled(true)
        connect()
        #expect(!location.isRunning)
    }

    @Test func losingPrecisionStopsTheMovementCheck() {
        h.model.autoRide.setEnabled(true)
        connect()
        h.model.locationAccuracyAuthorization = { .reducedAccuracy }
        h.model.foregroundSafetyCheck()
        #expect(!location.isRunning)
    }

    @Test func aPlannedRideGoesFirst() {
        h.model.autoRide.setEnabled(true)
        connect()
        h.model.propose(h.office, label: "Office")
        move(9)
        #expect(h.model.freeRide == nil)
        h.model.cancelDestination()
        h.startRide()
        #expect(h.model.isRiding && !location.isRunning)
    }

    @Test func stopsLookingWhenNobodySetsOff() {
        h.model.autoRide.setEnabled(true)
        connect()
        h.wait(601)
        #expect(!location.isRunning && !h.model.autoRide.isWaiting)
        h.model.foregroundSafetyCheck()
        #expect(!location.isRunning)
    }

    @Test func withoutAlwaysItWaitsForTheAppToBeOpened() {
        h.model.locationAuthorization = { .authorizedWhenInUse }
        h.model.autoRide.setEnabled(true)
        connect()
        #expect(!location.isRunning)
        h.model.isInBackground = { false }
        h.model.foregroundSafetyCheck()
        #expect(location.isRunning)
    }

    @Test func aGroupIsNotLeftByItself() {
        h.model.autoRide.setEnabled(true)
        connect()
        move(9)
        h.model.group.name = "Asha"
        h.model.startGroup()
        #expect(h.model.group.isActive)
        h.model.bike.disconnect()
        h.wait(400)
        #expect(h.model.freeRide != nil && h.model.group.isActive)
    }
}
