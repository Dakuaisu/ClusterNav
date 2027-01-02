import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// Files that can't be opened for a while, that are damaged, or that a newer version wrote.
@MainActor
struct StorageTests {
    let storage = TestStorage.directory()
    let defaults = UserDefaults(suiteName: "storage-\(UUID())")!
    let office = Coordinate(latitude: 12.9716, longitude: 77.5946)!

    private func harness() -> RideHarness { RideHarness(storage: storage, defaults: defaults) }

    private func lock(_ isLocked: Bool) throws {
        let files = FileManager.default
        for path in try files.subpathsOfDirectory(atPath: storage.path) where path.hasSuffix(".json") {
            try files.setAttributes([.posixPermissions: isLocked ? 0o000 : 0o600], ofItemAtPath: storage.appendingPathComponent(path).path)
        }
    }

    private func sample(_ h: RideHarness, _ place: Coordinate) -> LocationSample {
        LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: h.clock.wallNow)
    }

    /// One of everything the app keeps, and a ride that was interrupted.
    private func used() throws -> RideHarness {
        let h = harness()
        h.model.recovery.setEnabled(true)
        h.model.history.setEnabled(true)
        h.model.tracks.setEnabled(true)
        h.model.parked.save(sample(h, office), manual: true)
        _ = h.model.inbox.add(coordinate: office, label: "Tea", link: nil, now: h.clock.wallNow)
        let points = (0...100).map { FakeDirections.point(office, x: 0, y: Double($0) * 50) }
        let hills = try GPXFile.parse(Data(GPXExport.route(name: "Hills", points: points, gaps: [], waypoints: []).utf8))
        #expect(h.model.routes.add(hills, fallbackName: "", now: h.clock.wallNow) == nil)
        h.spy.heldRoute = FakeDirections.route(from: office)
        h.startRide()
        h.model.tracks.add(sample(h, office), now: h.clock.wallNow)
        h.model.tracks.flush()
        h.model.heldRoutes.settle()
        return h
    }

    @Test func whatCouldNotBeOpenedIsReadLaterAndNeverOfferedForDiscarding() throws {
        let before = try used()
        try lock(true)
        let h = harness(), model = h.model
        #expect(model.history.rides.isEmpty && model.tracks.tracks.isEmpty && model.routes.routes.isEmpty && model.inbox.items.isEmpty)
        #expect(model.parked.spot == nil && model.recoveryOffer == nil)
        for problem in [model.history.problem, model.tracks.problem, model.routes.problem, model.inbox.problem, model.recovery.problem] {
            #expect(problem?.contains("can't be opened right now") == true)
        }
        #expect(!model.history.isDiscardable && !model.routes.isDiscardable && !model.inbox.isDiscardable && model.recovery.isUnavailable)
        #expect(model.tracks.isUnavailable)
        model.recovery.commit(before.model.ride!, startedAt: before.clock.wallNow, now: before.clock.wallNow)
        #expect(model.recovery.problem?.contains("can't be opened right now") == true, "nor is discarding suggested")
        model.foregroundSafetyCheck()
        #expect(model.history.isBlocked && model.inbox.isBlocked, "still locked")
        try lock(false)
        model.foregroundSafetyCheck()
        #expect(model.history.enabled && model.history.rides.map(\.id) == before.model.history.rides.map(\.id) + [before.model.ride!.id])
        #expect(model.tracks.tracks.map(\.id) == [before.model.ride!.id] && model.tracks.tracks.first?.about?.title == "Office")
        #expect(model.routes.routes.map(\.name) == ["Hills"] && model.inbox.items.map(\.label) == ["Tea"])
        #expect(model.parked.spot?.coordinate == office)
        #expect([model.history.problem, model.tracks.problem, model.routes.problem, model.inbox.problem, model.recovery.problem].allSatisfy { $0 == nil })
        model.resumeRecovery()
        #expect(h.spy.requests.last?.fallback?.route == before.spy.heldRoute?.route)
    }

    /// Protected data can become available while the app remains in the background.
    @Test func protectedDataAvailabilityReopensTheStores() throws {
        let before = try used()
        try lock(true)
        defer { try? lock(false) }
        let h = harness(), model = h.model
        #expect(model.history.isBlocked && model.inbox.isBlocked && model.recovery.isUnavailable)
        try lock(false)
        model.storageBecameAvailable()
        #expect(model.history.rides.map(\.id) == before.model.history.rides.map(\.id) + [before.model.ride!.id])
        #expect(model.inbox.items.map(\.label) == ["Tea"] && model.parked.spot?.coordinate == office)
        #expect(model.recoveryOffer != nil)
    }

    /// A group saved before the phone unlocked should be offered again afterwards.
    @Test func aGroupUnavailableAtLaunchIsReadAgain() throws {
        let before = harness()
        before.model.group.name = "Asha"
        before.model.group.start()
        let membership = try #require(before.model.group.membership)
        let file = storage.appendingPathComponent("group.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: file.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path) }
        let reopened = harness()
        #expect(reopened.model.group.rejoinable == nil)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
        reopened.model.foregroundSafetyCheck()
        #expect(reopened.model.group.rejoinable == membership)
    }

    /// An unreadable route index must not be replaced by an empty list.
    @Test func aLockedRouteIndexRefusesChangesUntilItIsReopened() throws {
        let library = RouteLibrary(directory: storage), route = try hills()
        #expect(library.add(route, fallbackName: "", now: start) == nil)
        #expect(library.add(route, fallbackName: "", now: start) == nil)
        let ids = library.routes.map(\.id), file = storage.appendingPathComponent("routes/index.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: file.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path) }
        let blocked = RouteLibrary(directory: storage)
        #expect(blocked.isBlocked && blocked.add(route, fallbackName: "", now: start) != nil)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
        blocked.reopen()
        #expect(blocked.routes.map(\.id) == ids)
    }

    /// A blocked record must be reopened by its owner, not overwritten by a later save.
    @Test func anUnavailableRecordDoesNotReopenItselfOnSave() throws {
        let original = RecordFile<[String]>(directory: storage, name: "record.json", schemaVersion: 1, maxBytes: 1_024)
        try original.save(["kept"])
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: original.url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: original.url.path) }
        let blocked = RecordFile<[String]>(directory: storage, name: "record.json", schemaVersion: 1, maxBytes: 1_024)
        _ = try? blocked.load()
        #expect(blocked.isUnavailable)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: original.url.path)
        #expect(throws: StoreError.self) { try blocked.save(["replacement"]) }
        #expect(throws: StoreError.self) { _ = try blocked.backgroundSave() }
        #expect(try RecordFile<[String]>(directory: storage, name: "record.json", schemaVersion: 1, maxBytes: 1_024).load() == ["kept"])
    }

    @Test func aDamagedGroupOrBikeReportMakesRoomForTheNext() throws {
        try FileManager.default.createDirectory(at: storage, withIntermediateDirectories: true)
        for name in ["group.json", "bike-reports.json"] { try Data("not json".utf8).write(to: storage.appendingPathComponent(name)) }
        let h = harness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        let invite = try #require(h.model.group.membership?.invite)
        #expect(harness().model.group.rejoinable?.invite == invite)
        h.model.setup.forget(UUID())
        let reports = RecordFile<[String: BikeCapabilityReport]>(directory: storage, name: "bike-reports.json", schemaVersion: 1, maxBytes: 64 * 1_024)
        #expect(try reports.load() == [:])
    }

    /// Missing files can be reported by POSIX directly or through a Cocoa error.
    @Test func aMissingFileIsNotReportedAsUnavailable() {
        let missing = NSError(domain: NSPOSIXErrorDomain, code: Int(ENOENT))
        let wrapped = NSError(domain: NSCocoaErrorDomain, code: NSFileReadUnknownError,
                              userInfo: [NSUnderlyingErrorKey: missing])
        let denied = NSError(domain: NSPOSIXErrorDomain, code: Int(EACCES))
        #expect(RecordFile<[String]>.isMissing(CocoaError(.fileReadNoSuchFile)))
        #expect(RecordFile<[String]>.isMissing(missing))
        #expect(RecordFile<[String]>.isMissing(wrapped))
        #expect(!RecordFile<[String]>.isMissing(denied))
    }

    @Test func aTrackListFromANewerVersionIsKept() async throws {
        let h = try used(), id = try #require(h.model.ride?.id)
        let index = storage.appendingPathComponent("PrivateRideTracks/index.json"), newer = Data(#"{"schemaVersion":99,"payload":[]}"#.utf8)
        try newer.write(to: index)
        let reopened = RideTrackStore(directory: storage, defaults: defaults)
        #expect(reopened.tracks.map(\.id) == [id] && reopened.problem == nil)
        reopened.closeAbandonedDrafts()
        await reopened.settle()
        #expect(try Data(contentsOf: index) == newer)
    }

    // MARK: Saved routes

    private func hills() throws -> GPXFile {
        let points = (0...100).map { FakeDirections.point(office, x: 0, y: Double($0) * 50) }
        return try GPXFile.parse(Data(GPXExport.route(name: "Hills", points: points, gaps: [], waypoints: []).utf8))
    }

    @Test func routesCanBeDiscardedWhenTheirFolderIsGoneToo() throws {
        let folder = storage.appendingPathComponent("routes")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(#"{"schemaVersion":99,"payload":[]}"#.utf8).write(to: folder.appendingPathComponent("index.json"))
        let library = RouteLibrary(directory: storage), file = try hills()
        #expect(library.isDiscardable && library.add(file, fallbackName: "", now: Date()) == library.problem)
        #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path) == ["index.json"], "nothing is written that can't be listed")
        try FileManager.default.removeItem(at: folder)
        library.discardStored()
        #expect(!library.isBlocked && library.problem == nil)
        #expect(library.add(file, fallbackName: "", now: Date()) == nil)
    }

    @Test func linesOfRoutesNoLongerInTheListAreRemoved() throws {
        let library = RouteLibrary(directory: storage), folder = storage.appendingPathComponent("routes")
        #expect(library.add(try hills(), fallbackName: "", now: Date()) == nil)
        let kept = try #require(library.routes.first?.id), line = folder.appendingPathComponent("\(kept.uuidString).json")
        try FileManager.default.copyItem(at: line, to: folder.appendingPathComponent("\(UUID().uuidString).json"))
        let reopened = RouteLibrary(directory: storage)
        #expect(Set(try FileManager.default.contentsOfDirectory(atPath: folder.path)) == ["index.json", line.lastPathComponent])
        #expect(reopened.followed(SavedRouteRef(id: kept)) != nil)
    }

    /// With one left out, the places where the line is interrupted would all be wrong.
    @Test(arguments: ["[12.97,77.59,12.98]", "[12.97,77.59,99.0,77.59,12.99,77.59]"])
    func aDamagedLineIsNotRidden(_ values: String) throws {
        let library = RouteLibrary(directory: storage)
        #expect(library.add(try hills(), fallbackName: "", now: Date()) == nil)
        let id = try #require(library.routes.first?.id)
        try Data("{\"schemaVersion\":1,\"payload\":\(values)}".utf8).write(to: storage.appendingPathComponent("routes/\(id.uuidString).json"))
        #expect(library.followed(SavedRouteRef(id: id)) == nil && library.gpx(id, withoutEnds: false) == nil)
    }

    // MARK: Ride history

    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    private func history(_ now: Date) -> RideHistoryStore { RideHistoryStore(directory: storage, now: now, defaults: defaults) }

    /// A discarded history must not carry pending work into a new one.
    @Test func discardingHistoryClearsItsPendingFlags() {
        let store = history(start)
        defaults.set(true, forKey: "historyOptOutPending")
        defaults.set("pending ending", forKey: "historyFinishPending")
        store.discardStored()
        #expect(defaults.object(forKey: "historyOptOutPending") == nil)
        #expect(defaults.object(forKey: "historyFinishPending") == nil)
    }

    /// If the file remains, the pending work must remain with it.
    @Test func aFailedHistoryDiscardKeepsItsPendingFlags() throws {
        let store = history(start)
        store.setEnabled(true)
        defaults.set(true, forKey: "historyOptOutPending")
        defaults.set("pending ending", forKey: "historyFinishPending")
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: storage.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: storage.path) }
        store.discardStored()
        #expect(store.problem != nil)
        #expect(defaults.bool(forKey: "historyOptOutPending"))
        #expect(defaults.string(forKey: "historyFinishPending") == "pending ending")
    }

    @Test func aResumedRideKeepsItsEndingEvenIfTheLastSaveFails() {
        let store = history(start), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start, now: start)
        let now = start.addingTimeInterval(70)
        _ = history(now)
        var io = RecordIO.real
        io.write = { _, _ in throw CocoaError(.fileWriteOutOfSpace) }
        let resumed = RideHistoryStore(directory: storage, now: now, defaults: defaults, io: io)
        resumed.resume(id, now: now)
        resumed.finish(.completed, now: now)
        #expect(resumed.problem != nil)
        #expect(history(now).isFinished(id))
    }

    @Test func settingTheClockBackDoesNotStopDrafts() {
        let store = history(start), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start, now: start)
        for second in 0...61 {
            let fix = LocationFix(coordinate: office, horizontalAccuracy: 4, observedAt: MonotonicInstant(offset: .seconds(second)))
            store.add(fix, now: start.addingTimeInterval(Double(second) - 3600))
        }
        #expect((history(start).rides.first?.activeSeconds ?? 0) >= 60)
    }

    @Test func aRideCutOffInItsFirstMinuteKeepsItsKind() {
        let store = history(start), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start, now: start)
        store.describe(id, RideAbout(title: "Ooty", inGroup: true))
        #expect(history(start.addingTimeInterval(30)).rides.first?.about == RideAbout(title: "Ooty", inGroup: true))
    }

    @Test func aRideCutOffRightAfterItWasResumedKeepsItsNewKind() {
        let store = history(start), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start, now: start)
        store.describe(id, RideAbout(title: "Ooty"))
        let resumed = history(start.addingTimeInterval(30))
        resumed.resume(id, now: start.addingTimeInterval(40))
        resumed.describe(id, RideAbout(title: "Coonoor", inGroup: true))
        let rides = history(start.addingTimeInterval(50)).rides
        #expect(rides.map(\.about) == [RideAbout(title: "Coonoor", inGroup: true)])
    }

    @Test func deletingEverythingRemembersTheLatestRides() {
        let store = history(start)
        store.setEnabled(true)
        let ids = (0..<60).map { _ in RideID() }
        for (day, id) in ids.enumerated() {
            let began = start.addingTimeInterval(Double(day) * 3_600)
            store.begin(id, startedAt: began, now: began)
            store.finish(.interrupted, now: began.addingTimeInterval(600))
        }
        #expect(store.rides.count == 60 && store.deleteAll())
        let now = start.addingTimeInterval(61 * 3_600), reopened = history(now)
        reopened.begin(ids[59], startedAt: now, now: now)
        #expect(!reopened.isRecording, "it can still be resumed, but was deleted")
    }

    @Test func aRideWithAWrongDateDoesNotPushOutTheOthers() {
        let store = history(start)
        store.setEnabled(true)
        store.begin(RideID(), startedAt: start, now: start)
        store.finish(.completed, now: start.addingTimeInterval(600))
        store.begin(RideID(), startedAt: start.addingTimeInterval(700), now: start.addingTimeInterval(700))
        store.checkpoint(now: start.addingTimeInterval(400 * 86_400))
        let reopened = history(start.addingTimeInterval(1_000))
        #expect(reopened.rides.count == 2 && reopened.archive.rides == 0)
    }

    // MARK: The routes of the ride under way

    private func wait(_ h: RideHarness, hours: Int) { h.timers.advance(by: .seconds(hours * 3_600)) }

    /// Constructing the holder should not read its file until the first use.
    @Test func heldRoutesAreReadOnFirstUse() {
        let clock = ManualClock(), ride = RideID()
        let reader = HeldRoutes(directory: storage, clock: clock)
        let writer = HeldRoutes(directory: storage, clock: clock)
        writer.setActive(FakeDirections.route(from: office), to: office, ride: ride)
        writer.save()
        writer.settle()
        #expect(reader.active(to: office, ride: ride) != nil)
        writer.clear()
        writer.settle()
        #expect(reader.active(to: office, ride: ride) != nil, "the file is read only once")
    }

    /// Apple's routes may be kept for a day at most, however often they are written.
    @Test func savingARouteAgainDoesNotMakeItNewer() {
        let clock = ManualClock(), ride = RideID(), route = FakeDirections.route(from: office)
        let held = HeldRoutes(directory: storage, clock: clock)
        held.setActive(route, to: office, ride: ride)
        held.save()
        clock.advance(by: .seconds(23 * 3_600))
        held.setActive(route, to: office, ride: ride)
        held.save()
        held.settle()
        #expect(held.active(to: office, ride: ride) != nil)
        clock.advance(by: .seconds(2 * 3_600))
        #expect(held.active(to: office, ride: ride) == nil)
        #expect(HeldRoutes(directory: storage, clock: clock).active(to: office, ride: ride) == nil)
    }

    /// A skipped stop cannot be part of a later offline leg.
    @Test func skippingAStopRemovesItsHeldLeg() throws {
        let h = harness()
        h.model.recovery.setEnabled(true)
        h.startRide(stop: h.fuel)
        let ride = try #require(h.model.ride?.id)
        let leg = try #require(h.spy.legs.first)
        leg.answer(FakeDirections.route(from: h.fuel.coordinate))
        let preferences = h.model.routePreferences
        #expect(h.model.heldRoutes.leg(from: h.fuel.coordinate, to: h.office, preferences: preferences, ride: ride) != nil)
        h.wait()
        h.model.skipStop()
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.ride?.phase == .toFinal)
        #expect(h.model.heldRoutes.leg(from: h.fuel.coordinate, to: h.office, preferences: preferences, ride: ride) == nil)
        h.model.heldRoutes.settle()
        let reopened = HeldRoutes(directory: storage, clock: h.clock)
        #expect(reopened.leg(from: h.fuel.coordinate, to: h.office, preferences: preferences, ride: ride) == nil)
    }

    /// Pruning one ride keeps its remaining legs and cannot affect another ride.
    @Test func heldLegPruningUsesBothEndpointsAndTheRide() {
        let clock = ManualClock(), held = HeldRoutes(directory: storage, clock: clock)
        let ride = RideID(), other = RideID(), preferences = RoutePreferences()
        let first = office, skipped = Coordinate(latitude: 12.98, longitude: 77.60)!, last = Coordinate(latitude: 12.99, longitude: 77.61)!
        let route = FakeDirections.route(from: first)
        held.add(.init(from: first, to: skipped, preferences: preferences, route: route), ride: ride)
        held.add(.init(from: skipped, to: last, preferences: preferences, route: route), ride: ride)
        held.add(.init(from: first, to: last, preferences: preferences, route: route), ride: ride)
        held.keepLegs(among: [first, last], ride: other)
        #expect(held.leg(from: first, to: skipped, preferences: preferences, ride: ride) != nil)
        held.keepLegs(among: [first, last], ride: ride)
        #expect(held.leg(from: first, to: skipped, preferences: preferences, ride: ride) == nil)
        #expect(held.leg(from: skipped, to: last, preferences: preferences, ride: ride) == nil)
        #expect(held.leg(from: first, to: last, preferences: preferences, ride: ride) != nil)
    }

    @Test func aRouteForTheWayOnIsNotUsedTheNextDay() {
        let h = harness(), later = FakeDirections.route(from: h.fuel.coordinate)
        h.startRide(stop: h.fuel)
        h.spy.legs[0].answer(later)
        h.emit(.arrived)
        wait(h, hours: 25)
        h.model.continueJourney()
        #expect(h.spy.requests.last?.reason == .nextLeg && h.spy.requests.last?.fallback == nil)
    }

    @Test func theWayOnIsAskedForAgainAfterANightAtAStop() {
        let h = harness(), later = FakeDirections.route(from: h.fuel.coordinate)
        h.startRide(stop: h.fuel)
        h.spy.legs[0].answer(later)
        h.emit(.arrived)
        h.wait(60)
        h.model.foregroundSafetyCheck()
        #expect(h.spy.legs.count == 1, "that one is still good")
        wait(h, hours: 25)
        h.model.foregroundSafetyCheck()
        #expect(h.spy.legs.count == 2)
        h.spy.legs.last?.answer(later)
        h.model.continueJourney()
        #expect(h.spy.requests.last?.fallback != nil)
    }

    /// The phone's clock was wrong during that ride.
    @Test func aRideDatedInTheFutureIsRemoved() throws {
        let h = harness()
        h.model.recovery.setEnabled(true)
        h.startRide()
        let file = storage.appendingPathComponent("recovery.json")
        #expect(FileManager.default.fileExists(atPath: file.path))
        let reopened = RecoveryStore(directory: storage, defaults: defaults)
        #expect(reopened.offer(now: h.clock.wallNow.addingTimeInterval(-86_400)) == nil)
        #expect(!FileManager.default.fileExists(atPath: file.path), "its destination isn't kept for longer than a day")
    }

    // MARK: Settings and waiting destinations

    @Test func aSettingThatCannotBeEncodedLeavesTheOldOne() {
        defaults.store([1.5], forKey: "numbers")
        defaults.store([Double.nan], forKey: "numbers")
        #expect(defaults.data(forKey: "numbers") == Data("[1.5]".utf8))
    }

    @Test func sharingAPlaceAgainMakesItReadyToOpen() throws {
        let h = harness(), inbox = h.model.inbox, link = "https://maps.app.goo.gl/abc"
        _ = inbox.add(coordinate: nil, label: "", link: link, now: h.clock.wallNow)
        let id = try #require(inbox.items.first?.id)
        inbox.setStatus(id, .failed("Couldn't read a location from that link."))
        #expect(inbox.add(coordinate: nil, label: "", link: link, now: h.clock.wallNow) == .duplicate(id))
        #expect(inbox.item(id)?.status == .pending)
    }

    @Test func aLongNameCutAfterASpaceIsTheSamePlace() throws {
        let h = harness(), inbox = h.model.inbox, name = String(repeating: "x", count: 59) + " and more"
        for share in 0..<2 {
            _ = inbox.add(coordinate: nil, label: "", link: "https://maps.app.goo.gl/\(share)", now: h.clock.wallNow)
            #expect(inbox.resolve(try #require(inbox.items.last?.id), coordinate: office, label: name))
        }
        #expect(inbox.items.map(\.label) == [String(repeating: "x", count: 59)])
        guard case .duplicate = inbox.add(coordinate: office, label: name, link: nil, now: h.clock.wallNow) else {
            Issue.record("waits twice")
            return
        }
    }

    /// The names of destinations are to go, but there was no room to save that.
    @Test func forgottenDestinationsAreForgottenAfterAFailedSaveToo() throws {
        let h = try used()
        h.model.stopNavigation()
        h.wait(61)
        h.startRide()
        h.wait(61)
        h.model.stopNavigation()
        #expect(h.model.history.rides.first?.about?.title == "Office" && h.model.tracks.tracks.first?.about?.title == "Office")
        defaults.set(false, forKey: "keepsDestinations")
        let again = harness()
        #expect(again.model.history.rides.allSatisfy { $0.about?.title == nil })
        #expect(again.model.tracks.tracks.allSatisfy { $0.about?.title == nil })
        again.model.foregroundSafetyCheck()
        #expect(!again.model.history.rides.isEmpty && again.model.history.rides.allSatisfy { $0.about?.title == nil })
        #expect(!again.model.tracks.tracks.isEmpty && again.model.tracks.tracks.allSatisfy { $0.about?.title == nil })
        #expect(harness().model.history.rides.allSatisfy { $0.about?.title == nil })
    }
}
