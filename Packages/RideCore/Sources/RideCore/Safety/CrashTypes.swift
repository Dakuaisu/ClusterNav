import Foundation

public struct CrashVector: Sendable, Equatable {
    public var x: Double
    public var y: Double
    public var z: Double

    public init(x: Double, y: Double, z: Double) { (self.x, self.y, self.z) = (x, y, z) }

    var magnitude: Double { hypot(hypot(x, y), z) }
    var isFinite: Bool { x.isFinite && y.isFinite && z.isFinite && magnitude.isFinite }
    static func - (a: Self, b: Self) -> Self { Self(x: a.x - b.x, y: a.y - b.y, z: a.z - b.z) }
    func dot(_ other: Self) -> Double { x * other.x + y * other.y + z * other.z }
}

public struct CrashMotionSample: Sendable, Equatable {
    public var measuredAt: MonotonicInstant
    /// Total acceleration, including gravity, in g.
    public var totalAccelerationG: CrashVector
    public var gravityG: CrashVector
    public var rotationRadians: CrashVector

    public init(measuredAt: MonotonicInstant, totalAccelerationG: CrashVector, gravityG: CrashVector, rotationRadians: CrashVector) {
        self.measuredAt = measuredAt
        self.totalAccelerationG = totalAccelerationG
        self.gravityG = gravityG
        self.rotationRadians = rotationRadians
    }
}

public struct CrashTuning: Sendable {
    public var impactG = 3.5
    public var freeFallG = 0.3
    public var minimumFreeFall: Duration = .milliseconds(30)
    public var beforeImpact: Duration = .milliseconds(100)
    public var afterImpact: Duration = .milliseconds(500)
    public var maximumRelatedLandingDelay: Duration = .seconds(2)
    public var filterAlpha = 0.2
    public var minimumRideSpeed = 20.0 / 3.6
    public var maximumStoppedSpeed = 1.5
    public var maximumPositionAccuracy = 50.0
    public var maximumSpeedAccuracy = 3.0
    public var maximumGPSAge: Duration = .seconds(5)
    public var maximumFallbackPositionAccuracy = 15.0
    public var maximumPositionSampleGap: Duration = .seconds(2)
    public var minimumPositionSampleSpan: Duration = .milliseconds(3_900)
    public var minimumPositionSamples = 5
    public var maximumPositionSamples = 16
    public var maximumPositionClusterDiameter = 30.0
    public var positionDirectionSamples = 4
    public var minimumPositionDirectionDistance = 0.25
    public var minimumPositionDirectionCoherence = 0.85
    public var positionPatternSamples = 5
    public var minimumPositionTurnSine = 0.7
    public var minimumPositionReverseCosine = 0.97
    public var maximumPositionLoopClosureRatio = 0.05
    public var minimumPositionLoopTravelRatio = 2.0
    public var positionTrendUncertaintyFactor = 1.0
    public var positionPersistentTrendSamples = 6
    public var minimumPositionPersistentDrift = 0.45
    public var maximumMotionAge: Duration = .milliseconds(500)
    public var motionFutureTolerance = 0.05
    public var maximumMotionGap: Duration = .milliseconds(250)
    public var stillAccelerationG = 0.18
    public var stillRotationRadians = 0.35
    public var tiltedRotationRadians = 0.65
    public var tiltCosine = 0.5
    public var minimumGravityG = 0.3
    public var stillness: Duration = .seconds(5)
    public var confirmationLimit: Duration = .seconds(12)
    public var maximumHistorySamples = 128

    public init() {}
}

public struct CrashPeak: Sendable, Equatable {
    public let measuredAt: MonotonicInstant
    public let peakG: Double
    public let suspectedDrop: Bool
    public let speedBeforeMetresPerSecond: Double?
}

public struct CrashEvidence: Sendable, Equatable {
    public let measuredAt: MonotonicInstant
    public let peakG: Double
    public let speedBeforeMetresPerSecond: Double
    public let speedAfterMetresPerSecond: Double
    public let suspectedDrop: Bool
    public let tilted: Bool
}
