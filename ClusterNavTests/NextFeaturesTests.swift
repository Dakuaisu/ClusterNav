import Foundation
import MapKit
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct NextFeaturesTests {
    let h = RideHarness()

    // MARK: Heat

    @Test func aHotPhoneSavesEnergyWithoutChangingTheSetting() {
        h.startRide()
        h.emit()
        #expect(h.model.liveActivity.minimumInterval == 2)
        h.model.thermalStateChanged(.serious)
        #expect(h.model.liveActivity.minimumInterval == 10 && !h.model.energySaving)
        #expect(h.model.health.items.contains { $0.kind == .phone && $0.severity == .warning })
        #expect(h.model.health.directionEligible, "directions go on")
        h.model.thermalStateChanged(.critical)
        h.model.energySaving = true
        h.model.thermalStateChanged(.fair)
        #expect(!h.model.health.items.contains { $0.kind == .phone } && h.model.liveActivity.minimumInterval == 10)
        h.model.energySaving = false
        #expect(h.model.liveActivity.minimumInterval == 2)
    }

    // MARK: Group voice

    @Test func groupNewsCanBeSilentWhileDirectionsSpeak() throws {
        let relay = FakeRelay()
        let me = RideHarness(relay: relay), friend = RideHarness(relay: relay)
        me.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        me.model.speaksGroupNews = false
        me.model.startGroup()
        friend.model.joinGroup(try #require(me.model.group.membership?.invite))
        friend.model.group.say(.fuel)
        #expect(me.model.group.banner?.text == "Ravi: stopping for fuel" && me.speech.texts.isEmpty)
        me.startRide()
        me.emit(metres: 250)
        #expect(me.speech.texts.count == 1)
        #expect(!RideHarness(storage: me.storage, defaults: me.defaults).model.speaksGroupNews)
    }

    // MARK: Whole group on the map

    @Test func theWholeGroupStaysInViewUntilTheRiderGoesBack() throws {
        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: FakeDirections())
        let map = try #require(provider.mapHostView as? MKMapView)
        map.frame = CGRect(x: 0, y: 0, width: 390, height: 800)
        provider.setFollowAnimations(false)
        var shows: [Bool] = []
        provider.onGroupViewChange = { shows.append($0) }
        provider.sharePositions { _ in }
        location.deliver(h.office, clock: timers.clock)
        func friend(_ metres: Double) -> Coordinate { FakeDirections.point(h.office, x: 0, y: metres) }
        func show(_ metres: Double) {
            provider.showGroup([GroupMarker(id: UUID(uuidString: "00000000-0000-0000-0000-000000000001")!, name: "Ravi", detail: "",
                                            slot: 0, coordinate: friend(metres), course: 0, stale: false)], meeting: nil)
        }
        func inView(_ place: Coordinate) -> Bool {
            map.visibleMapRect.contains(MKMapPoint(CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude)))
        }
        show(3_000)
        provider.showWholeGroup()
        #expect(shows == [true] && inView(friend(3_000)) && inView(h.office))
        show(9_000)
        #expect(inView(friend(9_000)), "they rode on")
        provider.recenter()
        #expect(shows == [true, false])
        provider.showWholeGroup()
        provider.showGroup([], meeting: nil)
        #expect(shows.last == false)
    }

    // MARK: Routes from rides

    private func recording(metres: Int) -> RideTrack {
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        return RideTrack(id: RideID(), startedAt: start, consentEpoch: "x", endedAt: start.addingTimeInterval(600), complete: true,
                         segments: [(0...metres / 20).map { i in
                             RideTrackPoint(coordinate: FakeDirections.point(h.office, x: 0, y: Double(i) * 20),
                                            timestamp: start.addingTimeInterval(Double(i) * 2), horizontalAccuracy: 5)
                         }])
    }

    @Test func aRouteCanBeSavedWithoutItsEnds() async throws {
        #expect(await h.model.saveAsRoute(recording(metres: 4_000), hidingEnds: true).hasPrefix("Saved."))
        let route = try #require(h.model.routes.routes.first)
        #expect((2_900...3_000).contains(route.distanceMetres))
        #expect(try #require(route.ends).allSatisfy { $0.distance(to: h.office) > 500 })
        let home = AppModel.PendingDestination(coordinate: h.office, label: "Home")
        #expect(h.model.savedRoutes(to: home).first?.reversed == true, "still offered for the place it began at")
        #expect(await h.model.saveAsRoute(recording(metres: 900), hidingEnds: true).hasPrefix("Too little"))
    }

    @Test func theSameRouteIsOfferedBackOnArrival() async throws {
        h.model.group.name = "Asha"
        h.model.startGroup()
        _ = await h.model.saveAsRoute(recording(metres: 4_000))
        let ref = SavedRouteRef(id: try #require(h.model.routes.routes.first?.id))
        h.model.rideRoute(ref)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.startNavigation()
        h.emit()
        #expect(h.model.routeBack == nil)
        h.wait()
        h.emit(.arrived)
        #expect(h.model.routeBack == SavedRouteRef(id: ref.id, reversed: true))
        h.model.rideBack()
        #expect(h.spy.requests.last?.follow?.ref.reversed == true && !h.model.isRiding && h.model.group.isActive)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.spy.started == 1, "Start stays a separate tap")
    }
}
