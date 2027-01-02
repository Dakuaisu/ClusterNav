import CoreMotion
import Foundation
import RideCore

@MainActor
final class SystemCrashMotion: CrashMotionClient {
    var onSample: ((CrashMotionSample) -> Void)?
    var onAltitude: ((Double, MonotonicInstant) -> Void)? {
        didSet { updateAltitude() }
    }
    var onStatus: ((CrashMotionStatus) -> Void)?
    private let manager = CMMotionManager()
    private let altimeter = CMAltimeter()
    private let queue: OperationQueue
    private let clock: RideClock
    private var generation: UUID?
    private var altitudeGeneration: UUID?
    private var motionTime = MotionTimestampAdmission()
    private var altitudeTime = MotionTimestampAdmission()
    private var reported: CrashMotionStatus?

    private struct RawMotion: Sendable {
        let timestamp: TimeInterval
        let total: CrashVector
        let gravity: CrashVector
        let rotation: CrashVector
    }

    init(clock: RideClock) {
        self.clock = clock
        queue = OperationQueue()
        queue.name = "Crash motion"
        queue.maxConcurrentOperationCount = 1
    }

    var status: CrashMotionStatus {
        guard manager.isDeviceMotionAvailable else { return .unavailable }
        #if compiler(>=6.4)
        if #available(iOS 27.2, *) {
            switch CMMotionManager.authorizationStatus {
            case .notDetermined: return .notDetermined
            case .restricted: return .restricted
            case .denied: return .denied
            case .authorized: return .authorized
            @unknown default: return .unknown
            }
        }
        #endif
        return .unknown
    }

    func start() {
        guard generation == nil else { return }
        let current = status
        guard current != .denied, current != .restricted, current != .unavailable else { onStatus?(current); return }
        let id = UUID()
        generation = id
        let before = clock.now
        let baseline = MotionUptimeClock.read()
        let now = clock.now
        motionTime.begin(receivedUptime: baseline, before: before, at: now)
        reported = nil
        report(current)
        manager.deviceMotionUpdateInterval = 0.02
        manager.startDeviceMotionUpdates(to: queue) { [weak self] data, error in
            guard let data else {
                if error != nil { DispatchQueue.main.async { [weak self] in self?.failed(id) } }
                return
            }
            let gravity = CrashVector(x: data.gravity.x, y: data.gravity.y, z: data.gravity.z)
            let total = CrashVector(x: data.gravity.x + data.userAcceleration.x,
                                    y: data.gravity.y + data.userAcceleration.y,
                                    z: data.gravity.z + data.userAcceleration.z)
            let rotation = CrashVector(x: data.rotationRate.x, y: data.rotationRate.y, z: data.rotationRate.z)
            let raw = RawMotion(timestamp: data.timestamp, total: total, gravity: gravity, rotation: rotation)
            // FIFO from the serial sensor queue; admission still counts time waiting for main.
            DispatchQueue.main.async { [weak self] in self?.receive(raw, generation: id) }
        }
        updateAltitude()
    }

    private func updateAltitude() {
        if altitudeGeneration != nil {
            altitudeGeneration = nil
            altimeter.stopRelativeAltitudeUpdates()
        }
        guard generation != nil, onAltitude != nil, CMAltimeter.isRelativeAltitudeAvailable() else { return }
        let id = UUID(), before = clock.now
        altitudeGeneration = id
        altitudeTime.begin(receivedUptime: MotionUptimeClock.read(), before: before, at: clock.now)
        altimeter.startRelativeAltitudeUpdates(to: queue) { [weak self] data, _ in
            guard let data else { return }
            let height = data.relativeAltitude.doubleValue
            let timestamp = data.timestamp
            DispatchQueue.main.async { [weak self] in self?.receiveAltitude(height, timestamp: timestamp, generation: id) }
        }
    }

    func stop() {
        generation = nil
        manager.stopDeviceMotionUpdates()
        updateAltitude()
    }

    private func receive(_ raw: RawMotion, generation id: UUID) {
        guard generation == id else { return }
        let before = clock.now
        let uptime = MotionUptimeClock.read()
        let now = clock.now
        guard let measured = motionTime.accept(timestamp: raw.timestamp, receivedUptime: uptime, before: before, at: now) else { return }
        report(status)
        onSample?(CrashMotionSample(measuredAt: measured, totalAccelerationG: raw.total, gravityG: raw.gravity, rotationRadians: raw.rotation))
    }

    private func receiveAltitude(_ height: Double, timestamp: TimeInterval, generation id: UUID) {
        guard altitudeGeneration == id, height.isFinite else { return }
        let before = clock.now
        let uptime = MotionUptimeClock.read()
        let now = clock.now
        guard let measured = altitudeTime.accept(timestamp: timestamp, receivedUptime: uptime, before: before, at: now) else { return }
        onAltitude?(height, measured)
    }

    private func failed(_ id: UUID) {
        guard generation == id else { return }
        let current = status
        stop()
        report(current == .unknown || current == .authorized || current == .notDetermined ? .unavailable : current)
    }

    private func report(_ value: CrashMotionStatus) {
        guard reported != value else { return }
        reported = value
        onStatus?(value)
    }
}
