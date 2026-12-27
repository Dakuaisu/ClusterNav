import Foundation

/// A location sample as Core Location delivers it, before any trust is placed in it.
public struct LocationSample: Sendable, Equatable {
    public var coordinate: Coordinate
    /// Metres; negative means invalid (Core Location convention).
    public var horizontalAccuracy: Double
    /// When the sensor measured it (`CLLocation.timestamp`).
    public var timestamp: Date
    /// Sensor values in metres, metres/second and degrees, respectively.
    public var altitude: Double?
    public var verticalAccuracy: Double?
    public var speed: Double?
    public var speedAccuracy: Double?
    public var course: Double?
    public var courseAccuracy: Double?

    public init(coordinate: Coordinate, horizontalAccuracy: Double, timestamp: Date,
                altitude: Double? = nil, verticalAccuracy: Double? = nil,
                speed: Double? = nil, speedAccuracy: Double? = nil,
                course: Double? = nil, courseAccuracy: Double? = nil) {
        self.coordinate = coordinate
        self.horizontalAccuracy = horizontalAccuracy
        self.timestamp = timestamp
        func nonnegative(_ value: Double?) -> Double? {
            guard let value, value.isFinite, value >= 0 else { return nil }
            return value
        }
        self.verticalAccuracy = nonnegative(verticalAccuracy)
        // Apple: with an accuracy of 0 or less the altitude is invalid.
        self.altitude = (self.verticalAccuracy ?? 0) > 0 && altitude?.isFinite == true ? altitude : nil
        self.speed = nonnegative(speed)
        self.speedAccuracy = self.speed == nil ? nil : nonnegative(speedAccuracy)
        self.course = nonnegative(course).flatMap { $0 < 360 ? $0 : nil }
        self.courseAccuracy = self.course == nil ? nil : nonnegative(courseAccuracy)
    }

    /// Which way the rider is going, or nil when too slow or too unsure for it to mean anything.
    public var travelCourse: Double? {
        guard let speed, speed >= 2.5, courseAccuracy.map({ $0 <= 45 }) ?? true else { return nil }
        return course
    }
}

/// A sample accepted as genuine, current evidence of the rider's position.
public struct AdmittedFix: Sendable, Equatable {
    public var sample: LocationSample
    /// The measurement time on the monotonic timeline.
    public var measuredAt: MonotonicInstant
    /// Evidence is stale from this instant on (strictly: `now >= expiresAt` is stale).
    public var expiresAt: MonotonicInstant

    public init(sample: LocationSample, measuredAt: MonotonicInstant, expiresAt: MonotonicInstant) {
        self.sample = sample
        self.measuredAt = measuredAt
        self.expiresAt = expiresAt
    }

    public var fix: LocationFix {
        LocationFix(coordinate: sample.coordinate, horizontalAccuracy: sample.horizontalAccuracy, observedAt: measuredAt,
                    course: sample.travelCourse, speed: sample.speed)
    }
}

/// Turns Core Location callbacks into trusted fixes. Cached replays, samples from
/// the future, duplicates and out-of-order samples never advance guidance.
///
/// One paired clock reading `(receiptWall, receiptMonotonic)` is taken per callback:
/// `rawAge = receiptWall - timestamp`; samples aged `< -1 s` or `>= maxAge` are
/// rejected; `measuredAt = receiptMonotonic - max(rawAge, 0)` and
/// `expiresAt = measuredAt + maxAge`, so later wall-clock changes cannot extend it.
public struct LocationAdmission: Sendable {
    public static let maxAge: Duration = .seconds(5)
    public static let futureTolerance: TimeInterval = 1
    // Paired readings aren't atomic. Don't mistake small sampling differences for a clock correction.
    private static let receiptSkewTolerance: TimeInterval = 0.05

    public enum Rejection: Error, Sendable, Equatable {
        case invalidAccuracy
        case tooOld
        case fromTheFuture
        case notNewer
    }

    private var lastAccepted: (timestamp: Date, measuredAt: MonotonicInstant,
                               wall: Date, monotonic: MonotonicInstant)?

    public init() {}

    public mutating func admit(_ sample: LocationSample, receiptWall: Date,
                               receiptMonotonic: MonotonicInstant) -> Result<AdmittedFix, Rejection> {
        guard sample.horizontalAccuracy.isFinite, sample.horizontalAccuracy >= 0 else { return .failure(.invalidAccuracy) }
        let rawAge = receiptWall.timeIntervalSince(sample.timestamp)
        guard rawAge >= -Self.futureTolerance else { return .failure(.fromTheFuture) }
        guard rawAge < Self.maxAge.seconds else { return .failure(.tooOld) }
        let measuredAt = receiptMonotonic + .seconds(-max(rawAge, 0))
        if let last = lastAccepted {
            guard sample.timestamp != last.timestamp, measuredAt > last.measuredAt else { return .failure(.notNewer) }
            if sample.timestamp < last.timestamp {
                let monotonicElapsed = receiptMonotonic.duration(since: last.monotonic).seconds
                let wallElapsed = receiptWall.timeIntervalSince(last.wall)
                guard wallElapsed < monotonicElapsed - Self.receiptSkewTolerance else { return .failure(.notNewer) }
            }
        }
        lastAccepted = (sample.timestamp, measuredAt, receiptWall, receiptMonotonic)
        return .success(AdmittedFix(sample: sample, measuredAt: measuredAt, expiresAt: measuredAt + Self.maxAge))
    }

    /// A new journey: an older sample may be valid again for a different consumer.
    public mutating func reset() {
        lastAccepted = nil
    }
}

/// How current and precise a position must be before a route is requested from it.
public struct FixRequirement: Sendable, Equatable {
    public var maxAge: TimeInterval
    public var maxAccuracy: Double
    /// The sample must be measured after this moment (e.g. after the rider tapped Resume).
    public var measuredAfter: Date?

    public init(maxAge: TimeInterval, maxAccuracy: Double, measuredAfter: Date? = nil) {
        self.maxAge = maxAge
        self.maxAccuracy = maxAccuracy
        self.measuredAfter = measuredAfter
    }

    /// First route of a new ride: a recent, roughly placed origin is enough.
    public static let initial = FixRequirement(maxAge: 30, maxAccuracy: 100)
    /// Reroute, recovery, next leg and Start: the guidance standard.
    public static let current = FixRequirement(maxAge: 5, maxAccuracy: 50)

    public func accepts(_ sample: LocationSample, now: Date) -> Bool {
        sample.horizontalAccuracy >= 0 && sample.horizontalAccuracy <= maxAccuracy
            && now.timeIntervalSince(sample.timestamp) < maxAge
            && now.timeIntervalSince(sample.timestamp) >= -LocationAdmission.futureTolerance
            && measuredAfter.map { sample.timestamp >= $0 } ?? true
    }
}

extension Duration {
    /// Whole and fractional seconds as a Double.
    public var seconds: Double {
        Double(components.seconds) + Double(components.attoseconds) / 1e18
    }
}
