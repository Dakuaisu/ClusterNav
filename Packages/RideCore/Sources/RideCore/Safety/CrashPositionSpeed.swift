import Foundation

struct CrashPositionSpeed: Sendable {
    struct Estimate: Sendable {
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
        let trendMetresPerSecond: Double
    }

    private struct Position: Sendable {
        let coordinate: Coordinate
        let accuracy: Double
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
    }

    private struct Trend: Sendable {
        let east: Double
        let north: Double
        var speed: Double { hypot(east, north) }
    }

    private var samples: [Position] = []
    private var trends: [Trend] = []
    private var estimate: Estimate?
    private(set) var lastObservedAt: MonotonicInstant?
    private(set) var lastObservationRejected = false

    mutating func reset() { self = CrashPositionSpeed() }

    private mutating func clearEvidence() {
        samples = []
        trends = []
        estimate = nil
    }

    func current(at now: MonotonicInstant) -> Estimate? {
        guard let estimate, estimate.measuredAt <= now, now < estimate.expiresAt else { return nil }
        return estimate
    }

    mutating func accept(_ fix: AdmittedFix, at now: MonotonicInstant, tuning: CrashTuning) -> Estimate? {
        lastObservationRejected = false
        guard isValid(tuning), fix.measuredAt <= now, now < fix.expiresAt,
              now.duration(since: fix.measuredAt) < tuning.maximumGPSAge,
              now < fix.measuredAt + tuning.maximumPositionSampleGap else {
            clearEvidence()
            lastObservationRejected = true
            return nil
        }
        if let lastObservedAt, fix.measuredAt <= lastObservedAt { return current(at: now) }
        lastObservedAt = fix.measuredAt
        let accuracy = fix.sample.horizontalAccuracy
        guard accuracy.isFinite, accuracy > 0,
              accuracy <= min(tuning.maximumPositionAccuracy, tuning.maximumFallbackPositionAccuracy) else {
            clearEvidence()
            lastObservationRejected = true
            return nil
        }
        let position = Position(coordinate: fix.sample.coordinate, accuracy: accuracy, measuredAt: fix.measuredAt,
                                expiresAt: min(fix.expiresAt, fix.measuredAt + tuning.maximumGPSAge))
        if let previous = samples.last {
            let interval = position.measuredAt.duration(since: previous.measuredAt)
            guard interval > .zero, interval < tuning.maximumPositionSampleGap, now < previous.expiresAt else {
                start(with: position)
                lastObservationRejected = true
                return nil
            }
            let distance = previous.coordinate.distance(to: position.coordinate)
            let uncertainty = previous.accuracy + position.accuracy
            let stoppedDistance = tuning.maximumStoppedSpeed * interval.seconds
            guard distance <= uncertainty + stoppedDistance,
                  uncertainty > stoppedDistance || distance + uncertainty <= stoppedDistance else {
                start(with: position)
                lastObservationRejected = true
                return nil
            }
        }
        samples.removeAll { now >= $0.expiresAt }
        guard !samples.contains(where: { $0.coordinate.distance(to: position.coordinate) > tuning.maximumPositionClusterDiameter }) else {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        samples.append(position)
        if samples.count > tuning.maximumPositionSamples { samples.removeFirst(samples.count - tuning.maximumPositionSamples) }
        if isDirectional(tuning) || isLooping(tuning) || isPatternedMovement(tuning) {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        guard let first = samples.first, samples.count >= tuning.minimumPositionSamples,
              position.measuredAt.duration(since: first.measuredAt) >= tuning.minimumPositionSampleSpan else {
            estimate = nil
            return nil
        }
        guard let trend = trend() else {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        // Historical trends only veto a stop; they never extend an estimate's freshness.
        trends.append(trend)
        if trends.count > tuning.positionPersistentTrendSamples { trends.removeFirst(trends.count - tuning.positionPersistentTrendSamples) }
        if isPersistentlyMoving(tuning) {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        let span = position.measuredAt.duration(since: first.measuredAt).seconds
        let uncertainty = samples.map(\.accuracy).max() ?? 0
        // Reported accuracy makes this a heuristic, not a bound on actual speed.
        let speed = max(0, trend.speed - tuning.positionTrendUncertaintyFactor * uncertainty / span)
        guard speed <= tuning.maximumStoppedSpeed else { return current(at: now) }
        let value = Estimate(measuredAt: position.measuredAt,
                             expiresAt: min(position.expiresAt, position.measuredAt + tuning.maximumPositionSampleGap),
                             trendMetresPerSecond: speed)
        estimate = value
        return value
    }

    private mutating func start(with position: Position) {
        samples = [position]
        trends = []
        estimate = nil
    }

    private func isValid(_ tuning: CrashTuning) -> Bool {
        tuning.maximumGPSAge > .zero && tuning.maximumPositionSampleGap > .zero && tuning.minimumPositionSampleSpan > .zero
            && tuning.maximumPositionAccuracy.isFinite && tuning.maximumPositionAccuracy > 0
            && tuning.maximumFallbackPositionAccuracy.isFinite && tuning.maximumFallbackPositionAccuracy > 0
            && tuning.maximumStoppedSpeed.isFinite && tuning.maximumStoppedSpeed >= 0
            && tuning.minimumPositionSamples >= 3 && tuning.maximumPositionSamples >= tuning.minimumPositionSamples
            && tuning.maximumPositionSamples <= 128 && tuning.positionDirectionSamples >= 3
            && tuning.positionDirectionSamples <= tuning.minimumPositionSamples
            && tuning.positionPatternSamples >= 4 && tuning.positionPatternSamples <= tuning.maximumPositionSamples
            && tuning.maximumPositionClusterDiameter.isFinite && tuning.maximumPositionClusterDiameter > 0
            && tuning.minimumPositionDirectionDistance.isFinite && tuning.minimumPositionDirectionDistance > 0
            && tuning.minimumPositionDirectionCoherence.isFinite && (0...1).contains(tuning.minimumPositionDirectionCoherence)
            && tuning.minimumPositionTurnSine.isFinite && (0...1).contains(tuning.minimumPositionTurnSine)
            && tuning.minimumPositionReverseCosine.isFinite && (0...1).contains(tuning.minimumPositionReverseCosine)
            && tuning.maximumPositionLoopClosureRatio.isFinite && (0...1).contains(tuning.maximumPositionLoopClosureRatio)
            && tuning.minimumPositionLoopTravelRatio.isFinite && tuning.minimumPositionLoopTravelRatio >= 2
            && tuning.positionTrendUncertaintyFactor.isFinite && tuning.positionTrendUncertaintyFactor >= 0
            && tuning.positionPersistentTrendSamples >= 2 && tuning.positionPersistentTrendSamples <= tuning.maximumPositionSamples
            && tuning.minimumPositionPersistentDrift.isFinite && tuning.minimumPositionPersistentDrift > 0
    }

    private func isDirectional(_ tuning: CrashTuning) -> Bool {
        guard samples.count >= tuning.positionDirectionSamples else { return false }
        let recent = samples.suffix(tuning.positionDirectionSamples)
        guard let first = recent.first, let last = recent.last else { return false }
        var path = 0.0, northPath = 0.0, eastPath = 0.0, north = 0.0, east = 0.0
        for (a, b) in zip(recent, recent.dropFirst()) {
            path += a.coordinate.distance(to: b.coordinate)
            let latitude = (a.coordinate.latitude + b.coordinate.latitude) / 2
            let dy = (b.coordinate.latitude - a.coordinate.latitude) * 111_195
            let dx = RoutePolyline.turn(from: a.coordinate.longitude, to: b.coordinate.longitude)
                * cos(latitude * .pi / 180) * 111_195
            north += dy; northPath += abs(dy)
            east += dx; eastPath += abs(dx)
        }
        func coherent(_ progress: Double, _ length: Double) -> Bool {
            length >= tuning.minimumPositionDirectionDistance
                && abs(progress) >= length * tuning.minimumPositionDirectionCoherence
        }
        return coherent(first.coordinate.distance(to: last.coordinate), path)
            || coherent(north, northPath) || coherent(east, eastPath)
    }

    private func isLooping(_ tuning: CrashTuning) -> Bool {
        let count = min(tuning.positionDirectionSamples + 1, tuning.maximumPositionSamples)
        guard samples.count >= count else { return false }
        let recent = samples.suffix(count)
        guard let first = recent.first, let last = recent.last else { return false }
        let diameter = recent.reduce(0.0) { largest, a in
            max(largest, recent.reduce(0.0) { max($0, a.coordinate.distance(to: $1.coordinate)) })
        }
        let path = zip(recent, recent.dropFirst()).reduce(0.0) { $0 + $1.0.coordinate.distance(to: $1.1.coordinate) }
        // Allow the same geometric tolerance used to decide whether the loop closed.
        return diameter >= tuning.minimumPositionDirectionDistance
            && first.coordinate.distance(to: last.coordinate) <= diameter * tuning.maximumPositionLoopClosureRatio
            && path >= diameter * (tuning.minimumPositionLoopTravelRatio - tuning.maximumPositionLoopClosureRatio)
    }

    private func isPatternedMovement(_ tuning: CrashTuning) -> Bool {
        guard samples.count >= tuning.positionPatternSamples else { return false }
        let recent = samples.suffix(tuning.positionPatternSamples)
        var previous: (east: Double, north: Double, length: Double)?
        var turnSign = 0, turning = true, reversing = true
        for (a, b) in zip(recent, recent.dropFirst()) {
            let latitude = (a.coordinate.latitude + b.coordinate.latitude) / 2
            let north = (b.coordinate.latitude - a.coordinate.latitude) * 111_195
            let east = RoutePolyline.turn(from: a.coordinate.longitude, to: b.coordinate.longitude)
                * cos(latitude * .pi / 180) * 111_195
            let length = hypot(east, north)
            guard length >= tuning.minimumPositionDirectionDistance else { return false }
            if let previous {
                let scale = previous.length * length
                let cross = (previous.east * north - previous.north * east) / scale
                let dot = (previous.east * east + previous.north * north) / scale
                if abs(cross) < tuning.minimumPositionTurnSine {
                    turning = false
                } else {
                    let sign = cross > 0 ? 1 : -1
                    if turnSign != 0 && turnSign != sign { turning = false }
                    turnSign = sign
                }
                if dot > -tuning.minimumPositionReverseCosine { reversing = false }
            }
            previous = (east, north, length)
        }
        return turning || reversing
    }

    private func isPersistentlyMoving(_ tuning: CrashTuning) -> Bool {
        guard trends.count >= max(2, tuning.positionPersistentTrendSamples / 2) else { return false }
        let east = trends.reduce(0.0) { $0 + $1.east } / Double(trends.count)
        let north = trends.reduce(0.0) { $0 + $1.north } / Double(trends.count)
        // Strong trends veto earlier; slower drift still requires the full history.
        let threshold = trends.count < tuning.positionPersistentTrendSamples
            ? max(tuning.maximumStoppedSpeed, tuning.minimumPositionPersistentDrift) : tuning.minimumPositionPersistentDrift
        return hypot(east, north) > threshold
    }

    private func trend() -> Trend? {
        guard let origin = samples.first else { return nil }
        let mean = samples.reduce(0.0) { $0 + $1.measuredAt.duration(since: origin.measuredAt).seconds } / Double(samples.count)
        let longitudeScale = 111_195 * cos(origin.coordinate.latitude * .pi / 180)
        var denominator = 0.0, east = 0.0, north = 0.0
        for sample in samples {
            let time = sample.measuredAt.duration(since: origin.measuredAt).seconds - mean
            denominator += time * time
            east += time * RoutePolyline.turn(from: origin.coordinate.longitude, to: sample.coordinate.longitude) * longitudeScale
            north += time * (sample.coordinate.latitude - origin.coordinate.latitude) * 111_195
        }
        guard denominator > 0 else { return nil }
        let value = Trend(east: east / denominator, north: north / denominator)
        return value.speed.isFinite ? value : nil
    }
}
