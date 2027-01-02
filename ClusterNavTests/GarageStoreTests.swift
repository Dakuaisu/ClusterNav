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

private final class GarageWriteCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    var count: Int { lock.lock(); defer { lock.unlock() }; return value }
    func increment() { lock.lock(); defer { lock.unlock() }; value += 1 }
}

@MainActor
struct GarageStoreTests {
    @Test func backfilledFuelLeavesTheLaterOdometerAlone() {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let fill = FuelEntry(date: start.addingTimeInterval(-86400), odometerKm: 900, litres: 5, cost: 10, isFull: true)
        #expect(store.addFuel(fill, to: first.id))
        #expect(store.selectedBike?.odometerKm == 1000 && store.selectedBike?.odometerSetAt == start)
    }

    @Test func futureFillIsNotRecorded() {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        let fill = FuelEntry(date: .distantFuture, odometerKm: 1100, litres: 5, cost: 10, isFull: true)
        #expect(!store.addFuel(fill, to: first.id))
    }

    @Test func checkpointSurvivesAClockCorrection() {
        let store = GarageStore(directory: storage, now: start)
        #expect(store.addBike(bike()))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 60), now: start.addingTimeInterval(-600))
        let reopened = GarageStore(directory: storage, now: start)
        #expect((reopened.selectedBike?.odometerKm ?? 0) > 1000)
    }

    @Test func pastedReadingsAcceptLocalGroupingWhitespaceAndDigits() {
        let text = 12345.5.formatted(.number)
        #expect(GarageFormat.parse(" \(text)\n") == 12345.5)
        #expect(GarageFormat.parse("١٢٣") == 123)
        #expect(GarageFormat.parse("12km") == nil)
    }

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

    @Test func aMistypedFillCanBeCorrected() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        for (km, day) in [(1_100.0, 1.0), (13_000, 2)] {
            #expect(store.addFuel(FuelEntry(date: start.addingTimeInterval(day * 86_400), odometerKm: km, litres: 10, cost: 100, isFull: true), to: first.id))
        }
        var wrong = try #require(store.selectedBike?.fuelEntries.last)
        wrong.odometerKm = 1_300
        #expect(store.updateFuel(wrong, on: first.id))
        #expect(store.selectedBike?.odometerKm == 1_300 && store.selectedBike?.recentFuelAverage?.kilometresPerLitre == 20)
        var early = try #require(store.selectedBike?.fuelEntries.first)
        early.odometerKm = 1_301
        #expect(!store.updateFuel(early, on: first.id), "later than the next one")
        #expect(store.removeFuel(wrong.id, from: first.id))
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.selectedBike?.fuelEntries.map(\.odometerKm) == [1_100])
    }

    @Test func anOdometerSetByHandIsNotMovedByCorrectingAFill() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        #expect(store.addBike(first))
        #expect(store.addFuel(FuelEntry(date: start, odometerKm: 1_100, litres: 10, cost: 100, isFull: true), to: first.id))
        #expect(store.setOdometer(1_500, on: first.id, now: start.addingTimeInterval(60)))
        var entry = try #require(store.selectedBike?.fuelEntries.last)
        entry.odometerKm = 1_200
        #expect(store.updateFuel(entry, on: first.id) && store.selectedBike?.odometerKm == 1_500)
    }

    @Test func bikesCanBeRenamedAndDeleted() throws {
        let store = GarageStore(directory: storage, now: start), first = bike(), second = bike("Commuter")
        #expect(store.addBike(first) && store.addBike(second))
        #expect(store.renameBike(first.id, to: "Pulsar") && !store.renameBike(first.id, to: ""))
        #expect(store.selectedBike?.name == "Pulsar")
        for second in 0...5 { store.add(fix(Double(second) * 20, at: second), now: start.addingTimeInterval(Double(second))) }
        #expect(store.removeBike(first.id) && store.selectedBikeID == second.id)
        store.add(fix(0, at: 20), now: start.addingTimeInterval(20))
        let service = try #require(store.selectedBike?.serviceItems.first)
        #expect(store.removeService(service.id, from: second.id) && store.removeBike(second.id))
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes.isEmpty && reopened.selectedBikeID == nil && !reopened.isBlocked)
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

    @Test func forgettingADashboardDoesNotWaitForTheGarageToReopen() throws {
        let dashboard = UUID(), store = GarageStore(directory: storage, now: start)
        let linked = bike(linked: dashboard), unrelated = bike("Other", linked: UUID())
        #expect(store.addBike(linked))
        #expect(store.addBike(unrelated))
        let url = storage.appendingPathComponent("garage.json")
        let original = try Data(contentsOf: url)
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let h = RideHarness(storage: storage)
        h.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        #expect(h.model.garage.isBlocked && h.model.bike.rememberedBikeID == dashboard)
        h.model.forgetBike()
        #expect(h.model.bike.rememberedBikeID == nil && h.model.garage.isBlocked)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        let beforeReopen = try Data(contentsOf: url)
        #expect(beforeReopen == original)
        h.model.storageBecameAvailable()
        var unlinked = linked
        unlinked.linkedBikeID = nil
        #expect(!h.model.garage.isBlocked && h.model.bike.rememberedBikeID == nil)
        #expect(h.model.garage.bikes == [unlinked, unrelated] && h.model.garage.selectedBikeID == linked.id)
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes == [unlinked, unrelated] && reopened.selectedBikeID == linked.id)
    }

    @Test func forgettingWhileGarageIsLockedDefersUnlinkAcrossRelaunch() throws {
        let dashboard = UUID(), store = GarageStore(directory: storage, now: start)
        let linked = bike(linked: dashboard), unrelated = bike("Other", linked: UUID())
        #expect(store.addBike(linked))
        #expect(store.addBike(unrelated))
        let url = storage.appendingPathComponent("garage.json")
        let original = try Data(contentsOf: url)
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let first = RideHarness(storage: storage)
        first.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        #expect(first.model.garage.isBlocked && first.model.bike.rememberedBikeID == dashboard)
        first.model.forgetBike()
        #expect(first.model.bike.rememberedBikeID == nil && first.model.garage.isBlocked)
        let relaunched = RideHarness(storage: storage, defaults: first.defaults)
        #expect(relaunched.model.garage.isBlocked && relaunched.model.bike.rememberedBikeID == nil)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        let beforeReopen = try Data(contentsOf: url)
        #expect(beforeReopen == original)
        relaunched.model.storageBecameAvailable()
        var unlinked = linked
        unlinked.linkedBikeID = nil
        #expect(!relaunched.model.garage.isBlocked && relaunched.model.bike.rememberedBikeID == nil)
        #expect(relaunched.model.garage.bikes == [unlinked, unrelated] && relaunched.model.garage.selectedBikeID == linked.id)
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes == [unlinked, unrelated] && reopened.selectedBikeID == linked.id)
    }

    @Test func forgettingWithADamagedGarageDefersUnlinkAcrossRelaunch() throws {
        let dashboard = UUID(), store = GarageStore(directory: storage, now: start)
        let linked = bike(linked: dashboard), unrelated = bike("Other", linked: UUID())
        #expect(store.addBike(linked))
        #expect(store.addBike(unrelated))
        let url = storage.appendingPathComponent("garage.json")
        let original = try Data(contentsOf: url), damaged = Data("damaged garage".utf8)
        try damaged.write(to: url, options: .atomic)
        let first = RideHarness(storage: storage)
        first.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        #expect(first.model.garage.isBlocked && first.model.garage.isDiscardable)
        #expect(first.model.bike.rememberedBikeID == dashboard)
        first.model.forgetBike()
        #expect(first.model.bike.rememberedBikeID == nil && first.model.garage.isBlocked)
        let afterForget = try Data(contentsOf: url)
        #expect(afterForget == damaged)
        let stillDamaged = RideHarness(storage: storage, defaults: first.defaults)
        #expect(stillDamaged.model.garage.isBlocked && stillDamaged.model.bike.rememberedBikeID == nil)
        let afterRelaunch = try Data(contentsOf: url)
        #expect(afterRelaunch == damaged)
        try original.write(to: url, options: .atomic)
        let repaired = RideHarness(storage: storage, defaults: first.defaults)
        var unlinked = linked
        unlinked.linkedBikeID = nil
        #expect(!repaired.model.garage.isBlocked && repaired.model.bike.rememberedBikeID == nil)
        #expect(repaired.model.garage.bikes == [unlinked, unrelated] && repaired.model.garage.selectedBikeID == linked.id)
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes == [unlinked, unrelated] && reopened.selectedBikeID == linked.id)
    }

    @Test func forgettingSucceedsWhenTheGarageWriteFails() throws {
        let dashboard = UUID(), linked = bike(linked: dashboard), unrelated = bike("Other", linked: UUID())
        let h = RideHarness(storage: storage)
        #expect(h.model.garage.addBike(linked) && h.model.garage.addBike(unrelated))
        h.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        let url = storage.appendingPathComponent("garage.json"), backup = storage.appendingPathComponent("garage-copy.json")
        let original = try Data(contentsOf: url)
        try original.write(to: backup, options: .atomic)
        try FileManager.default.removeItem(at: url)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: false)
        defer {
            if let bytes = try? Data(contentsOf: backup) {
                try? FileManager.default.removeItem(at: url)
                try? bytes.write(to: url, options: .atomic)
            }
        }
        #expect(!h.model.garage.isBlocked && h.model.bike.rememberedBikeID == dashboard)
        h.model.forgetBike()
        #expect(h.model.bike.rememberedBikeID == nil && h.model.garage.bikes == [linked, unrelated])
        #expect(h.model.garage.problem != nil)
        let afterFailure = try Data(contentsOf: backup)
        #expect(afterFailure == original)
        try FileManager.default.removeItem(at: url)
        try original.write(to: url, options: .atomic)
        try FileManager.default.removeItem(at: backup)
        let relaunched = RideHarness(storage: storage, defaults: h.defaults)
        var unlinked = linked
        unlinked.linkedBikeID = nil
        #expect(relaunched.model.bike.rememberedBikeID == nil)
        #expect(relaunched.model.garage.bikes == [unlinked, unrelated] && relaunched.model.garage.selectedBikeID == linked.id)
    }

    @Test func multipleForgottenDashboardsAreUnlinkedAfterRelaunch() throws {
        let firstID = UUID(), secondID = UUID(), unknownID = UUID()
        let first = bike("First", linked: firstID), second = bike("Second", linked: secondID)
        let unrelated = bike("Other", linked: UUID()), store = GarageStore(directory: storage, now: start)
        #expect(store.addBike(first) && store.addBike(second) && store.addBike(unrelated))
        let url = storage.appendingPathComponent("garage.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let h = RideHarness(storage: storage)
        #expect(h.model.garage.isBlocked)
        for id in [firstID, secondID, unknownID] {
            h.model.bike.select(DiscoveredBike(id: id, name: "Tourer", rssi: 0))
            #expect(h.model.bike.rememberedBikeID == id)
            h.model.forgetBike()
            #expect(h.model.bike.rememberedBikeID == nil)
        }
        let relaunched = RideHarness(storage: storage, defaults: h.defaults)
        #expect(relaunched.model.garage.isBlocked)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        relaunched.model.storageBecameAvailable()
        var firstUnlinked = first, secondUnlinked = second
        firstUnlinked.linkedBikeID = nil
        secondUnlinked.linkedBikeID = nil
        #expect(relaunched.model.garage.bikes == [firstUnlinked, secondUnlinked, unrelated])
        let newFirst = bike("New First", linked: firstID), newUnknown = bike("New Unknown", linked: unknownID)
        #expect(relaunched.model.garage.addBike(newFirst) && relaunched.model.garage.addBike(newUnknown))
        let again = RideHarness(storage: storage, defaults: h.defaults)
        #expect(again.model.garage.bikes == [firstUnlinked, secondUnlinked, unrelated, newFirst, newUnknown])
    }

    @Test func failedUnlinksSurviveRelaunchAndApplyBeforeTheNextSave() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = GarageWrites(), io = RecordIO(write: { try writes.write($0, to: $1) }, excludeFromBackup: { _ in })
        let firstID = UUID(), secondID = UUID()
        let first = bike("First", linked: firstID), second = bike("Second", linked: secondID)
        let unrelated = bike("Other", linked: UUID())
        let store = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(store.addBike(first) && store.addBike(second) && store.addBike(unrelated))
        let url = storage.appendingPathComponent("garage.json"), original = try Data(contentsOf: url)
        writes.setFailing(true)
        store.forgetDashboard(firstID)
        store.forgetDashboard(secondID)
        #expect(store.bikes == [first, second, unrelated])
        let afterFailure = try Data(contentsOf: url)
        #expect(afterFailure == original)
        let relaunched = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(relaunched.bikes == [first, second, unrelated])
        let afterRelaunch = try Data(contentsOf: url)
        #expect(afterRelaunch == original)
        writes.setFailing(false)
        let newFirst = bike("New First", linked: firstID)
        #expect(relaunched.addBike(newFirst))
        var firstUnlinked = first, secondUnlinked = second
        firstUnlinked.linkedBikeID = nil
        secondUnlinked.linkedBikeID = nil
        #expect(relaunched.bikes == [firstUnlinked, secondUnlinked, unrelated, newFirst])
        let again = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(again.bikes == [firstUnlinked, secondUnlinked, unrelated, newFirst])
    }

    @Test func failedUnlinkIsRetriedWhenTheGarageReopens() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = GarageWrites(), io = RecordIO(write: { try writes.write($0, to: $1) }, excludeFromBackup: { _ in })
        let dashboard = UUID(), linked = bike(linked: dashboard), unrelated = bike("Other", linked: UUID())
        let store = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(store.addBike(linked) && store.addBike(unrelated))
        writes.setFailing(true)
        store.forgetDashboard(dashboard)
        #expect(store.bikes == [linked, unrelated])
        writes.setFailing(false)
        store.reopen()
        var unlinked = linked
        unlinked.linkedBikeID = nil
        #expect(store.bikes == [unlinked, unrelated] && store.selectedBikeID == linked.id)
        let reopened = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(reopened.bikes == [unlinked, unrelated] && reopened.selectedBikeID == linked.id)
        let again = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(again.bikes == [unlinked, unrelated])
    }

    @Test func failedUnlinkAndCheckpointRecoverWithoutLosingDistance() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = GarageWrites(), io = RecordIO(write: { try writes.write($0, to: $1) }, excludeFromBackup: { _ in })
        let dashboard = UUID(), linked = bike(linked: dashboard)
        let store = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(store.addBike(linked))
        store.add(fix(0, at: 0), now: start)
        store.add(fix(100, at: 60), now: start.addingTimeInterval(60))
        writes.setFailing(true)
        store.forgetDashboard(dashboard)
        #expect(store.bikes == [linked])
        let reopened = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(reopened.isBlocked && reopened.bikes == [linked])
        writes.setFailing(false)
        reopened.reopen()
        let reading = try #require(reopened.bikes.first?.odometerKm)
        #expect(!reopened.isBlocked && abs(reading - 1_000.1) < 0.002)
        #expect(reopened.bikes.first?.linkedBikeID == nil)
        let again = GarageStore(directory: storage, now: start, defaults: defaults, io: io)
        #expect(again.bikes.first?.odometerKm == reading && again.bikes.first?.linkedBikeID == nil)
    }

    @Test func forgettingADashboardDoesNotCreateAnUnusedGarage() {
        let h = RideHarness(storage: storage), dashboard = UUID()
        let url = storage.appendingPathComponent("garage.json")
        #expect(!FileManager.default.fileExists(atPath: url.path))
        h.model.bike.select(DiscoveredBike(id: dashboard, name: "Tourer", rssi: 0))
        #expect(h.model.bike.rememberedBikeID == dashboard)
        h.model.forgetBike()
        #expect(h.model.bike.rememberedBikeID == nil)
        #expect(!FileManager.default.fileExists(atPath: url.path))
    }

    @Test func unlinkingAnUnusedGarageDoesNotWrite() {
        let writes = GarageWriteCounter()
        let io = RecordIO(write: { _, _ in writes.increment() }, excludeFromBackup: { _ in })
        let store = GarageStore(directory: storage, now: start, io: io)
        #expect(!store.isBlocked && store.bikes.isEmpty)
        #expect(store.unlinkDashboard(UUID()))
        #expect(writes.count == 0)
    }

    @Test func unlinkingAnUnrelatedDashboardDoesNotWrite() {
        let writes = GarageWriteCounter()
        let io = RecordIO(write: { _, _ in writes.increment() }, excludeFromBackup: { _ in })
        let store = GarageStore(directory: storage, now: start, io: io), first = bike(linked: UUID())
        #expect(store.addBike(first))
        #expect(writes.count == 1)
        #expect(store.unlinkDashboard(UUID()))
        #expect(writes.count == 1 && store.bikes == [first])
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

    @Test func suggestedServicesStayUnknownUntilTheRiderRecordsABaseline() throws {
        let store = GarageStore(directory: storage, now: start), first = bike()
        let service = try #require(first.serviceItems.first)
        #expect(store.addBike(first, baselineConfirmed: false))
        let future = start.addingTimeInterval(400 * 86_400)
        #expect(!store.isServiceBaselineKnown(service.id) && store.dueCount(now: future) == 0)
        let reopened = GarageStore(directory: storage, now: start)
        #expect(reopened.bikes == [first] && !reopened.isServiceBaselineKnown(service.id))
        #expect(!reopened.completeService(service.id, on: first.id, now: start, odometer: .nan))
        #expect(!reopened.isServiceBaselineKnown(service.id))
        let done = start.addingTimeInterval(-86_400)
        #expect(reopened.completeService(service.id, on: first.id, now: done, odometer: 850))
        let saved = try #require(reopened.bikes.first?.serviceItems.first)
        #expect(saved.lastDoneAt == done && saved.lastDoneKm == 850)
        #expect(reopened.setOdometer(1_400, on: first.id, now: start))
        let again = GarageStore(directory: storage, now: start)
        #expect(again.isServiceBaselineKnown(service.id) && again.dueCount(now: future) == 1)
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
