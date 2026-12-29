import Foundation
import RideCore
import Testing
@testable import ClusterNav

private final class GarageWrites: @unchecked Sendable {
    private let lock = NSLock()
    private var failing = false
    func setFailing(_ value: Bool) { lock.lock(); defer { lock.unlock() }; failing = value }
    func write(_ data: Data, to url: URL) throws {
        lock.lock()
        let fail = failing
        lock.unlock()
        if fail { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: .atomic)
    }
}

@MainActor
struct GarageStoreTests {
    private let storage = TestStorage.directory()
    private let start = Date(timeIntervalSince1970: 1_700_000_000)

    private func bike(_ name: String = "Tourer", linked: UUID? = nil) -> GarageBike {
        GarageBike(name: name, linkedBikeID: linked, odometerKm: 1_000, odometerSetAt: start,
                   serviceItems: ServiceItem.defaults(lastDoneKm: 1_000, lastDoneAt: start))
    }

    private func fix(_ metres: Double, at second: Int) -> LocationFix {
        let coordinate = Coordinate(latitude: 12.97 + metres / 111_111, longitude: 77.59)!
        return LocationFix(coordinate: coordinate, horizontalAccuracy: 3, observedAt: MonotonicInstant(offset: .seconds(second)))
    }

    private func move(_ h: RideHarness, metres: Double) {
        let sample = LocationSample(coordinate: FakeDirections.point(h.office, x: 0, y: metres),
                                    horizontalAccuracy: 3, timestamp: h.clock.wallNow)
        h.spy.onFix?(AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5)))
    }

    /// A garage bike and its selected identity survive an app restart.
    @Test func bikesAndSelectionAreSaved() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes == [first] && reopened.selectedBikeID == first.id)
    }

    /// An unreadable file is not replaced by an apparently empty garage.
    @Test func lockedGarageCanBeReopenedWithoutOverwritingIt() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let url = storage.appendingPathComponent("garage.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let blocked = GarageStore(directory: storage, now: start)
        #expect(blocked.isBlocked && !blocked.isDiscardable && !blocked.addBike(bike("Other")))
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        blocked.reopen()
        #expect(!blocked.isBlocked && blocked.bikes == [first])
    }

    /// Forgetting a dashboard waits until its garage link can be removed safely.
    @Test func forgettingADashboardWaitsForTheGarageToReopen() throws {
        let dashboard = UUID(), store = GarageStore(directory: storage, now: start)
        #expect(store.addBike(bike(linked: dashboard)))
        let url = storage.appendingPathComponent("garage.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let h = RideHarness(storage: storage)
        h.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        #expect(h.model.garage.isBlocked)
        h.model.forgetBike()
        #expect(h.model.bike.rememberedBikeID == dashboard)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        h.model.storageBecameAvailable()
        h.model.forgetBike()
        #expect(h.model.bike.rememberedBikeID == nil && h.model.garage.bikes.first?.linkedBikeID == nil)
    }

    /// A stopped app's last checkpoint is applied exactly once on reopening.
    @Test func checkpointedDistanceIsRecoveredOnce() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 60), now: start.addingTimeInterval(60))
        let reopened = GarageStore(directory: storage, now: start.addingTimeInterval(61))
        let after = try #require(reopened.bikes.first?.odometerKm)
        #expect(abs(after - 1_000.1) < 0.002)
        let twice = GarageStore(directory: storage, now: start.addingTimeInterval(62))
        #expect(twice.bikes.first?.odometerKm == after)
    }

    /// The rider sees an estimate before the current segment has been flushed.
    @Test func currentEstimateIncludesUnflushedDistance() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 10), now: start.addingTimeInterval(10))
        #expect(store.bikes.first?.odometerKm == 1_000)
        #expect(abs(try #require(store.estimatedOdometer(for: first.id)) - 1_000.1) < 0.002)
        #expect(store.flush())
        #expect(store.estimatedOdometer(for: first.id) == store.bikes.first?.odometerKm)
    }

    /// A failed ending must retain its pending distance until a later save succeeds.
    @Test func aFailedFlushCanBeRetriedWithoutCountingTwice() throws {
        let writes = GarageWrites(), io = RecordIO(write: { try writes.write($0, to: $1) }, excludeFromBackup: { _ in })
        let store = GarageStore(directory: storage, now: start, io: io)
        #expect(store.addBike(bike()))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 60), now: start.addingTimeInterval(60))
        writes.setFailing(true)
        #expect(!store.flush() && store.bikes.first?.odometerKm == 1_000)
        writes.setFailing(false)
        #expect(store.flush())
        let reopened = GarageStore(directory: storage, now: start, io: io)
        #expect(abs(try #require(reopened.bikes.first?.odometerKm) - 1_000.1) < 0.002)
    }

    /// A failed recovery must not present the uncommitted distance as already applied.
    @Test func failedRecoveryWaitsAndThenAppliesTheCheckpointOnce() throws {
        let writes = GarageWrites(), io = RecordIO(write: { try writes.write($0, to: $1) }, excludeFromBackup: { _ in })
        let store = GarageStore(directory: storage, now: start, io: io)
        #expect(store.addBike(bike()))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 60), now: start.addingTimeInterval(60))
        writes.setFailing(true)
        let reopened = GarageStore(directory: storage, now: start, io: io)
        #expect(reopened.isBlocked && !reopened.isDiscardable && reopened.bikes.first?.odometerKm == 1_000)
        writes.setFailing(false)
        reopened.reopen()
        let applied = try #require(reopened.bikes.first?.odometerKm)
        #expect(!reopened.isBlocked && abs(applied - 1_000.1) < 0.002)
        #expect(GarageStore(directory: storage, now: start, io: io).bikes.first?.odometerKm == applied)
    }

    /// Fuel readings calibrate the bike, and an invalid reading leaves it unchanged.
    @Test func fuelCalibratesTheOdometer() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let entry = FuelEntry(date: start.addingTimeInterval(10), odometerKm: 1_100, litres: 8, cost: 80, isFull: true)
        #expect(store.addFuel(entry, to: first.id))
        #expect(store.bikes.first?.odometerKm == 1_100 && store.bikes.first?.odometerSetAt == entry.date)
        let earlier = FuelEntry(date: start, odometerKm: 1_099, litres: 3, cost: 30, isFull: true)
        #expect(!store.addFuel(earlier, to: first.id) && store.bikes.first?.odometerKm == 1_100)
    }

    /// Completing a service uses the latest estimated reading and the current date.
    @Test func completingAServiceRecordsTheCurrentReading() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let service = try #require(first.serviceItems.first)
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 10), now: start.addingTimeInterval(10))
        let done = start.addingTimeInterval(20)
        #expect(store.completeService(service.id, on: first.id, now: done))
        let saved = try #require(store.bikes.first?.serviceItems.first)
        #expect(abs(saved.lastDoneKm - 1_000.1) < 0.002 && saved.lastDoneAt == done)
    }

    /// Oil intervals can be chosen within the supported range, not outside it.
    @Test func oilServiceIntervalCanBeAdjusted() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let oil = try #require(first.serviceItems.first { $0.kind == .engineOil })
        #expect(store.setOilInterval(3_000, service: oil.id, on: first.id))
        #expect(!store.setOilInterval(2_999, service: oil.id, on: first.id))
        #expect(store.bikes.first?.serviceItems.first { $0.id == oil.id }?.everyKm == 3_000)
    }

    /// A rider's named service is kept with the chosen bike.
    @Test func aNamedServiceSurvivesReopening() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let item = ServiceItem(kind: .named("Coolant"), everyKm: 8_000, everyDays: 365,
                               lastDoneKm: 1_000, lastDoneAt: start)
        #expect(store.addService(item, to: first.id))
        #expect(GarageStore(directory: storage, now: start).bikes.first?.serviceItems.contains(item) == true)
    }

    /// A damaged fuel entry must not be treated as a valid garage record.
    @Test func invalidStoredFuelBlocksTheGarage() throws {
        var first = bike()
        let added = first.addFuel(FuelEntry(date: start, odometerKm: 1_000, litres: 8, cost: 80, isFull: true))
        #expect(added)
        let encoded = try JSONEncoder().encode(first)
        var json = try #require(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        var entries = try #require(json["fuelEntries"] as? [[String: Any]])
        entries[0]["litres"] = -8
        json["fuelEntries"] = entries
        let payload: [String: Any] = ["bikes": [json], "selectedBikeID": first.id.uuidString]
        let data = try JSONSerialization.data(withJSONObject: ["schemaVersion": 1, "payload": payload])
        try FileManager.default.createDirectory(at: storage, withIntermediateDirectories: true)
        try data.write(to: storage.appendingPathComponent("garage.json"))
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.isBlocked && reopened.isDiscardable && reopened.bikes.isEmpty)
    }

    /// A connected linked dashboard takes precedence over the selected bike.
    @Test func connectedBikeReceivesDistanceAndSegmentsDoNotBridge() throws {
        let dashboard = UUID(), store = GarageStore(directory: storage, now: start)
        let selected = bike("Selected"), linked = bike("Linked", linked: dashboard)
        #expect(store.addBike(selected) && store.addBike(linked))
        #expect(store.selectBike(selected.id))
        store.add(fix(0, at: 0), now: start, connectedBikeID: dashboard)
        store.add(fix(100, at: 10), now: start.addingTimeInterval(10), connectedBikeID: dashboard)
        store.flush()
        store.add(fix(2_000, at: 20), now: start.addingTimeInterval(20), connectedBikeID: dashboard)
        store.flush()
        let linkedKm = try #require(store.bikes.first { $0.id == linked.id }?.odometerKm)
        #expect(abs(linkedKm - 1_000.1) < 0.002)
        #expect(store.bikes.first { $0.id == selected.id }?.odometerKm == 1_000)
        store.unlinkDashboard(dashboard)
        #expect(store.bikes.first { $0.id == linked.id }?.linkedBikeID == nil)
    }

    /// A full garage refuses more bikes, service items and fuel entries.
    @Test func limitsAreEnforcedWithoutLosingExistingData() throws {
        let store = GarageStore(directory: storage, now: start)
        var full = bike()
        for i in 0..<500 {
            let added = full.addFuel(FuelEntry(date: start, odometerKm: Double(1_000 + i), litres: 1, cost: 1, isFull: true))
            #expect(added)
        }
        full.serviceItems = (0..<20).map { _ in ServiceItem(kind: .chainLube, lastDoneKm: 1_000, lastDoneAt: start) }
        #expect(store.addBike(full))
        for i in 1..<8 { #expect(store.addBike(bike("Bike \(i)"))) }
        #expect(!store.addBike(bike("Ninth")))
        #expect(!store.addFuel(FuelEntry(date: start, odometerKm: 2_000, litres: 1, cost: 1, isFull: true), to: full.id))
        #expect(!store.addService(ServiceItem(kind: .chainLube, lastDoneKm: 1_000, lastDoneAt: start), to: full.id))
        #expect(store.bikes.count == 8 && store.bikes.first?.fuelEntries.count == 500 && store.bikes.first?.serviceItems.count == 20)
    }

    /// Synthetic positions must never increase a real motorcycle's odometer.
    @Test func simulatedRidesDoNotCountProviderFixes() throws {
        let h = RideHarness(), first = bike()
        #expect(h.model.garage.addBike(first))
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.model.startNavigation()
        #expect(h.model.isRiding)
        for second in [0, 10] {
            let sample = LocationSample(coordinate: FakeDirections.point(h.office, x: 0, y: Double(second) * 10),
                                        horizontalAccuracy: 3, timestamp: h.clock.wallNow)
            h.spy.onFix?(AdmittedFix(sample: sample, measuredAt: h.clock.now + .seconds(second),
                                     expiresAt: h.clock.now + .seconds(second + 5)))
        }
        h.model.garage.flush()
        #expect(h.model.garage.bikes.first?.odometerKm == 1_000)
    }

    /// A guided ride counts distance even when ride history is off.
    @Test func aLiveRideCountsWithoutHistory() throws {
        let h = RideHarness()
        #expect(h.model.garage.addBike(bike()) && !h.model.history.enabled)
        h.startRide()
        move(h, metres: 0)
        h.wait(10)
        move(h, metres: 100)
        h.model.stopNavigation()
        #expect(abs(try #require(h.model.garage.bikes.first?.odometerKm) - 1_000.1) < 0.002)
    }

    /// The same odometer works on a ride without a destination.
    @Test func aFreeRideCountsWithoutHistory() throws {
        let h = RideHarness()
        #expect(h.model.garage.addBike(bike()) && !h.model.history.enabled)
        h.model.startFreeRide()
        #expect(h.model.freeRide != nil)
        move(h, metres: 0)
        h.wait(10)
        move(h, metres: 100)
        h.model.stopNavigation()
        #expect(abs(try #require(h.model.garage.bikes.first?.odometerKm) - 1_000.1) < 0.002)
    }
}
