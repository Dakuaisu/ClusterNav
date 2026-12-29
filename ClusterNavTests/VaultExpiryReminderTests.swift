import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct VaultExpiryReminderTests {
    private let now = Date(timeIntervalSince1970: 1_735_689_600)
    private let day: TimeInterval = 86_400

    private func fixture() -> (DocumentVault, VaultExpiryReminders, FakeReminderScheduler) {
        let scheduler = FakeReminderScheduler()
        let defaults = UserDefaults(suiteName: "vault-reminders-\(UUID().uuidString)")!
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let reminders = VaultExpiryReminders(scheduler: scheduler, defaults: defaults, calendar: calendar, now: { now })
        let vault = DocumentVault(directory: TestStorage.directory(), keys: FakeVaultKeyStore(),
                                  timers: ManualRideTimers(clock: ManualClock(wallNow: now)), reminders: reminders)
        return (vault, reminders, scheduler)
    }

    private func save(in vault: DocumentVault, days: Int) throws -> VaultDocument {
        try vault.add(Data([4, 8]), kind: .insurance, title: "Private policy title",
                      expiry: now + Double(days) * day + 43_200, contentType: .pdf, now: now)
    }

    /// A saved document can remind while locked without showing its title.
    @Test func bothExpiryDaysAreScheduledPrivately() async throws {
        let (vault, reminders, scheduler) = fixture()
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(scheduler.permissionRequests == 0)
        await vault.setExpiryReminders(true)
        let item = try save(in: vault, days: 30)
        vault.lock()
        await reminders.settle()

        let id = "vault.\(item.id.uuidString.lowercased()).expiry"
        let advance = try #require(scheduler.requests[id + ".advance"])
        let due = try #require(scheduler.requests[id])
        #expect(advance.fireAt == now + 15 * day + 32_400)
        #expect(due.fireAt == now + 30 * day + 32_400)
        #expect(advance.title == "Insurance" && advance.body == "Expires in 15 days.")
        #expect(due.title == "Insurance" && due.body == "Expires today.")
        #expect(advance.passive && due.passive && vault.documents.isEmpty && scheduler.permissionRequests == 1)
    }

    /// Denial does not enable reminders that could appear outside the vault.
    @Test func notificationPermissionIsExplicitAndDenialIsRespected() async throws {
        let (vault, reminders, scheduler) = fixture()
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try save(in: vault, days: 30)
        #expect(scheduler.permissionRequests == 0 && scheduler.requests.isEmpty)
        scheduler.permissionGranted = false
        await vault.setExpiryReminders(true)
        await reminders.settle()
        #expect(!reminders.enabled && scheduler.permissionRequests == 1 && scheduler.requests.isEmpty)
    }

    /// Moving an expiry replaces the same requests; removing it cancels both.
    @Test func changesReconcileTheSameReminderIdentifiers() async throws {
        let (vault, reminders, scheduler) = fixture()
        #expect(await vault.unlock(reason: "Open documents"))
        await vault.setExpiryReminders(true)
        let item = try save(in: vault, days: 30)
        await reminders.settle()
        let original = Set(scheduler.requests.keys)
        #expect(original.count == 2)

        try vault.update(item.id, kind: .puc, title: "Private edit", expiry: now + 35 * day)
        await reminders.settle()
        #expect(Set(scheduler.requests.keys) == original)
        #expect(scheduler.requests.values.allSatisfy { $0.title == "PUC" })
        #expect(Set(scheduler.requests.values.map(\.fireAt)) == [now + 20 * day + 32_400, now + 35 * day + 32_400])
        try vault.update(item.id, kind: .puc, title: "Private edit", expiry: nil)
        await reminders.settle()
        #expect(scheduler.requests.isEmpty)
    }

    /// An older schedule operation cannot restore a deleted document's reminder.
    @Test func deletingADocumentWaitsOutAnInFlightSchedule() async throws {
        let (vault, reminders, scheduler) = fixture()
        #expect(await vault.unlock(reason: "Open documents"))
        await vault.setExpiryReminders(true)
        scheduler.holdsSchedule = true
        let item = try save(in: vault, days: 30)
        await scheduler.waitForSchedule()
        try vault.delete(item.id)
        scheduler.holdsSchedule = false
        scheduler.releaseSchedule()
        await reminders.settle()
        #expect(scheduler.requests.isEmpty && vault.documents.isEmpty)
    }

    /// Bulk deletion removes this vault's notifications without touching service notices.
    @Test func deletingAllCancelsPendingAndDeliveredVaultReminders() async throws {
        let (vault, reminders, scheduler) = fixture()
        #expect(await vault.unlock(reason: "Open documents"))
        await vault.setExpiryReminders(true)
        _ = try save(in: vault, days: 30)
        await reminders.settle()
        #expect(scheduler.requests.count == 2)
        let service = ReminderRequest(id: "garage.bike.oil", title: "Service", body: "Oil", fireAt: now + day, passive: true)
        scheduler.deliveredIDs = Array(scheduler.requests.keys) + [service.id]
        try await scheduler.schedule(service)
        vault.lock()

        try await vault.deleteAll()
        #expect(scheduler.requests == [service.id: service])
        #expect(scheduler.deliveredIDs == [service.id])
    }
}
