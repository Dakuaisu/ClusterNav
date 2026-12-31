import CoreLocation
import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct OnboardingTests {
    @Test func aNewRiderSeesItOnceWithoutARequestForLocation() {
        let h = RideHarness()
        h.model.locationAuthorization = { .notDetermined }
        var asked = 0
        h.model.askForLocation = { asked += 1 }
        #expect(h.model.needsOnboarding && asked == 0)
        h.model.finishOnboarding()
        #expect(!h.model.needsOnboarding && asked == 0)
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.locationAuthorization = { .notDetermined }
        #expect(!again.model.needsOnboarding)
    }

    @Test func someoneWhoAlreadyUsedTheAppDoesNot() {
        #expect(!RideHarness().model.needsOnboarding, "location was allowed before")
    }

    @Test func locationFailuresDescribeTheActualRestriction() {
        let h = RideHarness()
        h.model.locationAuthorization = { .denied }
        h.model.locationServicesAreEnabled = { true }
        #expect(h.model.locationAccessProblem()?.contains("Location access is off") == true)
        #expect(h.model.locationSettingsUseful)
        h.model.locationServicesAreEnabled = { false }
        #expect(h.model.locationAccessProblem()?.contains("Location Services are off") == true)
        #expect(!h.model.locationSettingsUseful)
        h.model.locationAuthorization = { .restricted }
        #expect(h.model.locationAccessProblem()?.contains("restricted") == true)
        #expect(!h.model.locationSettingsUseful)
        h.model.locationAuthorization = { .authorizedWhenInUse }
        h.model.locationAccuracyAuthorization = { .reducedAccuracy }
        #expect(h.model.locationAccessProblem()?.contains("Precise Location") == true)
        #expect(h.model.locationSettingsUseful)
        h.model.locationAccuracyAuthorization = { .fullAccuracy }
        #expect(h.model.locationAccessProblem() == nil && !h.model.locationSettingsUseful)
    }

    @Test func locationIsRequestedWhenARouteOrFreeRideIsFirstUsed() {
        let route = RideHarness()
        route.model.locationAuthorization = { .notDetermined }
        var routeRequests = 0
        route.model.askForLocation = { routeRequests += 1 }
        route.model.finishOnboarding()
        #expect(routeRequests == 0)
        route.model.propose(route.office, label: "Office")
        route.model.confirmDestination(label: "Office", saveAsFavourite: false)
        #expect(routeRequests == 1 && route.spy.routeRequests == 0)

        let free = RideHarness()
        free.model.locationAuthorization = { .notDetermined }
        var freeRequests = 0
        free.model.askForLocation = { freeRequests += 1 }
        free.model.askAboutFreeRide()
        #expect(freeRequests == 0 && free.model.asksForFreeRideLocation && free.model.freeRide == nil)
        free.model.continueFreeRideLocationRequest()
        #expect(freeRequests == 1 && !free.model.asksForFreeRideLocation && free.model.freeRide == nil)
    }

    @Test func roundTripAndGroupAskForLocationOnlyWhenChosen() {
        let loop = RideHarness()
        loop.model.locationAuthorization = { .notDetermined }
        loop.model.packs.catalogueAddress = URL(string: "https://packs.example.org/v1/catalog.json")!
        var loopRequests = 0
        loop.model.askForLocation = { loopRequests += 1 }
        loop.model.findRoundTrips(kilometres: 60, direction: .north)
        #expect(loopRequests == 1 && loop.model.loop.message?.contains("round trip starts") == true)

        let group = RideHarness()
        group.model.group.name = "Rider"
        group.model.locationAuthorization = { .notDetermined }
        var groupRequests = 0
        group.model.askForLocation = { groupRequests += 1 }
        #expect(groupRequests == 0 && !group.model.group.isActive)
        group.model.startGroup()
        #expect(groupRequests == 1)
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
