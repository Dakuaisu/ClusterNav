import Foundation
import RideCore

enum CrashMotionStatus: Equatable {
    case unknown, notDetermined, authorized, denied, restricted, unavailable
}

@MainActor
protocol CrashMotionClient: AnyObject {
    var onSample: ((CrashMotionSample) -> Void)? { get set }
    var onAltitude: ((Double, MonotonicInstant) -> Void)? { get set }
    var onStatus: ((CrashMotionStatus) -> Void)? { get set }
    var status: CrashMotionStatus { get }
    func start()
    func stop()
}

@MainActor
protocol CrashNotificationClient: AnyObject {
    var onOkay: ((UUID) -> Void)? { get set }
    var onFailure: ((UUID) -> Void)? { get set }
    func requestPermission(_ completion: @escaping @MainActor @Sendable (Bool) -> Void)
    func permissionStatus(_ completion: @escaping @MainActor @Sendable (Bool?) -> Void)
    func post(incident: UUID)
    func postEmergency(incident: UUID)
    func clear(incident: UUID)
}

@MainActor
protocol CrashAlarmClient: AnyObject {
    func start()
    func pulse()
    func announce(_ line: SpokenLine)
    func stop()
}

@MainActor
final class NoCrashMotion: CrashMotionClient {
    var onSample: ((CrashMotionSample) -> Void)?
    var onAltitude: ((Double, MonotonicInstant) -> Void)?
    var onStatus: ((CrashMotionStatus) -> Void)?
    let status = CrashMotionStatus.unavailable
    func start() { onStatus?(.unavailable) }
    func stop() {}
}

@MainActor
final class NoCrashNotifications: CrashNotificationClient {
    var onOkay: ((UUID) -> Void)?
    var onFailure: ((UUID) -> Void)?
    func requestPermission(_ completion: @escaping @MainActor @Sendable (Bool) -> Void) { completion(false) }
    func permissionStatus(_ completion: @escaping @MainActor @Sendable (Bool?) -> Void) { completion(false) }
    func post(incident: UUID) {}
    func postEmergency(incident: UUID) {}
    func clear(incident: UUID) {}
}

@MainActor
final class NoCrashAlarm: CrashAlarmClient {
    func start() {}
    func pulse() {}
    func announce(_ line: SpokenLine) {}
    func stop() {}
}
