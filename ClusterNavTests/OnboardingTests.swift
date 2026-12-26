import CoreLocation
import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct OnboardingTests {
    @Test func aNewRiderSeesItOnceAndIsAskedAboutLocationAfterwards() {
        let h = RideHarness()
        h.model.locationAuthorization = { .notDetermined }
        var asked = 0
        h.model.askForLocation = { asked += 1 }
        #expect(h.model.needsOnboarding && asked == 0)
        h.model.finishOnboarding()
        #expect(!h.model.needsOnboarding && asked == 1)
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.locationAuthorization = { .notDetermined }
        #expect(!again.model.needsOnboarding)
    }

    @Test func someoneWhoAlreadyUsedTheAppDoesNot() {
        #expect(!RideHarness().model.needsOnboarding, "location was allowed before")
    }

    @Test func bluetoothWaitsForTheFirstScan() {
        let h = RideHarness()
        #expect(!h.model.bike.radioIsWaiting)
        let bike = BikeConnection(coordinator: .init(clock: h.clock), clock: h.clock, timers: h.timers, defaults: h.defaults,
                                  startRadio: true, waitsForRider: true)
        #expect(bike.radioIsWaiting && bike.state == .idle)
        bike.connectRemembered()
        #expect(bike.radioIsWaiting)
    }
}
