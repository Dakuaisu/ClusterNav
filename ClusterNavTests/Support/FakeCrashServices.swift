import Foundation
import RideCore
@testable import ClusterNav

@MainActor
final class FakeCrashMotion: CrashMotionClient {
    var onSample: ((CrashMotionSample) -> Void)?
    var onAltitude: ((Double, MonotonicInstant) -> Void)?
    var onStatus: ((CrashMotionStatus) -> Void)?
    var status: CrashMotionStatus = .authorized
    var starts = 0
    var stops = 0
    func start() { starts += 1 }
    func stop() { stops += 1 }
}

@MainActor
final class FakeCrashNotifications: CrashNotificationClient {
    var onOkay: ((UUID) -> Void)?
    var onFailure: ((UUID) -> Void)?
    var permissionRequests = 0
    var allowed: Bool? = true
    var posted: [UUID] = []
    var emergencies: [UUID] = []
    var cleared: [UUID] = []
    func requestPermission(_ completion: @escaping @MainActor @Sendable (Bool) -> Void) { permissionRequests += 1; completion(true) }
    func permissionStatus(_ completion: @escaping @MainActor @Sendable (Bool?) -> Void) { completion(allowed) }
    func post(incident: UUID) { posted.append(incident) }
    func postEmergency(incident: UUID) { emergencies.append(incident) }
    func clear(incident: UUID) { cleared.append(incident) }
}

@MainActor
final class FakeCrashAlarm: CrashAlarmClient {
    var starts = 0
    var pulses = 0
    var stops = 0
    var spoken: [SpokenLine] = []
    func start() { starts += 1 }
    func pulse() { pulses += 1 }
    func announce(_ line: SpokenLine) { spoken.append(line) }
    func stop() { stops += 1 }
}
