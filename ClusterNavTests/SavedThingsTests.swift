import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct SavedThingsTests {
    let h = RideHarness()

    private func gpx(name: String = "Nandi", points: Int = 60) throws -> URL {
        let track = (0..<points).map { "<trkpt lat=\"\(12.97 + Double($0) * 0.0002)\" lon=\"77.59\"/>" }.joined()
        let url = TestStorage.directory().appendingPathComponent("ride.gpx")
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("<gpx><trk><name>\(name)</name><trkseg>\(track)</trkseg></trk></gpx>".utf8).write(to: url)
        return url
    }

    private func sample(age: TimeInterval = 0, accuracy: Double = 5) -> LocationSample {
        LocationSample(coordinate: h.office, horizontalAccuracy: accuracy, timestamp: h.clock.wallNow.addingTimeInterval(-age))
    }

    private func connect() {
        let pump = h.attachBike(RecordingTransport())
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
    }

    /// The link is only gone once its final clear has been answered.
    private func disconnect() {
        let pump = h.attachBike(RecordingTransport())
        h.model.bike.disconnect()
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
        #expect(!h.model.bike.state.isReady)
    }

    @Test func turningTheFavouriteSwitchOffRemovesIt() {
        for save in [true, true, false] {
            h.model.propose(h.office, label: "Office")
            h.model.confirmDestination(label: "Office", saveAsFavourite: save)
            #expect(h.model.favourites.items.count == (save ? 1 : 0))
            h.model.cancelRouteOperation()
        }
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.favourites.items.isEmpty)
    }

    @Test func oneTapNavigationKeepsTheFavourite() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: true)
        h.model.cancelRouteOperation()
        h.model.navigate(to: h.model.favourites.items[0])
        #expect(h.model.favourites.items.count == 1)
    }

    @Test func anImportedRouteIsKeptAndFollowedEitherWay() async throws {
        await h.model.importRoute(from: try gpx())
        let later = RideHarness(storage: h.storage, defaults: h.defaults)
        let route = try #require(later.model.routes.routes.first)
        #expect(route.name == "Nandi")
        later.model.rideRoute(SavedRouteRef(id: route.id, reversed: true))
        let follow = try #require(later.spy.requests.last?.follow)
        #expect(follow.ref.reversed && abs((follow.line.points.last?.latitude ?? 0) - 12.97) < 1e-9)
        later.spy.pendingRoute?(.success(later.spy.options))
        #expect(!later.model.canEditStops && later.model.savePlan(named: "x") != nil)
        later.model.startNavigation()
        later.wait()
        later.model.requestReroute()
        #expect(later.spy.requests.last?.follow?.ref == follow.ref, "a reroute goes back to the line")
        later.spy.pendingReroute?(.success(()))
        later.wait()
        later.model.addStop(RideDestination(coordinate: later.fuel.coordinate, label: "Fuel", provenance: .manual))
        #expect(later.spy.requests.last?.follow == nil && later.spy.requests.last?.target == later.fuel.coordinate)
        later.model.stopNavigation()
        later.model.deleteRoute(route.id)
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.routes.routes.isEmpty)
    }

    @Test func aBadFileIsExplainedAndSavesNothing() async throws {
        await h.model.importRoute(from: try gpx(points: 1))
        #expect(h.model.routeMessage == "That file has no track or route to follow." && h.model.routes.routes.isEmpty)
    }

    @Test func losingTheBikeSavesWhereItIs() {
        connect()
        h.spy.lastFix = AdmittedFix(sample: sample(), measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        disconnect()
        #expect(h.model.parked.spot?.coordinate == h.office && h.parking.requests == 0)
        let later = RideHarness(storage: h.storage, defaults: h.defaults)
        #expect(later.model.parked.spot?.connectedSince == false)
        _ = later.attachBike(RecordingTransport())
        #expect(later.model.parked.spot?.connectedSince == true)
    }

    @Test func aBetterPositionIsAskedForAndReconnectingCancelsIt() {
        connect()
        h.spy.lastFix = AdmittedFix(sample: sample(accuracy: 80), measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        disconnect()
        #expect(h.parking.requests == 1 && h.model.parked.spot == nil)
        h.parking.pending?(nil)
        #expect(h.model.parked.spot?.accuracy == 80, "the coarse position is better than none")
        connect()
        h.spy.lastFix = nil
        disconnect()
        connect()
        #expect(h.parking.pending == nil && !h.model.locatingParkedBike)
    }

    @Test func connectingDoesNotCancelTheRidersOwnPin() {
        h.model.saveParkedBike()
        connect()
        #expect(h.model.locatingParkedBike)
        h.parking.pending?(sample())
        #expect(h.model.parked.spot?.manual == true && h.model.parked.spot?.connectedSince == false)
    }

    @Test func theRiderLearnsWhyALockedPhoneSavedNothing() {
        h.model.isInBackground = { true }
        connect()
        disconnect()
        h.parking.pending?(nil)
        #expect(h.model.parked.problem?.contains("while the phone was locked") == true)
        h.model.locationAuthorization = { .authorizedAlways }
        connect()
        disconnect()
        h.parking.pending?(nil)
        #expect(h.model.parked.problem == "Couldn't get your position when the bike disconnected.")
        var asked = 0
        h.model.askForAlwaysLocation = { asked += 1 }
        #expect(h.model.askForAlwaysParking() && !h.model.askForAlwaysParking() && asked == 1, "iOS doesn't ask twice")
    }

    @Test func automaticSavingCanBeTurnedOff() {
        h.model.parked.automatic = false
        connect()
        disconnect()
        #expect(h.parking.requests == 0 && h.model.parked.spot == nil)
        h.model.saveParkedBike()
        h.parking.pending?(sample())
        #expect(h.model.parked.spot != nil)
        h.model.parked.forget()
        #expect(h.model.parked.spot == nil)
    }
}
