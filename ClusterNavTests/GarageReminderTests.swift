import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct GarageReminderTests {
    @Test func aFullNotificationQueueDoesNotDisplaceOtherRemindersAndRecovers() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .tyrePressure, everyDays: 14, lastDoneKm: 1000, lastDoneAt: start)
        #expect(store.addBike(bike(item)))
        for index in 0..<64 {
            let id = "other.\(index)"
            scheduler.requests[id] = ReminderRequest(id: id, title: "", body: "", fireAt: start, passive: true)
        }
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        #expect(scheduler.requests.count == 64 && reminders.problem != nil)
        scheduler.cancel(["other.0"])
        await reminders.refreshDates(now: start)
        #expect(scheduler.requests.count == 64 && reminders.problem == nil)
    }

    private let storage = TestStorage.directory()
    private let defaults = UserDefaults(suiteName: "garage-reminders-\(UUID())")!
    private let start = Date(timeIntervalSince1970: 1_700_000_000)

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar
    }

    private func bike(_ item: ServiceItem) -> GarageBike {
        GarageBike(name: "Tourer", odometerKm: 1_000, odometerSetAt: start, serviceItems: [item])
    }

    private func fix(_ metres: Double, second: Int) -> LocationFix {
        LocationFix(coordinate: Coordinate(latitude: 12.97 + metres / 111_111, longitude: 77.59)!,
                    horizontalAccuracy: 3, observedAt: MonotonicInstant(offset: .seconds(second)))
    }

    /// Notification permission is asked only when the rider turns reminders on.
    @Test func remindersAreOptInAndRespectDenial() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        #expect(!reminders.enabled && scheduler.permissionRequests == 0)
        scheduler.permissionGranted = false
        await reminders.setEnabled(true, now: start)
        #expect(!reminders.enabled && scheduler.permissionRequests == 1 && scheduler.requests.isEmpty)
    }

    /// A date reminder is local, passive and scheduled for nine on the due day.
    @Test func dateRemindersUseTheDueDayAtNine() async throws {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .tyrePressure, everyDays: 14, lastDoneKm: 1_000, lastDoneAt: start)
        let first = bike(item)
        #expect(store.addBike(first))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        let id = "garage.\(first.id.uuidString).\(item.id.uuidString)"
        let request = try #require(scheduler.requests[id])
        let due = try #require(calendar.date(byAdding: .day, value: 14, to: start))
        let expected = try #require(calendar.date(bySettingHour: 9, minute: 0, second: 0, of: due))
        #expect(request.fireAt == expected && request.passive)
    }

    /// Distance reminders wait for the ride to end, even when the limit is crossed earlier.
    @Test func distanceReminderWaitsUntilTheRideEnds() async throws {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .chainLube, everyKm: 0.05, lastDoneKm: 1_000, lastDoneAt: start)
        let first = bike(item)
        #expect(store.addBike(first))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        reminders.beginRide()
        store.add(fix(0, second: 0), now: start)
        store.add(fix(100, second: 10), now: start.addingTimeInterval(10))
        #expect(store.flush() && scheduler.requests.isEmpty)
        await reminders.endRide(now: start.addingTimeInterval(20))
        let request = try #require(scheduler.requests["garage.\(first.id.uuidString).\(item.id.uuidString).distance"])
        #expect(request.fireAt == start.addingTimeInterval(80) && request.passive)
    }

    /// Ending a ride starts the distance reminder without another caller.
    @Test func rideEndHookSchedulesTheDistanceReminder() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .chainLube, everyKm: 0.05, lastDoneKm: 1_000, lastDoneAt: start)
        #expect(store.addBike(bike(item)))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        reminders.beginRide()
        store.add(fix(0, second: 0), now: start)
        store.add(fix(100, second: 10), now: start.addingTimeInterval(10))
        #expect(store.flush())
        scheduler.holdsSchedule = true
        reminders.finishRide(now: start.addingTimeInterval(20))
        await scheduler.waitForSchedule()
        scheduler.releaseSchedule()
        await scheduler.waitForCompletion()
        #expect(scheduler.requests.count == 1)
    }

    /// A service with both kinds of interval needs both pending reminders.
    @Test func dateAndDistanceRemindersDoNotReplaceEachOther() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .engineOil, everyKm: 0.05, everyDays: 14, lastDoneKm: 1_000, lastDoneAt: start)
        let first = bike(item)
        #expect(store.addBike(first))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        reminders.beginRide()
        store.add(fix(0, second: 0), now: start)
        store.add(fix(100, second: 10), now: start.addingTimeInterval(10))
        #expect(store.flush())
        await reminders.endRide(now: start.addingTimeInterval(20))
        let base = "garage.\(first.id.uuidString).\(item.id.uuidString)"
        #expect(scheduler.requests[base] != nil && scheduler.requests[base + ".distance"] != nil)
    }

    /// Temporarily unreadable garage data is not a reason to remove scheduled reminders.
    @Test func lockedGarageDoesNotCancelItsReminders() async throws {
        let store = GarageStore(directory: storage, now: start), first = bike(ServiceItem(kind: .tyrePressure, everyDays: 14,
                                                                                           lastDoneKm: 1_000, lastDoneAt: start))
        #expect(store.addBike(first))
        let url = storage.appendingPathComponent("garage.json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: url.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path) }
        let blocked = GarageStore(directory: storage, now: start), scheduler = FakeReminderScheduler()
        let id = "garage.saved.reminder"
        scheduler.requests[id] = ReminderRequest(id: id, title: "", body: "", fireAt: start, passive: true)
        let reminders = GarageReminders(store: blocked, scheduler: scheduler, defaults: defaults, calendar: calendar)
        #expect(blocked.isBlocked)
        await reminders.setEnabled(true, now: start)
        #expect(scheduler.requests[id] != nil)
    }

    /// A due item is shown while choosing, but never on the active ride screen.
    @Test func rideReminderIsHiddenDuringNavigation() {
        let h = RideHarness()
        let item = ServiceItem(kind: .chainLube, everyKm: 100, lastDoneKm: 900, lastDoneAt: start)
        #expect(h.model.garage.addBike(bike(item)))
        #expect(h.model.showsGarageDueOnRide)
        h.startRide()
        #expect(!h.model.showsGarageDueOnRide)
    }

    /// Turning service reminders off leaves unrelated document reminders alone.
    @Test func turningRemindersOffCancelsOnlyGarageRequests() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .tyrePressure, everyDays: 14, lastDoneKm: 1_000, lastDoneAt: start)
        #expect(store.addBike(bike(item)))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        await reminders.setEnabled(true, now: start)
        scheduler.requests["vault.example.expiry"] = ReminderRequest(id: "vault.example.expiry", title: "", body: "", fireAt: start, passive: true)
        scheduler.deliveredIDs = Array(scheduler.requests.keys)
        await reminders.setEnabled(false, now: start)
        #expect(scheduler.requests.keys.sorted() == ["vault.example.expiry"])
        #expect(scheduler.deliveredIDs == ["vault.example.expiry"])
    }

    /// Turning reminders off also cancels a request still being scheduled.
    @Test func turningOffWaitsForAnInFlightRequest() async {
        let scheduler = FakeReminderScheduler(), store = GarageStore(directory: storage, now: start)
        let item = ServiceItem(kind: .tyrePressure, everyDays: 14, lastDoneKm: 1_000, lastDoneAt: start)
        #expect(store.addBike(bike(item)))
        let reminders = GarageReminders(store: store, scheduler: scheduler, defaults: defaults, calendar: calendar)
        scheduler.holdsSchedule = true
        let enabling = Task { await reminders.setEnabled(true, now: start) }
        await scheduler.waitForSchedule()
        let disabling = Task { await reminders.setEnabled(false, now: start) }
        while reminders.enabled { await Task.yield() }
        scheduler.releaseSchedule()
        await enabling.value
        await disabling.value
        #expect(scheduler.requests.isEmpty && !reminders.enabled)
    }
}
