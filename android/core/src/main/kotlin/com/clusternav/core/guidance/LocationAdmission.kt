package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

val Duration.secondsDouble: Double
    get() = toDouble(DurationUnit.SECONDS)

data class LocationSample(
    val coordinate: Coordinate,
    val horizontalAccuracy: Double,
    val timestampMs: Long,
    val altitude: Double? = null,
    val verticalAccuracy: Double? = null,
    val speed: Double? = null,
    val speedAccuracy: Double? = null,
    val course: Double? = null,
    val courseAccuracy: Double? = null
) {
    val cleanVerticalAccuracy: Double? = nonnegative(verticalAccuracy)
    val cleanAltitude: Double? = if ((cleanVerticalAccuracy ?: 0.0) > 0.0 && altitude?.isFinite() == true) altitude else null
    val cleanSpeed: Double? = nonnegative(speed)
    val cleanSpeedAccuracy: Double? = if (cleanSpeed == null) null else nonnegative(speedAccuracy)
    val cleanCourse: Double? = nonnegative(course)?.let {
        when {
            it == 360.0 -> 0.0
            it < 360.0 -> it
            else -> null
        }
    }
    val cleanCourseAccuracy: Double? = if (cleanCourse == null) null else nonnegative(courseAccuracy)

    val travelCourse: Double?
        get() {
            val s = cleanSpeed ?: return null
            if (s < 2.5) return null
            val acc = cleanCourseAccuracy
            if (acc != null && acc > 45.0) return null
            return cleanCourse
        }

    companion object {
        private fun nonnegative(value: Double?): Double? =
            value?.takeIf { it.isFinite() && it >= 0.0 }
    }
}

data class AdmittedFix(
    val sample: LocationSample,
    val measuredAt: MonotonicInstant,
    val expiresAt: MonotonicInstant
) {
    val fix: LocationFix
        get() = LocationFix(
            coordinate = sample.coordinate,
            horizontalAccuracy = sample.horizontalAccuracy,
            observedAt = measuredAt,
            course = sample.travelCourse,
            speed = sample.cleanSpeed
        )
}

sealed class LocationAdmissionResult {
    data class Accepted(val admitted: AdmittedFix) : LocationAdmissionResult()
    data class Rejected(val reason: Rejection) : LocationAdmissionResult()

    enum class Rejection {
        INVALID_ACCURACY,
        TOO_OLD,
        FROM_THE_FUTURE,
        NOT_NEWER
    }
}

class LocationAdmission {
    private data class LastAccepted(
        val timestampMs: Long,
        val measuredAt: MonotonicInstant,
        val wallMs: Long,
        val monotonic: MonotonicInstant
    )

    private var lastAccepted: LastAccepted? = null

    fun admit(
        sample: LocationSample,
        receiptWallMs: Long,
        receiptMonotonic: MonotonicInstant
    ): LocationAdmissionResult {
        if (!sample.horizontalAccuracy.isFinite() || sample.horizontalAccuracy < 0.0) {
            return LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.INVALID_ACCURACY)
        }
        val rawAgeSec = (receiptWallMs - sample.timestampMs) / 1000.0
        if (rawAgeSec < -FUTURE_TOLERANCE_SEC) {
            return LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.FROM_THE_FUTURE)
        }
        if (rawAgeSec >= MAX_AGE.secondsDouble) {
            return LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.TOO_OLD)
        }
        val measuredAt = receiptMonotonic - maxOf(rawAgeSec, 0.0).seconds
        val last = lastAccepted
        if (last != null) {
            if (sample.timestampMs == last.timestampMs || measuredAt <= last.measuredAt) {
                return LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.NOT_NEWER)
            }
            if (sample.timestampMs < last.timestampMs) {
                val monotonicElapsed = (receiptMonotonic - last.monotonic).secondsDouble
                val wallElapsed = (receiptWallMs - last.wallMs) / 1000.0
                if (wallElapsed >= monotonicElapsed - RECEIPT_SKEW_TOLERANCE_SEC) {
                    return LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.NOT_NEWER)
                }
            }
        }
        lastAccepted = LastAccepted(sample.timestampMs, measuredAt, receiptWallMs, receiptMonotonic)
        return LocationAdmissionResult.Accepted(
            AdmittedFix(sample = sample, measuredAt = measuredAt, expiresAt = measuredAt + MAX_AGE)
        )
    }

    fun reset() {
        lastAccepted = null
    }

    companion object {
        val MAX_AGE: Duration = 5.seconds
        const val FUTURE_TOLERANCE_SEC = 1.0
        private const val RECEIPT_SKEW_TOLERANCE_SEC = 0.05
    }
}

data class FixRequirement(
    val maxAgeSec: Double,
    val maxAccuracy: Double,
    val measuredAfterMs: Long? = null
) {
    fun accepts(sample: LocationSample, nowMs: Long): Boolean {
        val ageSec = (nowMs - sample.timestampMs) / 1000.0
        return sample.horizontalAccuracy >= 0.0 &&
            sample.horizontalAccuracy <= maxAccuracy &&
            ageSec < maxAgeSec &&
            ageSec >= -LocationAdmission.FUTURE_TOLERANCE_SEC &&
            (measuredAfterMs == null || sample.timestampMs >= measuredAfterMs)
    }

    companion object {
        val INITIAL = FixRequirement(maxAgeSec = 30.0, maxAccuracy = 100.0)
        val CURRENT = FixRequirement(maxAgeSec = 5.0, maxAccuracy = 50.0)
    }
}
