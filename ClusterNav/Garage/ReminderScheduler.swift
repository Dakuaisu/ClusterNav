import Foundation
import UserNotifications

struct ReminderRequest: Sendable, Equatable {
    let id: String
    let title: String
    let body: String
    let fireAt: Date
    let passive: Bool
}

@MainActor
protocol ReminderScheduler {
    func requestPermission() async -> Bool
    func schedule(_ request: ReminderRequest) async throws
    func cancel(_ identifiers: [String])
    func pending() async -> [String]
    func delivered() async -> [String]
    func removeDelivered(_ identifiers: [String])
}

extension ReminderScheduler {
    func delivered() async -> [String] { [] }
    func removeDelivered(_ identifiers: [String]) {}

    func scheduleIfSpace(_ request: ReminderRequest) async throws {
        try await ReminderBudget.schedule(request, using: self)
    }
}

@MainActor
private enum ReminderBudget {
    enum Failure: Error { case full }
    private static var previous: Task<Void, Error>?

    static func schedule(_ request: ReminderRequest, using scheduler: any ReminderScheduler) async throws {
        let next = Task { [previous] in
            _ = await previous?.result
            let pending = await scheduler.pending()
            guard pending.count < 64 || pending.contains(request.id) else { throw Failure.full }
            try await scheduler.schedule(request)
        }
        previous = next
        try await next.value
    }
}

@MainActor
struct SystemReminderScheduler: ReminderScheduler {
    func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])) ?? false
    }

    func schedule(_ request: ReminderRequest) async throws {
        let content = UNMutableNotificationContent()
        content.title = request.title
        content.body = request.body
        content.interruptionLevel = request.passive ? .passive : .active
        let parts = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: request.fireAt)
        let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
        try await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: request.id, content: content, trigger: trigger))
    }

    func cancel(_ identifiers: [String]) {
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: identifiers)
    }

    func pending() async -> [String] {
        await UNUserNotificationCenter.current().pendingNotificationRequests().map(\.identifier)
    }

    func delivered() async -> [String] {
        await UNUserNotificationCenter.current().deliveredNotifications().map(\.request.identifier)
    }

    func removeDelivered(_ identifiers: [String]) {
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: identifiers)
    }
}
