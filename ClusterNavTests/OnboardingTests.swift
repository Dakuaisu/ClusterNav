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
        h.model.locationServicesEnabled = true
        #expect(h.model.locationAccessProblem()?.contains("Location access is off") == true)
        #expect(h.model.locationSettingsUseful)
        h.model.locationServicesEnabled = false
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

    @Test func deniedLocationDoesNotSpendTheAlwaysRequest() {
        let h = RideHarness()
        var requests = 0
        h.model.askForAlwaysLocation = { requests += 1 }
        h.model.locationAuthorization = { .denied }
        #expect(!h.model.askForAlwaysParking() && requests == 0)
        h.model.locationAuthorization = { .authorizedWhenInUse }
        #expect(h.model.askForAlwaysParking() && requests == 1)
    }

    @Test func restoringPermissionRemovesTheOldRefusal() async {
        let h = RideHarness()
        h.model.locationAuthorization = { .denied }
        h.model.askAboutFreeRide()
        #expect(h.model.freeRideMessage != nil)
        h.model.locationAuthorization = { .authorizedAlways }
        h.model.locationAccuracyAuthorization = { .fullAccuracy }
        h.model.locationServicesAreEnabled = { true }
        await h.model.refreshLocationServices()
        #expect(h.model.freeRideMessage == nil)
    }

    @Test func locationServicesAreCheckedAwayFromTheMainThread() async {
        let h = RideHarness()
        h.model.locationServicesAreEnabled = { !Thread.isMainThread }
        await h.model.refreshLocationServices()
        #expect(h.model.locationServicesEnabled == true)
    }

    @Test func aPendingLocationMessageUpdatesWhenTheDeviceSettingIsKnown() async {
        let h = RideHarness()
        h.model.locationAuthorization = { .denied }
        h.model.locationServicesEnabled = nil
        h.model.askAboutFreeRide()
        #expect(h.model.freeRideMessage?.contains("Checking Location Services") == true)
        h.model.locationServicesAreEnabled = { false }
        await h.model.refreshLocationServices()
        #expect(h.model.freeRideMessage?.contains("Location Services are off") == true)
    }

    @Test func aPendingRouteErrorUpdatesWhenTheDeviceSettingIsKnown() async {
        let h = RideHarness()
        h.model.locationAuthorization = { .denied }
        h.model.locationServicesEnabled = nil
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        guard case .failed(_, let checking) = h.model.stage else { Issue.record("expected a location error"); return }
        #expect(checking.contains("Checking Location Services"))
        h.model.locationServicesAreEnabled = { false }
        await h.model.refreshLocationServices()
        guard case .failed(_, let updated) = h.model.stage else { Issue.record("expected the route error to remain"); return }
        #expect(updated.contains("Location Services are off") && h.spy.routeRequests == 0)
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

    @Test func allowingLocationContinuesWhatTheRiderAskedFor() {
        let route = RideHarness()
        var access = CLAuthorizationStatus.notDetermined
        route.model.locationAuthorization = { access }
        route.model.askForLocation = {}
        route.model.propose(route.office, label: "Office")
        route.model.confirmDestination(label: "Office", saveAsFavourite: false)
        route.model.locationAnswered()
        #expect(route.spy.routeRequests == 0, "iOS has not been answered yet")
        access = .authorizedWhenInUse
        route.model.locationAnswered()
        #expect(route.spy.routeRequests == 1)
        route.model.locationAnswered()
        #expect(route.spy.routeRequests == 1, "one answer, one request")

        let left = RideHarness()
        access = .notDetermined
        left.model.locationAuthorization = { access }
        left.model.askForLocation = {}
        left.model.propose(left.office, label: "Office")
        left.model.confirmDestination(label: "Office", saveAsFavourite: false)
        left.model.cancelDestination()
        access = .authorizedWhenInUse
        left.model.locationAnswered()
        #expect(left.spy.routeRequests == 0 && left.model.stage == .choosing, "the rider gave up on that destination")

        let free = RideHarness()
        access = .notDetermined
        free.model.locationAuthorization = { access }
        free.model.askForLocation = {}
        free.model.askAboutFreeRide()
        free.model.continueFreeRideLocationRequest()
        access = .authorizedWhenInUse
        free.model.locationAnswered()
        #expect(free.model.asksAboutFreeRide && free.model.freeRideMessage == nil)
    }

    @Test func refusingLocationSaysHowToAllowIt() {
        let h = RideHarness()
        var access = CLAuthorizationStatus.notDetermined
        h.model.locationAuthorization = { access }
        h.model.locationServicesEnabled = true
        h.model.askForLocation = {}
        h.model.askAboutFreeRide()
        h.model.continueFreeRideLocationRequest()
        access = .denied
        h.model.locationAnswered()
        #expect(!h.model.asksAboutFreeRide && h.model.freeRideMessage?.contains("Location access is off") == true)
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
