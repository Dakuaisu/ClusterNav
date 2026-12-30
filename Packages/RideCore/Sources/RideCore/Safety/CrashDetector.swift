import Foundation

/// Experimental evidence only; its thresholds have not been validated on a ride.
public struct CrashDetector: Sendable {
    public enum Event: Sendable, Equatable {
        case peak(CrashPeak)
        case possibleCrash(CrashEvidence)
    }

    private struct Speed: Sendable {
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
        let metresPerSecond: Double
    }

    private struct EarlierMotion: Sendable {
        let at: MonotonicInstant
        let totalG: Double
        let gravity: CrashVector
    }

    private struct Candidate: Sendable {
        let startedAt: MonotonicInstant
        var peakAt: MonotonicInstant
        var peakG: Double
        let beforeSpeed: Double?
        let suspectedDrop: Bool
        let referenceGravity: CrashVector?
        var peakReported = false
        var stoppedSince: MonotonicInstant?
        var stillSince: MonotonicInstant?
        var tilted = false
        var positions = CrashPositionSpeed()
        var measuredStopPosition: AdmittedFix?
        var lastPosition: AdmittedFix?
    }

    public let tuning: CrashTuning
    private static let maximumSpeedHistorySamples = 128
    private var speed: Speed?
    private var earlierSpeeds: [Speed] = []
    private var firstEvictedSpeed: Speed?
    private var secondEvictedAt: MonotonicInstant?
    private var lastEvictedSpeed: Speed?
    private var lastMotion: MonotonicInstant?
    private var filteredAcceleration: Double?
    private var history: [EarlierMotion] = []
    private var aboveImpact = false
    private var candidate: Candidate?
    private var completed = false

    public init(tuning: CrashTuning = CrashTuning()) { self.tuning = tuning }

    public mutating func reset() { self = CrashDetector(tuning: tuning) }

    public mutating func accept(_ fix: AdmittedFix, at now: MonotonicInstant) -> [Event] {
        let sample = fix.sample
        expireMeasuredStop(at: now)
        let previous = stoppedSpeed(at: now)
        if previous == nil {
            candidate?.stoppedSince = nil
            candidate?.stillSince = nil
            candidate?.tilted = false
        }
        guard fix.measuredAt <= now, now < fix.expiresAt, now.duration(since: fix.measuredAt) < tuning.maximumGPSAge,
              sample.horizontalAccuracy.isFinite, (0...tuning.maximumPositionAccuracy).contains(sample.horizontalAccuracy) else {
            invalidatePositions(at: now)
            return []
        }
        guard let value = sample.speed else { return acceptPosition(fix, at: now, previous: previous) }
        guard value.isFinite, value >= 0,
              sample.speedAccuracy.map({ $0.isFinite && $0 >= 0 && $0 <= tuning.maximumSpeedAccuracy }) ?? true else {
            invalidatePositions(at: now)
            return []
        }
        guard speed.map({ fix.measuredAt > $0.measuredAt }) ?? true else { return [] }
        if let current = candidate, let lastPosition = current.positions.lastObservedAt, fix.measuredAt <= lastPosition {
            guard value > tuning.maximumStoppedSpeed, fix.measuredAt >= current.startedAt else { return [] }
        }
        if var current = candidate {
            let moved = value <= tuning.maximumStoppedSpeed && fix.measuredAt >= current.startedAt
                && (credibleMovement(from: current.measuredStopPosition, to: fix, at: now)
                    || credibleMovement(from: current.lastPosition, to: fix, at: now))
            current.positions.reset()
            if fix.measuredAt >= current.startedAt, sample.horizontalAccuracy > 0,
               current.lastPosition.map({ fix.measuredAt > $0.measuredAt }) ?? true {
                current.lastPosition = fix
            }
            if value <= tuning.maximumStoppedSpeed, fix.measuredAt >= current.startedAt {
                current.measuredStopPosition = fix
                if moved || current.stoppedSince == nil || previous.map({ $0.metresPerSecond > tuning.maximumStoppedSpeed
                    || $0.measuredAt < current.startedAt }) ?? true {
                    current.stoppedSince = fix.measuredAt
                    current.stillSince = nil
                    current.tilted = false
                }
            } else {
                current.measuredStopPosition = nil
                current.stoppedSince = nil
                current.stillSince = nil
                current.tilted = false
            }
            candidate = current
        }
        if let speed {
            earlierSpeeds.append(speed)
            if earlierSpeeds.count > Self.maximumSpeedHistorySamples {
                let evicted = earlierSpeeds.removeFirst()
                if firstEvictedSpeed == nil { firstEvictedSpeed = evicted }
                else if secondEvictedAt == nil { secondEvictedAt = evicted.measuredAt }
                lastEvictedSpeed = evicted
            }
        }
        speed = Speed(measuredAt: fix.measuredAt, expiresAt: min(fix.expiresAt, fix.measuredAt + tuning.maximumGPSAge),
                      metresPerSecond: value)
        return confirm(at: now)
    }

    public mutating func accept(_ sample: CrashMotionSample, at now: MonotonicInstant) -> [Event] {
        let at = sample.measuredAt
        guard at <= now, now.duration(since: at) < tuning.maximumMotionAge,
              sample.totalAccelerationG.isFinite, sample.gravityG.isFinite, sample.rotationRadians.isFinite,
              lastMotion.map({ at > $0 }) ?? true else { return [] }
        expireMeasuredStop(at: now)
        let total = sample.totalAccelerationG.magnitude
        let linear = (sample.totalAccelerationG - sample.gravityG).magnitude
        guard linear.isFinite else { return [] }
        if let lastMotion, at.duration(since: lastMotion) > tuning.maximumMotionGap {
            candidate?.stillSince = nil
            candidate?.tilted = false
        }
        lastMotion = at
        let alpha = min(max(tuning.filterAlpha, 0), 1)
        filteredAcceleration = filteredAcceleration.map { $0 + alpha * (linear - $0) } ?? linear
        let beforeImpact = tuning.beforeImpact
        history.removeAll { at.duration(since: $0.at) > beforeImpact }

        let newImpact = total >= tuning.impactG && !aboveImpact
        var events: [Event] = []
        if let current = candidate, at.duration(since: current.startedAt) > tuning.confirmationLimit {
            candidate = nil
        }
        if var current = candidate {
            let age = at.duration(since: current.startedAt)
            if !current.peakReported, age <= tuning.afterImpact, total > current.peakG {
                (current.peakG, current.peakAt) = (total, at)
            }
            if !current.peakReported, age >= tuning.afterImpact {
                current.peakReported = true
                events.append(.peak(CrashPeak(measuredAt: current.peakAt, peakG: current.peakG,
                                              suspectedDrop: current.suspectedDrop, speedBeforeMetresPerSecond: current.beforeSpeed)))
            }
            if current.peakReported, age > tuning.afterImpact, newImpact,
               !(hasFreeFall() && age <= tuning.maximumRelatedLandingDelay),
               let before = speedAtImpact(at), before.measuredAt > current.startedAt,
               before.metresPerSecond > tuning.minimumRideSpeed {
                candidate = Candidate(startedAt: at, peakAt: at, peakG: total, beforeSpeed: before.metresPerSecond,
                                      suspectedDrop: hasFreeFall(), referenceGravity: history.last?.gravity)
            } else if current.peakReported, current.suspectedDrop || current.beforeSpeed == nil {
                candidate = nil
            } else {
                if current.peakReported {
                    let tilted = current.referenceGravity.map { isTilted(from: $0, to: sample.gravityG) } ?? false
                    let rotation = sample.rotationRadians.magnitude
                    let quiet = (filteredAcceleration ?? .infinity) <= tuning.stillAccelerationG
                    let stopped = (current.stoppedSince.map { $0 <= at } ?? false)
                        && (stoppedSpeed(at: now).map { $0.metresPerSecond <= tuning.maximumStoppedSpeed } ?? false)
                    if stopped && quiet && (rotation <= tuning.stillRotationRadians || tilted && rotation <= tuning.tiltedRotationRadians) {
                        if current.stillSince == nil { current.stillSince = at }
                        current.tilted = current.tilted || tilted
                    } else {
                        current.stillSince = nil
                        current.tilted = false
                        if stoppedSpeed(at: now) == nil { current.stoppedSince = nil }
                    }
                }
                candidate = current
                events += confirm(at: now)
            }
        } else if !completed, newImpact {
            let before = speedAtImpact(at).flatMap { $0.metresPerSecond > tuning.minimumRideSpeed ? $0.metresPerSecond : nil }
            candidate = Candidate(startedAt: at, peakAt: at, peakG: total, beforeSpeed: before,
                                  suspectedDrop: hasFreeFall(), referenceGravity: history.last?.gravity)
        }
        aboveImpact = total >= tuning.impactG
        history.append(EarlierMotion(at: at, totalG: total, gravity: sample.gravityG))
        if history.count > max(1, tuning.maximumHistorySamples) { history.removeFirst(history.count - max(1, tuning.maximumHistorySamples)) }
        return events
    }

    private mutating func confirm(at now: MonotonicInstant) -> [Event] {
        guard let current = candidate, current.peakReported, !current.suspectedDrop,
              let before = current.beforeSpeed, let stoppedSince = current.stoppedSince,
              let stillSince = current.stillSince, stillSince >= stoppedSince,
              now.duration(since: current.startedAt) <= tuning.confirmationLimit,
              now.duration(since: stillSince) >= tuning.stillness,
              let lastMotion, now >= lastMotion, now.duration(since: lastMotion) <= tuning.maximumMotionGap,
              let after = stoppedSpeed(at: now), after.measuredAt >= current.startedAt,
              after.metresPerSecond <= tuning.maximumStoppedSpeed else { return [] }
        completed = true
        candidate = nil
        return [.possibleCrash(CrashEvidence(measuredAt: current.peakAt, peakG: current.peakG,
                                             speedBeforeMetresPerSecond: before, speedAfterMetresPerSecond: after.metresPerSecond,
                                             suspectedDrop: false, tilted: current.tilted))]
    }

    private func currentSpeed(at now: MonotonicInstant) -> Speed? {
        guard let speed, speed.measuredAt <= now, now < speed.expiresAt else { return nil }
        return speed
    }

    private func stoppedSpeed(at now: MonotonicInstant) -> Speed? {
        if let measured = currentSpeed(at: now) { return measured }
        guard let inferred = candidate?.positions.current(at: now) else { return nil }
        return Speed(measuredAt: inferred.measuredAt, expiresAt: inferred.expiresAt,
                     metresPerSecond: inferred.trendMetresPerSecond)
    }

    private mutating func acceptPosition(_ fix: AdmittedFix, at now: MonotonicInstant, previous: Speed?) -> [Event] {
        guard var current = candidate, current.beforeSpeed != nil, !current.suspectedDrop,
              fix.measuredAt > current.startedAt, speed.map({ fix.measuredAt > $0.measuredAt }) ?? true else { return [] }
        let measuredStopped = currentSpeed(at: now).map {
            $0.measuredAt >= current.startedAt && $0.metresPerSecond <= tuning.maximumStoppedSpeed
        } ?? false
        let moved = measuredStopped && (credibleMovement(from: current.measuredStopPosition, to: fix, at: now)
                                        || credibleMovement(from: current.lastPosition, to: fix, at: now))
        if fix.sample.horizontalAccuracy > 0, current.lastPosition.map({ fix.measuredAt > $0.measuredAt }) ?? true {
            current.lastPosition = fix
        }
        let inferred = current.positions.accept(fix, at: now, tuning: tuning)
        if moved || (current.positions.lastObservationRejected && !measuredStopped) {
            if moved { current.measuredStopPosition = nil }
            current.stoppedSince = nil
            current.stillSince = nil
            current.tilted = false
        }
        if currentSpeed(at: now) == nil {
            if let inferred {
                if current.stoppedSince == nil || previous.map({ $0.metresPerSecond > tuning.maximumStoppedSpeed
                    || $0.measuredAt < current.startedAt }) ?? true {
                    current.stoppedSince = inferred.measuredAt
                    current.stillSince = nil
                    current.tilted = false
                }
            } else {
                current.stoppedSince = nil
                current.stillSince = nil
                current.tilted = false
            }
        }
        candidate = current
        return confirm(at: now)
    }

    private mutating func expireMeasuredStop(at now: MonotonicInstant) {
        guard candidate?.measuredStopPosition != nil, currentSpeed(at: now) == nil else { return }
        candidate?.measuredStopPosition = nil
        candidate?.stoppedSince = nil
        candidate?.stillSince = nil
        candidate?.tilted = false
    }

    private func credibleMovement(from previous: AdmittedFix?, to fix: AdmittedFix, at now: MonotonicInstant) -> Bool {
        guard let previous, previous.sample.horizontalAccuracy > 0, fix.sample.horizontalAccuracy > 0,
              previous.measuredAt < fix.measuredAt, now < previous.expiresAt,
              now.duration(since: previous.measuredAt) < tuning.maximumGPSAge else { return false }
        let seconds = fix.measuredAt.duration(since: previous.measuredAt).seconds
        let uncertainty = previous.sample.horizontalAccuracy + fix.sample.horizontalAccuracy
        return previous.sample.coordinate.distance(to: fix.sample.coordinate)
            > uncertainty + tuning.maximumStoppedSpeed * seconds
    }

    private mutating func invalidatePositions(at now: MonotonicInstant) {
        guard var current = candidate else { return }
        current.positions.reset()
        if currentSpeed(at: now) == nil {
            current.stoppedSince = nil
            current.stillSince = nil
            current.tilted = false
        }
        candidate = current
    }

    private func speedAtImpact(_ at: MonotonicInstant) -> Speed? {
        let preceding = speed.flatMap { $0.measuredAt <= at ? $0 : nil }
            ?? earlierSpeeds.last { $0.measuredAt <= at }
            ?? lastEvictedSpeed.flatMap { $0.measuredAt <= at ? $0 : nil }
            ?? firstEvictedSpeed.flatMap {
                $0.measuredAt <= at && (secondEvictedAt.map { at < $0 } ?? true) ? $0 : nil
            }
        // An expired newer fix still supersedes an older, longer-lived fix.
        guard let preceding, at < preceding.expiresAt else { return nil }
        return preceding
    }

    private func hasFreeFall() -> Bool {
        var start: MonotonicInstant?
        var previous: MonotonicInstant?
        for sample in history {
            if sample.totalG <= tuning.freeFallG {
                if let previous, sample.at.duration(since: previous) > tuning.maximumMotionGap { start = nil }
                if start == nil { start = sample.at }
                if let start, sample.at.duration(since: start) >= tuning.minimumFreeFall { return true }
                previous = sample.at
            } else {
                start = nil
                previous = nil
            }
        }
        return false
    }

    private func isTilted(from old: CrashVector, to current: CrashVector) -> Bool {
        let a = old.magnitude, b = current.magnitude
        guard a >= tuning.minimumGravityG, b >= tuning.minimumGravityG else { return false }
        return old.dot(current) / a / b <= tuning.tiltCosine
    }
}
