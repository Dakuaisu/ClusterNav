import Foundation
import Observation
import RideCore
import UIKit

@MainActor
@Observable
final class GarageReminders {
    private static let enabledKey = "garageRemindersEnabled"
    private(set) var enabled: Bool
    private(set) var problem: String?

    @ObservationIgnored private let store: GarageStore
    @ObservationIgnored private let scheduler: any ReminderScheduler
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let calendar: Calendar
    @ObservationIgnored private var rideStart: [UUID: Double]?
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    @ObservationIgnored private var revision = 0
    @ObservationIgnored private var inFlight = 0
    @ObservationIgnored private var waiters: [CheckedContinuation<Void, Never>] = []

    init(store: GarageStore, scheduler: any ReminderScheduler, defaults: UserDefaults, calendar: Calendar = .autoupdatingCurrent) {
        self.store = store
        self.scheduler = scheduler
        self.defaults = defaults
        self.calendar = calendar
        enabled = defaults.bool(forKey: Self.enabledKey)
    }

    func setEnabled(_ on: Bool, now: Date) async {
        revision += 1
        let current = revision
        if on, !enabled {
            let allowed = await scheduler.requestPermission()
            guard revision == current else { return }
            if !allowed {
                problem = "Allow notifications in Settings to use service reminders."
                return
            }
        }
        enabled = on
        defaults.set(on, forKey: Self.enabledKey)
        problem = nil
        refreshTask?.cancel()
        if on {
            await refreshDates(now: now)
        } else {
            await waitForScheduling()
            let identifiers = await scheduler.pending().filter { $0.hasPrefix("garage.") }
            let delivered = await scheduler.delivered().filter { $0.hasPrefix("garage.") }
            if revision == current, !enabled {
                scheduler.cancel(identifiers)
                scheduler.removeDelivered(delivered)
            }
        }
    }

    func refreshSoon(now: Date) {
        guard enabled else { return }
        refreshTask?.cancel()
        refreshTask = Task { await refreshDates(now: now) }
    }

    func refreshDates(now: Date) async {
        guard enabled, !store.isBlocked else { return }
        var requests: [ReminderRequest] = []
        var keep: Set<String> = []
        for bike in store.bikes {
            for item in bike.serviceItems {
                guard store.isServiceBaselineKnown(item.id) else { continue }
                let id = Self.identifier(bike.id, item.id)
                if let interval = item.everyKm, interval > 0,
                   (store.estimatedOdometer(for: bike.id) ?? bike.odometerKm) >= item.lastDoneKm + interval {
                    keep.insert(id + ".distance")
                }
                guard let days = item.everyDays, days > 0,
                      let day = calendar.date(byAdding: .day, value: days, to: item.lastDoneAt),
                      let due = calendar.date(bySettingHour: 9, minute: 0, second: 0, of: day), due > now else { continue }
                keep.insert(id)
                requests.append(ReminderRequest(id: id, title: "Service due", body: "\(bike.name): \(item.kind.title) is due.",
                                                fireAt: due, passive: true))
            }
        }
        await waitForScheduling()
        guard enabled, !store.isBlocked, !Task.isCancelled else { return }
        let pending = await scheduler.pending()
        let delivered = await scheduler.delivered()
        guard enabled, !Task.isCancelled else { return }
        problem = nil
        scheduler.cancel(pending.filter { $0.hasPrefix("garage.") && !keep.contains($0) })
        scheduler.removeDelivered(delivered.filter { $0.hasPrefix("garage.") && !($0.hasSuffix(".distance") && keep.contains($0)) })
        for request in requests.sorted(by: { $0.fireAt < $1.fireAt }) {
            guard enabled, !Task.isCancelled else { return }
            await schedule(request)
        }
    }

    func beginRide() {
        guard rideStart == nil else { return }
        rideStart = Dictionary(uniqueKeysWithValues: store.bikes.map { ($0.id, store.estimatedOdometer(for: $0.id) ?? $0.odometerKm) })
    }

    func endRide(now: Date) async {
        let start = rideStart ?? [:]
        rideStart = nil
        await scheduleDistance(start, now: now)
    }

    func finishRide(now: Date) {
        let start = rideStart ?? [:]
        rideStart = nil
        guard enabled, !start.isEmpty else { return }
        let background = ReminderBackgroundTime()
        Task {
            await scheduleDistance(start, now: now)
            background.end()
        }
    }

    private func scheduleDistance(_ start: [UUID: Double], now: Date) async {
        guard enabled else { return }
        for bike in store.bikes {
            guard let before = start[bike.id], let after = store.estimatedOdometer(for: bike.id) else { continue }
            for item in bike.serviceItems {
                guard store.isServiceBaselineKnown(item.id) else { continue }
                guard let interval = item.everyKm, interval > 0 else { continue }
                let due = item.lastDoneKm + interval
                guard before < due, after >= due else { continue }
                let id = Self.identifier(bike.id, item.id) + ".distance"
                let request = ReminderRequest(id: id, title: "Service due", body: "\(bike.name): \(item.kind.title) is due.",
                                              fireAt: now.addingTimeInterval(60), passive: true)
                await schedule(request)
            }
        }
    }

    private func schedule(_ request: ReminderRequest) async {
        while inFlight > 0 {
            await waitForScheduling()
            guard enabled, !Task.isCancelled else { return }
        }
        guard enabled, !Task.isCancelled else { return }
        inFlight += 1
        defer {
            inFlight -= 1
            if inFlight == 0 {
                let ready = waiters
                waiters.removeAll()
                for waiter in ready { waiter.resume() }
            }
        }
        do { try await scheduler.scheduleIfSpace(request) }
        catch { if enabled { problem = "Couldn't schedule a service reminder." } }
    }

    private func waitForScheduling() async {
        guard inFlight > 0 else { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    static func identifier(_ bike: UUID, _ item: UUID) -> String { "garage.\(bike.uuidString).\(item.uuidString)" }
}

@MainActor
private final class ReminderBackgroundTime {
    private var task = UIBackgroundTaskIdentifier.invalid

    init() {
        task = UIApplication.shared.beginBackgroundTask(withName: "Schedule service reminders") { [weak self] in self?.end() }
    }

    func end() {
        guard task != .invalid else { return }
        let finished = task
        task = .invalid
        UIApplication.shared.endBackgroundTask(finished)
    }
}
