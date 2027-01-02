import Foundation
import UserNotifications

enum CrashNotificationIdentity {
    static let category = "CRASH_ALERT"
    static let okayAction = "CRASH_IM_OK"
    private static let prefix = "crash."

    static func request(for incident: UUID) -> String { prefix + incident.uuidString }

    static func incident(request: String, action: String) -> UUID? {
        guard action == okayAction, request.hasPrefix(prefix) else { return nil }
        return UUID(uuidString: String(request.dropFirst(prefix.count)))
    }
}

@MainActor
final class SystemCrashNotifications: NSObject, CrashNotificationClient, CrashNotificationBackend, UNUserNotificationCenterDelegate {
    var onOkay: ((UUID) -> Void)?
    var onFailure: ((UUID) -> Void)?
    var onOtherAction: ((String) -> Void)?
    private let center = UNUserNotificationCenter.current()
    private var emergency: UUID?
    private lazy var gate: CrashNotificationGate = {
        let gate = CrashNotificationGate(backend: self, timers: SystemRideTimers())
        gate.onFailure = { [weak self] in self?.onFailure?($0) }
        return gate
    }()

    override init() {
        super.init()
        center.delegate = self
        _ = gate
    }

    func register(_ completion: @escaping @MainActor @Sendable (Bool) -> Void) {
        AppNotificationCategories.register {
            let center = UNUserNotificationCenter.current()
            center.getNotificationCategories { registered in
                let ready = registered.contains { $0.identifier == CrashNotificationIdentity.category
                    && $0.actions.contains { $0.identifier == CrashNotificationIdentity.okayAction } }
                Task { @MainActor in completion(ready) }
            }
        }
    }

    func requestPermission(_ completion: @escaping @MainActor @Sendable (Bool) -> Void) {
        center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
            Task { @MainActor in completion(granted) }
        }
    }

    func permissionStatus(_ completion: @escaping @MainActor @Sendable (Bool?) -> Void) {
        center.getNotificationSettings { settings in
            let allowed: Bool?
            switch settings.authorizationStatus {
            case .notDetermined: allowed = nil
            case .denied: allowed = false
            case .authorized, .provisional, .ephemeral: allowed = settings.alertSetting == .enabled
            @unknown default: allowed = nil
            }
            Task { @MainActor in completion(allowed) }
        }
    }

    func post(incident: UUID) { gate.post(incident) }
    func clear(incident: UUID) {
        if emergency == incident { emergency = nil }
        gate.clear(incident)
    }

    func postEmergency(incident: UUID) {
        emergency = incident
        schedule(incident) { [weak self] success in
            guard let self else { return }
            guard emergency == incident else { remove(incident); return }
            if !success { onFailure?(incident) }
        }
    }

    func schedule(_ incident: UUID, completion: @escaping @MainActor @Sendable (Bool) -> Void) {
        let request = Self.request(incident, emergency: emergency == incident)
        center.add(request) { error in
            let success = error == nil
            Task { @MainActor in completion(success) }
        }
    }

    static func request(_ incident: UUID, emergency: Bool) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = "Possible crash"
        content.interruptionLevel = .timeSensitive
        if emergency {
            content.body = "Open ClusterNav for emergency options. No call or message is made automatically."
        } else {
            content.body = "Tap I'm OK to stop the alarm, or open the app to get help. Nothing is sent by itself."
            content.categoryIdentifier = CrashNotificationIdentity.category
            content.sound = .default
        }
        return UNNotificationRequest(identifier: CrashNotificationIdentity.request(for: incident), content: content, trigger: nil)
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                             withCompletionHandler completionHandler: @escaping @Sendable (UNNotificationPresentationOptions) -> Void) {
        let id = notification.request.identifier
        if CrashNotificationIdentity.incident(request: id, action: CrashNotificationIdentity.okayAction) != nil {
            completionHandler([.list, .banner])
        } else {
            completionHandler([.list])
        }
    }

    func remove(_ incident: UUID) {
        let identifier = CrashNotificationIdentity.request(for: incident)
        center.removePendingNotificationRequests(withIdentifiers: [identifier])
        center.removeDeliveredNotifications(withIdentifiers: [identifier])
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping @Sendable () -> Void) {
        let request = response.notification.request.identifier
        let action = response.actionIdentifier
        Task { @MainActor [weak self] in
            defer { completionHandler() }
            guard let incident = CrashNotificationIdentity.incident(request: request, action: action) else {
                self?.onOtherAction?(action)
                return
            }
            self?.onOkay?(incident)
        }
    }
}
