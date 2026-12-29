import Foundation
import RideCore

struct MotionTimestampAdmission {
    private var lastTimestamp: TimeInterval?
    private var lastMeasured: MonotonicInstant?

    mutating func accept(timestamp: TimeInterval, receivedUptime: TimeInterval, at now: MonotonicInstant) -> MonotonicInstant? {
        guard timestamp.isFinite, receivedUptime.isFinite, timestamp >= 0, receivedUptime >= 0 else { return nil }
        let age = receivedUptime - timestamp
        let tuning = CrashTuning()
        guard age >= -tuning.motionFutureTolerance, age < tuning.maximumMotionAge.seconds,
              lastTimestamp.map({ timestamp > $0 }) ?? true else { return nil }
        let measured = now + .seconds(-max(age, 0))
        guard lastMeasured.map({ measured > $0 }) ?? true else { return nil }
        lastTimestamp = timestamp
        lastMeasured = measured
        return measured
    }
}
