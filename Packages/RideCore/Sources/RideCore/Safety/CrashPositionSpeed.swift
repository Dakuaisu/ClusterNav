struct CrashPositionSpeed: Sendable {
    struct Estimate: Sendable {
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
        let upperMetresPerSecond: Double
    }

    private struct Position: Sendable {
        let coordinate: Coordinate
        let accuracy: Double
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
    }

    private static let maximumAccuracy = 1.0
    private static let maximumSpread = 1.25
    private static let maximumGap: Duration = .seconds(2)
    private static let minimumSpan: Duration = .seconds(2)

    private var first: Position?
    private var previous: Position?
    private var count = 0
    private var estimate: Estimate?
    private(set) var lastObservedAt: MonotonicInstant?
    private(set) var lastObservationRejected = false

    mutating func reset() { self = CrashPositionSpeed() }

    private mutating func clearEvidence() {
        first = nil
        previous = nil
        count = 0
        estimate = nil
    }

    func current(at now: MonotonicInstant) -> Estimate? {
        guard let estimate, estimate.measuredAt <= now, now < estimate.expiresAt else { return nil }
        return estimate
    }

    mutating func accept(_ fix: AdmittedFix, at now: MonotonicInstant, maximumAge: Duration,
                         maximumAccuracy: Double, maximumStoppedSpeed: Double) -> Estimate? {
        lastObservationRejected = false
        guard fix.measuredAt <= now, now < fix.expiresAt,
              now.duration(since: fix.measuredAt) < maximumAge,
              now < fix.measuredAt + Self.maximumGap else {
            clearEvidence()
            lastObservationRejected = true
            return nil
        }
        if let lastObservedAt, fix.measuredAt <= lastObservedAt { return current(at: now) }
        lastObservedAt = fix.measuredAt
        let accuracy = fix.sample.horizontalAccuracy
        guard accuracy.isFinite, accuracy > 0, accuracy <= min(maximumAccuracy, Self.maximumAccuracy) else {
            clearEvidence()
            lastObservationRejected = true
            return nil
        }
        let position = Position(coordinate: fix.sample.coordinate, accuracy: accuracy, measuredAt: fix.measuredAt,
                                expiresAt: min(fix.expiresAt, min(fix.measuredAt + maximumAge, fix.measuredAt + Self.maximumGap)))
        guard let first, let previous else { start(with: position); return nil }
        let interval = position.measuredAt.duration(since: previous.measuredAt)
        guard interval > .zero, interval < Self.maximumGap, now < previous.expiresAt else {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        let upperSpeed = (previous.coordinate.distance(to: position.coordinate) + previous.accuracy + position.accuracy)
            / interval.seconds
        let spread = first.coordinate.distance(to: position.coordinate) + first.accuracy + position.accuracy
        guard upperSpeed.isFinite, upperSpeed <= maximumStoppedSpeed, spread <= Self.maximumSpread else {
            start(with: position)
            lastObservationRejected = true
            return nil
        }
        self.previous = position
        count += 1
        guard count >= 3, position.measuredAt.duration(since: first.measuredAt) >= Self.minimumSpan else {
            estimate = nil
            return nil
        }
        let value = Estimate(measuredAt: position.measuredAt, expiresAt: position.expiresAt, upperMetresPerSecond: upperSpeed)
        estimate = value
        return value
    }

    private mutating func start(with position: Position) {
        first = position
        previous = position
        count = 1
        estimate = nil
    }
}
