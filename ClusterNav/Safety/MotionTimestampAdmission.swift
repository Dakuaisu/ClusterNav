import Foundation
import RideCore

struct MotionTimestampAdmission {
    private struct Reference {
        let uptime: TimeInterval
        let before: MonotonicInstant
        let after: MonotonicInstant
    }

    private static let maximumReferences = 128
    private static let rawClockResolution: TimeInterval = 0.000_000_001
    private var lastTimestamp: TimeInterval?
    private var lastMeasured: MonotonicInstant?
    private var references: [Reference] = []
    private var needsReference = true

    mutating func begin(receivedUptime: TimeInterval?, before: MonotonicInstant, at now: MonotonicInstant) {
        self = MotionTimestampAdmission()
        guard let receivedUptime, receivedUptime.isFinite, receivedUptime >= 0, before <= now else { return }
        references = [Reference(uptime: receivedUptime, before: before, after: now)]
        needsReference = false
    }

    mutating func accept(timestamp: TimeInterval, receivedUptime: TimeInterval?, before: MonotonicInstant,
                         at now: MonotonicInstant) -> MonotonicInstant? {
        guard let receivedUptime, receivedUptime.isFinite, receivedUptime >= 0 else { return nil }
        guard before <= now else { return nil }
        let reading = Reference(uptime: receivedUptime, before: before, after: now)
        if needsReference {
            references = [reading]
            needsReference = false
            return nil
        }
        if let previous = references.last, receivedUptime < previous.uptime || before < previous.after {
            references = [reading]
            return nil
        }
        references.append(reading)
        let tuning = CrashTuning()
        if references.count > Self.maximumReferences { references.removeFirst(references.count - Self.maximumReferences) }
        guard timestamp.isFinite, timestamp >= 0 else { return nil }
        let age = receivedUptime - timestamp
        let leadRounding = 8 * max(receivedUptime.ulp, timestamp.ulp) + 2 * Self.rawClockResolution
        // A tolerated sensor lead must fit after the reference and count towards age.
        guard age + tuning.motionFutureTolerance >= leadRounding, age < tuning.maximumMotionAge.seconds,
              lastTimestamp.map({ timestamp > $0 }) ?? true,
              let reference = references.last(where: { $0.uptime + tuning.motionFutureTolerance + leadRounding < timestamp }) else { return nil }
        let elapsed = now.duration(since: reference.before).seconds
        let awake = receivedUptime - reference.uptime
        guard elapsed.isFinite, elapsed >= 0, awake.isFinite, awake >= 0 else { return nil }
        let rounding = max(leadRounding, 8 * max(elapsed.ulp, awake.ulp))
        let conservativeAge = max(age + tuning.motionFutureTolerance, 0) + max(elapsed - awake, 0) + rounding
        guard conservativeAge.isFinite, conservativeAge < tuning.maximumMotionAge.seconds else { return nil }
        let measured = now + .seconds(-conservativeAge)
        guard lastMeasured.map({ measured > $0 }) ?? true else { return nil }
        lastTimestamp = timestamp
        lastMeasured = measured
        return measured
    }
}
