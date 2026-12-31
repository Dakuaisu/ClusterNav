package com.clusternav.core.safety

import com.clusternav.core.domain.MonotonicInstant
import kotlin.math.hypot
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class CrashVector(
    val x: Double,
    val y: Double,
    val z: Double
) {
    val magnitude: Double get() = hypot(hypot(x, y), z)
    val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite() && magnitude.isFinite()

    operator fun minus(other: CrashVector): CrashVector =
        CrashVector(x = x - other.x, y = y - other.y, z = z - other.z)

    fun dot(other: CrashVector): Double = x * other.x + y * other.y + z * other.z
}

data class CrashMotionSample(
    val measuredAt: MonotonicInstant,
    /** Total acceleration, including gravity, in g. */
    val totalAccelerationG: CrashVector,
    val gravityG: CrashVector,
    val rotationRadians: CrashVector
)

data class CrashTuning(
    val impactG: Double = 3.5,
    val freeFallG: Double = 0.3,
    val minimumFreeFall: Duration = 30.milliseconds,
    val beforeImpact: Duration = 100.milliseconds,
    val afterImpact: Duration = 500.milliseconds,
    val maximumRelatedLandingDelay: Duration = 2.seconds,
    val filterAlpha: Double = 0.2,
    val minimumRideSpeed: Double = 20.0 / 3.6,
    val maximumStoppedSpeed: Double = 1.5,
    val maximumPositionAccuracy: Double = 50.0,
    val maximumSpeedAccuracy: Double = 3.0,
    val maximumGPSAge: Duration = 5.seconds,
    val maximumMotionAge: Duration = 500.milliseconds,
    val motionFutureToleranceSec: Double = 0.05,
    val maximumMotionGap: Duration = 250.milliseconds,
    val stillAccelerationG: Double = 0.18,
    val stillRotationRadians: Double = 0.35,
    val tiltedRotationRadians: Double = 0.65,
    val tiltCosine: Double = 0.5,
    val minimumGravityG: Double = 0.3,
    val stillness: Duration = 5.seconds,
    val confirmationLimit: Duration = 12.seconds,
    val maximumHistorySamples: Int = 128
)

data class CrashPeak(
    val measuredAt: MonotonicInstant,
    val peakG: Double,
    val suspectedDrop: Boolean,
    val speedBeforeMetresPerSecond: Double?
)

data class CrashEvidence(
    val measuredAt: MonotonicInstant,
    val peakG: Double,
    val speedBeforeMetresPerSecond: Double,
    val speedAfterMetresPerSecond: Double,
    val suspectedDrop: Boolean,
    val tilted: Boolean
)
