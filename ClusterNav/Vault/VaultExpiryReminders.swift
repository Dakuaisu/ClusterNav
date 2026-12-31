import Foundation
import Observation

@MainActor
@Observable
final class VaultExpiryReminders {
    private static let setting = "vaultExpiryReminders"
    private static let prefix = "vault."

    private(set) var enabled: Bool
    private(set) var problem: String?
    @ObservationIgnored private let scheduler: any ReminderScheduler
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let calendar: Calendar
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private var preferenceRevision = 0
    @ObservationIgnored private var scheduleRevision = 0
    @ObservationIgnored private var work: Task<Void, Never>?

    init(scheduler: any ReminderScheduler, defaults: UserDefaults, calendar: Calendar = .autoupdatingCurrent,
         now: @escaping @MainActor () -> Date) {
        self.scheduler = scheduler
        self.defaults = defaults
        self.calendar = calendar
        self.now = now
        enabled = defaults.bool(forKey: Self.setting)
    }

    func setEnabled(_ on: Bool) async {
        preferenceRevision += 1
        let revision = preferenceRevision
        problem = nil
        if on, !enabled {
            let allowed = await scheduler.requestPermission()
            guard revision == preferenceRevision else { return }
            guard allowed else {
                problem = "Allow notifications in Settings to receive expiry reminders."
                return
            }
        }
        enabled = on
        defaults.set(on, forKey: Self.setting)
        if !on { await cancelAll() }
    }

    func refresh(_ documents: [VaultDocument]) {
        guard enabled else { return }
        let currentTime = now()
        enqueue(documents.flatMap { requests(for: $0, after: currentTime) })
    }

    func cancelAll() async { await enqueue([]).value }

    func settle() async { await work?.value }

    private func requests(for document: VaultDocument, after currentTime: Date) -> [ReminderRequest] {
        guard let expiry = document.expiry else { return [] }
        let base = "\(Self.prefix)\(document.id.uuidString.lowercased()).expiry"
        let notices = [(15, ".advance", "Expires in 15 days."), (0, "", "Expires today.")]
        return notices.compactMap { days, suffix, body in
            guard let day = calendar.date(byAdding: .day, value: -days, to: calendar.startOfDay(for: expiry)),
                  let fireAt = calendar.date(bySettingHour: 9, minute: 0, second: 0, of: day), fireAt > currentTime else {
                return nil
            }
            return ReminderRequest(id: base + suffix, title: document.kind.title, body: body, fireAt: fireAt, passive: true)
        }
    }

    @discardableResult
    private func enqueue(_ requests: [ReminderRequest]) -> Task<Void, Never> {
        scheduleRevision += 1
        let revision = scheduleRevision
        let previous = work
        let next = Task { @MainActor [weak self] in
            await previous?.value
            guard let self, revision == self.scheduleRevision else { return }
            await self.apply(requests, revision: revision)
        }
        work = next
        return next
    }

    private func apply(_ requests: [ReminderRequest], revision: Int) async {
        let keep = Set(requests.map(\.id))
        let pending = await scheduler.pending()
        let delivered = await scheduler.delivered()
        guard revision == scheduleRevision else { return }
        let obsolete = Set(pending + delivered).filter { $0.hasPrefix(Self.prefix) && !keep.contains($0) }
        if !obsolete.isEmpty {
            let identifiers = Array(obsolete)
            scheduler.cancel(identifiers)
            scheduler.removeDelivered(identifiers)
        }
        for request in requests.sorted(by: { $0.fireAt < $1.fireAt }) {
            guard revision == scheduleRevision else { return }
            do { try await scheduler.schedule(request) }
            catch {
                if revision == scheduleRevision { problem = "An expiry reminder couldn't be scheduled." }
            }
        }
    }
}
