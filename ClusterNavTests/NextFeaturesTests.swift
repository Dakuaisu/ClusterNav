import Foundation
import MapKit
import RideCore
import SwiftUI
import Testing
@testable import ClusterNav

private final class PictureEncodingThread: @unchecked Sendable {
    private let lock = NSLock()
    private var main: Bool?

    func record() { lock.lock(); defer { lock.unlock() }; main = Thread.isMainThread }
    var wasMain: Bool? { lock.lock(); defer { lock.unlock() }; return main }
}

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
        provider.setMapVisible(true)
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
        let hides500 = RideID(UUID(uuidString: "00000000-0000-4000-8000-000000000000")!)
        return RideTrack(id: hides500, startedAt: start, consentEpoch: "x", endedAt: start.addingTimeInterval(600), complete: true,
                         segments: [(0...metres / 20).map { i in
                             RideTrackPoint(coordinate: FakeDirections.point(h.office, x: 0, y: Double(i) * 20),
                                            timestamp: start.addingTimeInterval(Double(i) * 2), horizontalAccuracy: 5)
                         }])
    }

    @Test func aRouteCanBeSavedWithoutItsEnds() async throws {
        #expect(await h.model.saveAsRoute(recording(metres: 4_000), hidingEnds: true).isSaved)
        let route = try #require(h.model.routes.routes.first)
        #expect((2_900...3_000).contains(route.distanceMetres))
        #expect(try #require(route.ends).allSatisfy { $0.distance(to: h.office) > 500 })
        let home = AppModel.PendingDestination(coordinate: h.office, label: "Home")
        #expect(h.model.savedRoutes(to: home).first?.reversed == true, "still offered for the place it began at")
        let short = await h.model.saveAsRoute(recording(metres: 900), hidingEnds: true)
        #expect(!short.isSaved && short.message.hasPrefix("Too little"))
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
        h.wait()
        #expect(h.spy.requests.last?.follow?.ref.reversed == true && !h.model.isRiding && h.model.group.isActive)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.spy.started == 1, "Start stays a separate tap")
    }

    // MARK: Places held on the map

    @Test func aHeldPlaceIsNamedWithoutOverwritingTheRider() async throws {
        h.model.namePlace = { _ in "Skandagiri" }
        h.spy.onLongPress?(h.office)
        for _ in 0..<50 { await Task.yield() }
        guard case .confirming(let pending) = h.model.stage else { Issue.record("expected the confirmation"); return }
        #expect(pending.label == "Skandagiri" && h.spy.routeRequests == 0)
    }

    @Test func aPlaceHeldInThePreviewBecomesAStopWhereItFits() async throws {
        h.model.namePlace = { _ in "Chai" }
        let start = FakeDirections.point(h.office, x: 0, y: -10_000)
        h.spy.line = [start, h.office]
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil, stops: [
            RideDestination(coordinate: FakeDirections.point(h.office, x: 0, y: -2_000), label: "Fuel", provenance: .saved)])
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait()
        h.spy.onLongPress?(FakeDirections.point(h.office, x: 0, y: -7_000))
        for _ in 0..<50 { await Task.yield() }
        #expect(h.model.droppedPin?.label == "Chai" && h.spy.routeRequests == 1)
        h.model.addDroppedPinAsStop()
        guard case .requesting(let pending) = h.model.stage else { Issue.record("expected a new plan"); return }
        #expect(pending.stops.map(\.label) == ["Chai", "Fuel"] && h.model.droppedPin == nil)
    }

    @Test func aHeldPlaceCanReplaceTheDestinationButNotOnARide() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(RideMap.hint(for: h.model) == "Tap a route, or hold to add a stop")
        h.spy.onLongPress?(h.fuel.coordinate)
        h.wait(1)
        h.model.rideToDroppedPin()
        guard case .confirming(let pending) = h.model.stage else { Issue.record("expected the confirmation"); return }
        #expect(pending.coordinate == h.fuel.coordinate)
        h.model.cancelDestination()
        h.wait()
        h.startRide(stop: h.fuel)
        h.spy.onLongPress?(h.fuel.coordinate)
        h.wait(1)
        #expect(h.model.droppedPin == nil && h.model.isRiding)
        h.emit(.arrived)
        h.wait()
        h.model.continueJourney()
        h.spy.pendingRoute?(.success(h.spy.options))
        h.spy.onLongPress?(h.fuel.coordinate)
        h.wait(1)
        #expect(h.model.droppedPin == nil && RideMap.hint(for: h.model) == "Tap a route to choose it", "nor between two legs")
    }

    // MARK: Just ride

    private func ride(_ metres: Double, speed: Double = 10) {
        h.spy.onFix?(AdmittedFix(sample: LocationSample(coordinate: FakeDirections.point(h.office, x: 0, y: metres),
                                                        horizontalAccuracy: 5, timestamp: h.clock.wallNow, speed: speed),
                                 measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
    }

    @Test func justRidingRecordsWithoutARoute() throws {
        h.model.tracks.setEnabled(true)
        h.model.history.setEnabled(true)
        let transport = RecordingTransport()
        _ = h.attachBike(transport)
        let writes = transport.writes.count
        h.model.startFreeRide()
        #expect(h.model.stage == .freeRide && h.model.tracks.isRecording && h.spy.requests.isEmpty)
        #expect(h.model.freeRide?.hasUsableFix == false)
        #expect(h.model.diagnosticsLockReason != nil)
        for i in 0...20 {
            ride(Double(i) * 40)
            h.timers.advance(by: .seconds(4))
        }
        #expect(abs((h.model.freeRide?.metres ?? 0) - 800) < 45)
        #expect(h.model.freeRide?.hasUsableFix == true)
        #expect(h.model.spokenRideStatus().hasPrefix("You've ridden"))
        #expect(transport.writes.count == writes, "nothing is sent to the dashboard")
        let id = try #require(h.model.freeRide?.id)
        h.model.stopNavigation()
        #expect(h.model.stage == .choosing && h.model.freeRide == nil && h.spy.stops == 1 && h.model.selectedTab == .ride)
        #expect(h.model.tracks.route(id)?.pointCount == 21 && h.model.tracks.route(id)?.endedAt != nil)
        #expect(h.model.history.rides.first?.outcome == .completed)
    }

    @Test func justRidingWithoutRecordingKeepsNothing() {
        h.model.startFreeRide()
        ride(0)
        h.wait()
        ride(100)
        #expect(!h.model.tracks.isRecording)
        h.model.stopNavigation()
        #expect(h.model.tracks.tracks.isEmpty && h.model.history.rides.isEmpty && h.model.selectedTab == .ride)
    }

    @Test func justRideDistanceWaitsForAUsablePosition() {
        h.model.startFreeRide()
        let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 51, timestamp: h.clock.wallNow)
        h.spy.onFix?(AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
        #expect(h.model.freeRide?.hasUsableFix == false)
        h.wait(1)
        ride(0)
        #expect(h.model.freeRide?.hasUsableFix == true)
        h.wait(10)
        #expect(h.model.freeRide?.hasUsableFix == true, "the accumulated distance remains an estimate after a gap")
    }

    @Test func justRidingNeedsLocationAndNothingElseGoingOn() {
        h.model.locationAuthorization = { .denied }
        h.model.startFreeRide()
        #expect(h.model.stage == .choosing && h.model.freeRideMessage?.contains("Location access is off") == true)
        h.model.locationAuthorization = { .authorizedWhenInUse }
        h.startRide()
        h.model.startFreeRide()
        #expect(h.model.isRiding && h.model.freeRide == nil)
    }

    @Test func recordingStaysOffWhenTheRideCannotStart() {
        h.model.askAboutFreeRide()
        h.model.locationAuthorization = { .denied }
        h.model.startFreeRide(recording: true)
        #expect(h.model.freeRide == nil && !h.model.tracks.enabled)
        h.model.locationAuthorization = { .authorizedWhenInUse }
        h.model.startFreeRide(recording: true)
        #expect(h.model.freeRide != nil && h.model.tracks.isRecording)
    }

    @Test func nothingIsAskedOrRecordedWhenARideCannotStart() {
        h.model.setSimulationMode(true)
        h.model.askAboutFreeRide()
        #expect(!h.model.asksAboutFreeRide && h.model.freeRideMessage == "Turn off Simulation mode first.")
        h.model.handleOpenURL(URL(string: "n250ride://ride")!)
        #expect(!h.model.asksAboutFreeRide && !h.model.tracks.enabled)
        h.model.setSimulationMode(false)
        h.model.askAboutFreeRide()
        #expect(h.model.asksAboutFreeRide && h.model.freeRideMessage == nil)
    }

    @Test func positionsKeepComingWhileJustRiding() {
        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: FakeDirections())
        var fixes = 0
        provider.onFix = { _ in fixes += 1 }
        location.onSamples?([])
        provider.startRoaming()
        #expect(location.isRunning)
        location.deliver(h.office, clock: timers.clock)
        #expect(fixes == 1)
        provider.stop()
        #expect(!location.isRunning)
    }

    /// The map controls should not be rebuilt just because the clock advanced.
    @Test func freeRideClockDoesNotRebuildMapControls() async throws {
        final class Count { var value = 0 }
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let count = Count(), window = UIWindow(windowScene: scene)
        h.model.startFreeRide()
        window.rootViewController = UIHostingController(rootView: FreeRideView(coveredTop: .constant(0), coveredBottom: .constant(0),
                                                                                onControlsEvaluation: { count.value += 1 })
            .environment(h.model))
        window.isHidden = false
        defer { window.isHidden = true }
        for _ in 0..<100 where count.value == 0 { try await Task.sleep(for: .milliseconds(30)) }
        try await Task.sleep(for: .milliseconds(250))
        let before = count.value
        try await Task.sleep(for: .milliseconds(2_200))
        #expect(before > 0 && count.value == before)
    }

    // MARK: Ride picture

    @Test func theRidePictureDoesNotInferClimbingAcrossARecordingGap() {
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        func segment(_ offset: Int, at altitude: Double) -> [RideTrackPoint] {
            (offset..<offset + 5).map { i in
                RideTrackPoint(coordinate: FakeDirections.point(h.office, x: Double(i) * 20, y: 0),
                               timestamp: start.addingTimeInterval(Double(i)), horizontalAccuracy: 5,
                               altitude: altitude, verticalAccuracy: 4, speed: 20)
            }
        }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "test", endedAt: start.addingTimeInterval(100),
                              complete: true, segments: [segment(0, at: 100), segment(50, at: 250)])
        #expect(RideCard(track, hidingEnds: false).climb == "0 m")
    }

    /// Encoding the rendered image should not hold up the ride screen.
    @Test func ridePictureEncodingRunsOffTheMainThread() async {
        let date = Date(timeIntervalSince1970: 1_700_000_000)
        let track = RideTrack(id: RideID(), startedAt: date, consentEpoch: "test", endedAt: date,
                              complete: true, segments: [])
        let thread = PictureEncodingThread()
        let picture = await RideRecapCardView.picture(RideCard(track, hidingEnds: false)) { image in
            thread.record()
            return image.pngData()
        }
        #expect(picture != nil && thread.wasMain == false)
    }

    @Test func theRidePictureHidesTheEndsButKeepsTheTotals() async throws {
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        func track(_ metres: Int) -> RideTrack {
            RideTrack(id: RideID(), startedAt: start, consentEpoch: "x", endedAt: start.addingTimeInterval(1_800), complete: true,
                      segments: [(0...metres / 20).map { i in
                          let along = Double(i) * 20
                          return RideTrackPoint(coordinate: FakeDirections.point(h.office, x: min(along, 4_000), y: max(along - 4_000, 0)),
                                                timestamp: start.addingTimeInterval(Double(i)), horizontalAccuracy: 5,
                                                altitude: 900 + along / 20 + Double(i % 2) * 4, verticalAccuracy: 4, speed: 20)
                      }])
        }
        let whole = RideCard(track(8_000), hidingEnds: false), hidden = RideCard(track(8_000), hidingEnds: true)
        #expect(whole.distance == "8.0 km" && hidden.distance == whole.distance && whole.time == "30 min" && whole.average == "72 km/h")
        let climbed = try #require(whole.climb.flatMap { Int($0.dropLast(2)) })
        #expect((385...410).contains(climbed))
        #expect(whole.shape.flatMap { $0 }.allSatisfy { (0...1).contains($0.x) && (0...1).contains($0.y) })
        #expect(hidden.shape[0].count < whole.shape[0].count && RideCard(track(800), hidingEnds: true).shape.isEmpty)
        #expect(whole.canShare && hidden.canShare && !RideCard(track(800), hidingEnds: true).canShare)
        let data = await RideRecapCardView.picture(hidden)
        let picture = try #require(data.flatMap { UIImage(data: $0) })
        #expect(picture.size.width * picture.scale == 1_080 && picture.size.height * picture.scale == 1_350)
    }

    // MARK: Waiting for signal

    @Test func sharedThingsWaitUntilTheRelayHasThem() {
        h.model.group.name = "Asha"
        h.model.startGroup()
        let group = h.model.group
        group.meet(at: h.office)
        #expect(!group.meetIsWaiting, "answered at once")
        h.groupTransport.reachable = false
        h.groupTransport.drop()
        h.groupTransport.onClose?(nil)
        group.offer([.init(at: h.office, label: "Office")])
        group.meet(at: h.fuel.coordinate)
        #expect(group.planIsWaiting && group.meetIsWaiting)
        h.groupTransport.answers = false
        h.groupTransport.reachable = true
        h.connectivity.set(true)
        #expect(group.connection == .online && group.planIsWaiting && group.meetIsWaiting, "sent isn't received")
        h.groupTransport.answers = true
        h.wait(40)
        #expect(!group.planIsWaiting && !group.meetIsWaiting)
        group.leave()
        #expect(!group.planIsWaiting && !group.meetIsWaiting)
    }

    // MARK: Diagnostic log

    @Test func theLogTellsWhatHappenedOnARideButNotWhereOrWithWhom() {
        h.model.group.name = "Asha"
        h.model.startGroup()
        h.startRide()
        ride(0)
        h.wait(20)
        ride(200)
        h.connectivity.set(false)
        h.model.thermalStateChanged(.serious)
        h.groupTransport.onClose?(1_006)
        let text = h.model.diagnosticsExport()
        for line in ["gps gap 20 s", "network offline", "phone hot", "group online", "group closed code=1006"] {
            #expect(text.contains(line), "\(line)")
        }
        for secret in ["12.97", "77.59", "Office", "Asha", h.model.group.membership?.invite.room ?? "-"] {
            #expect(!text.contains(secret), "\(secret)")
        }
    }

    // MARK: Widgets

    @Test func theWidgetsFolderIsFoundAfterSigningTheAppAgain() {
        let list = "<plist version=\"1.0\"><dict><key>Entitlements</key><dict><key>com.apple.security.application-groups</key>"
            + "<array><string>group.com.n250ride.app.ABCDE12345</string></array></dict></dict></plist>"
        let profile = Data([0x30, 0x82, 0xFF]) + Data("<?xml version=\"1.0\"?>\(list)".utf8) + Data([0xA0, 0x82, 0x00])
        #expect(AppGroup.names(in: profile) == ["group.com.n250ride.app.ABCDE12345"])
        let two = Data(String(decoding: Data(list.utf8), as: UTF8.self).replacingOccurrences(of: "<array>", with: "<array><string>group.com.sidestore</string>").utf8)
        #expect(AppGroup.names(in: two, like: "group.com.n250ride.app") == ["group.com.n250ride.app.ABCDE12345", "group.com.sidestore"])
        #expect(AppGroup.belongs("group.com.n250ride.app", to: "group.com.n250ride.app"))
        #expect(!AppGroup.belongs("group.com.n250ride.apple", to: "group.com.n250ride.app") && !AppGroup.belongs("group.com.sidestore", to: ""))
        #expect(AppGroup.names(in: profile.prefix(120)).isEmpty && AppGroup.names(in: Data()).isEmpty)
    }

    /// Each time they are told, iOS draws them all again.
    @Test func theWidgetsAreToldOnlyWhatTheyDoNotKnowYet() throws {
        let folder = TestStorage.directory()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let snapshot = WidgetSnapshot(parkedAt: Date(timeIntervalSince1970: 1_800_000_000.25), hasHome: true)
        #expect(WidgetSnapshot.read(from: folder) == nil && WidgetSnapshot.read(from: nil) == nil)
        #expect(WidgetSnapshot().save(in: folder), "an empty, readable snapshot is distinct from a missing file")
        #expect(WidgetSnapshot.read(from: folder) == WidgetSnapshot())
        #expect(snapshot.save(in: folder) && WidgetSnapshot.load(from: folder) == snapshot && !snapshot.save(in: folder))
        let file = folder.appendingPathComponent("widgets.json")
        #expect(try file.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
        #expect(WidgetSnapshot().save(in: folder) && WidgetSnapshot.load(from: folder) == WidgetSnapshot())
        try Data("not a snapshot".utf8).write(to: file)
        #expect(WidgetSnapshot.read(from: folder) == nil)
        #expect(WidgetSnapshot().save(in: folder) && WidgetSnapshot.read(from: folder) == WidgetSnapshot())
        #expect(!snapshot.save(in: nil))
    }

    @Test func widgetsHearOnlyAboutChangesTheyShow() {
        #expect(h.widgets.published == [WidgetSnapshot()])
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        h.model.clearRecents()
        #expect(h.widgets.published.count == 2 && h.widgets.published.last?.hasHome == true)
        h.model.saveParkedBike()
        h.parking.pending?(LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow))
        #expect(h.widgets.published.last?.parkedAt == h.clock.wallNow && h.widgets.published.last?.mayHaveMoved == false)
        _ = h.attachBike(RecordingTransport())
        #expect(h.widgets.published.last?.mayHaveMoved == true)
        h.model.parked.forget()
        #expect(h.widgets.published.last?.parkedAt == nil)
    }

    @Test func widgetLinksOpenThingsButStartNothing() throws {
        func open(_ host: String) { h.model.handleOpenURL(URL(string: "n250ride://\(host)")!) }
        open("HOME")
        #expect(h.model.linkMessage?.contains("Set Home") == true && h.spy.routeRequests == 0)
        open("Bike")
        #expect(h.model.selectedTab == .bike)
        open("group")
        #expect(h.model.showingGroup && h.model.selectedTab == .ride && !h.model.group.isActive)
        open("ride")
        #expect(h.model.asksAboutFreeRide && h.model.freeRide == nil)
        h.model.asksAboutFreeRide = false
        h.model.setShortcut(.home, label: "Home", coordinate: h.office)
        open("home")
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview = h.model.stage else { Issue.record("expected a preview"); return }
        #expect(h.spy.started == 0)
        open("ride")
        #expect(!h.model.asksAboutFreeRide)
    }

    // MARK: Pins from GPX files

    @Test func pinsComeWithTheRouteAndShowOnTheMap() async throws {
        func place(_ y: Double) -> Coordinate { FakeDirections.point(h.office, x: 0, y: y) }
        let track = (0...200).map { "<trkpt lat=\"\(place(Double($0) * 20).latitude)\" lon=\"\(h.office.longitude)\"/>" }.joined()
        let pins = [("Pump", "Gas Station", 1_000.0), ("Top", "Summit", 3_000)].map {
            "<wpt lat=\"\(place($0.2).latitude)\" lon=\"\(h.office.longitude)\"><name>\($0.0)</name><sym>\($0.1)</sym></wpt>"
        }.joined()
        let url = TestStorage.directory().appendingPathComponent("tour.gpx")
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("<gpx>\(pins)<trk><trkseg>\(track)</trkseg></trk></gpx>".utf8).write(to: url)
        await h.model.importRoute(from: url)
        let library = RideHarness(storage: h.storage, defaults: h.defaults).model.routes
        let id = try #require(library.routes.first?.id)
        let back = library.waypoints(SavedRouteRef(id: id, reversed: true))
        #expect(back.map(\.name) == ["Top", "Pump"] && abs(back[0].alongMetres - 1_000) < 10)

        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                               location: location, directions: FakeDirections(), legDirections: FakeDirections())
        let map = try #require(provider.mapHostView as? MKMapView)
        func shown() -> [String] { map.annotations.compactMap { ($0 as? WaypointAnnotation)?.title }.sorted() }
        let follow = try #require(library.followed(SavedRouteRef(id: id)))
        var result: Result<PreparedRoute, RouteRequestFailure>?
        provider.prepareRoute(NavigationRouteRequest(operationID: UUID(), session: SessionID(), generation: RouteGeneration(0),
                                                     target: place(4_000), title: "", preferences: RoutePreferences(), reason: .initial,
                                                     alternatives: false, fix: .initial, follow: follow)) { result = $0 }
        location.deliver(h.office, clock: timers.clock)
        #expect(shown() == ["Pump", "Top"])
        #expect(provider.commitPreparedRoute(try #require(result).get().handle, option: 0))
        provider.startGuidance()
        #expect(shown() == ["Pump", "Top"])
        provider.stop()
        #expect(shown().isEmpty)
    }

    // MARK: Live Activity for Just ride

    @Test func justRideShowsDistanceTimeAndRecordingOnTheLockScreen() async throws {
        let sink = FakeActivitySink()
        let h = RideHarness(activities: sink)
        h.model.tracks.setEnabled(true)
        h.model.startFreeRide()
        let began = h.clock.wallNow
        func ride(_ from: Int, _ to: Int) {
            for second in from...to {
                h.spy.onFix?(AdmittedFix(sample: LocationSample(coordinate: FakeDirections.point(h.office, x: 0, y: Double(second) * 12),
                                                                horizontalAccuracy: 4, timestamp: h.clock.wallNow, speed: 12),
                                         measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
                h.timers.advance(by: .seconds(1))
            }
        }
        ride(0, 60)
        await h.model.liveActivity.settle()
        #expect(sink.calls.contains(.start("Just ride")))
        #expect((6...8).contains(sink.updatedStates.count), "one every 10 s, not every position: \(sink.updatedStates.count)")
        let last = try #require(sink.updatedStates.last)
        #expect(last.since == began && last.detail == "Recording" && last.headline.hasSuffix(" m") && last.arrival == nil)
        #expect(sink.staleDates.allSatisfy { $0 != nil }, "it can't go on counting after the app is gone")
        #expect(last.expired.warning && last.expired.headline == "No updates")

        h.model.thermalStateChanged(.serious)
        let before = sink.updatedStates.count
        ride(61, 120)
        await h.model.liveActivity.settle()
        #expect((1...3).contains(sink.updatedStates.count - before))
        h.model.tracks.setEnabled(false)
        ride(121, 122)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.detail == "Not recording")
        h.model.stopNavigation()
        await h.model.liveActivity.settle()
        #expect(sink.calls.last == .end)
        #expect(!sink.updatedStates.contains { "\($0)".contains("12.97") })
    }

    @Test func aStandingRiderKeepsTheActivityAlive() async {
        let sink = FakeActivitySink()
        let h = RideHarness(activities: sink)
        h.model.startFreeRide()
        for _ in 0..<150 {
            h.spy.onFix?(AdmittedFix(sample: LocationSample(coordinate: h.office, horizontalAccuracy: 4, timestamp: h.clock.wallNow, speed: 0),
                                     measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
            h.timers.advance(by: .seconds(1))
        }
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.count == 2 && sink.staleDates.last! ?? .distantPast > h.clock.wallNow)
    }
}
