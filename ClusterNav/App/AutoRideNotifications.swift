import Foundation
import UserNotifications

@MainActor
final class SystemAutoRideNotices: AutoRideNotices {
    nonisolated static let category = "AUTO_RIDE"
    nonisolated static let endAction = "AUTO_RIDE_END"
    private static let identifier = "autoride"

    var onEnd: (() -> Void)?
    private let center = UNUserNotificationCenter.current()
    private var generation = 0

    /// The app has one notification delegate, which the crash alert owns.
    init(sharing crash: SystemCrashNotifications) {
        crash.onOtherAction = { [weak self] in if $0 == Self.endAction { self?.onEnd?() } }
    }

    func requestPermission() { center.requestAuthorization(options: [.alert]) { _, _ in } }

    func rideStarted() {
        post(title: "Just ride started", body: "Your bike connected and you set off. It ends by itself 3 minutes after the bike is switched off.",
             category: Self.category)
    }

    func rideEnded() {
        post(title: "Just ride ended", body: "The bike has been off for 3 minutes.", category: "")
    }

    func clear() {
        generation += 1
        center.removePendingNotificationRequests(withIdentifiers: [Self.identifier])
        center.removeDeliveredNotifications(withIdentifiers: [Self.identifier])
    }

    private func post(title: String, body: String, category: String) {
        let identifier = Self.identifier
        generation += 1
        AppNotificationCategories.register { [weak self, generation] in
            Task { @MainActor in
                guard let self, generation == self.generation else { return }
                let content = UNMutableNotificationContent()
                (content.title, content.body, content.categoryIdentifier) = (title, body, category)
                self.center.add(UNNotificationRequest(identifier: identifier, content: content, trigger: nil), withCompletionHandler: nil)
            }
        }
    }
}

enum AppNotificationCategories {
    static var all: [UNNotificationCategory] {
        [UNNotificationCategory(identifier: CrashNotificationIdentity.category,
                                actions: [UNNotificationAction(identifier: CrashNotificationIdentity.okayAction, title: "I'm OK")],
                                intentIdentifiers: []),
         UNNotificationCategory(identifier: SystemAutoRideNotices.category,
                                actions: [UNNotificationAction(identifier: SystemAutoRideNotices.endAction, title: "End ride", options: .destructive)],
                                intentIdentifiers: [])]
    }

    /// Always both: each registration replaces the whole set, and the crash alert must never lose its button.
    static func register(_ completion: @escaping @Sendable () -> Void) {
        let center = UNUserNotificationCenter.current()
        center.getNotificationCategories { existing in
            let center = UNUserNotificationCenter.current()
            let ours = all, identifiers = Set(ours.map(\.identifier))
            center.setNotificationCategories(existing.filter { !identifiers.contains($0.identifier) }.union(ours))
            completion()
        }
    }
}
