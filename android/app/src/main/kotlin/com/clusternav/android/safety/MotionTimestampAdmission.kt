package com.clusternav.android.safety

import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.safety.CrashTuning
import kotlin.math.max
import kotlin.math.ulp
import kotlin.time.Duration.Companion.nanoseconds

class MotionTimestampAdmission {
    private data class Reference(
        val uptimeSec: Double,
        val before: MonotonicInstant,
        val after: MonotonicInstant
    )

    private val tuning = CrashTuning()
    private var lastTimestampSec: Double? = null
    private var lastMeasured: MonotonicInstant? = null
    private val references = mutableListOf<Reference>()
    private var needsReference = true

    fun begin(
        receivedUptimeSec: Double?,
        before: MonotonicInstant,
        now: MonotonicInstant,
        preserveMonotonicFloor: Boolean = false
    ) {
        lastTimestampSec = null
        if (!preserveMonotonicFloor) {
            lastMeasured = null
        }
        references.clear()
        needsReference = true
        if (receivedUptimeSec == null || !receivedUptimeSec.isFinite() || receivedUptimeSec < 0.0 || before > now) return
        references.add(Reference(receivedUptimeSec, before, now))
        needsReference = false
    }

    fun accept(
        timestampSec: Double,
        receivedUptimeSec: Double?,
        before: MonotonicInstant,
        now: MonotonicInstant
    ): MonotonicInstant? {
        if (receivedUptimeSec == null || !receivedUptimeSec.isFinite() || receivedUptimeSec < 0.0 || before > now) {
            return null
        }
        val reading = Reference(receivedUptimeSec, before, now)
        if (needsReference) {
            references.add(reading)
            needsReference = false
            return null
        }
        val previous = references.lastOrNull()
        if (previous != null && (receivedUptimeSec < previous.uptimeSec || before < previous.after)) {
            references.clear()
            references.add(reading)
            return null
        }
        references.add(reading)
        if (references.size > MAX_REFERENCES) {
            references.subList(0, references.size - MAX_REFERENCES).clear()
        }
        if (!timestampSec.isFinite() || timestampSec < 0.0) return null
        val ageSec = receivedUptimeSec - timestampSec
        val leadRounding = 8.0 * max(receivedUptimeSec.ulp, timestampSec.ulp) + 2.0 * RAW_CLOCK_RESOLUTION
        val maxMotionAgeSec = tuning.maximumMotionAge.inWholeMilliseconds / 1_000.0
        if (ageSec + tuning.motionFutureToleranceSec < leadRounding || ageSec >= maxMotionAgeSec) return null
        if (lastTimestampSec != null && timestampSec <= lastTimestampSec!!) return null
        val ref = references.lastOrNull {
            it.uptimeSec + tuning.motionFutureToleranceSec + leadRounding < timestampSec
        } ?: return null
        val elapsedSec = (now - ref.before).inWholeNanoseconds / 1_000_000_000.0
        val awakeSec = receivedUptimeSec - ref.uptimeSec
        if (!elapsedSec.isFinite() || elapsedSec < 0.0 || !awakeSec.isFinite() || awakeSec < 0.0) return null
        val rounding = max(leadRounding, 8.0 * max(elapsedSec.ulp, awakeSec.ulp))
        val conservativeAgeSec = max(ageSec + tuning.motionFutureToleranceSec, 0.0) + max(elapsedSec - awakeSec, 0.0) + rounding
        if (!conservativeAgeSec.isFinite() || conservativeAgeSec >= maxMotionAgeSec) return null
        val measured = MonotonicInstant(now.offset - (conservativeAgeSec * 1_000_000_000.0).toLong().nanoseconds)
        if (lastMeasured != null && measured <= lastMeasured!!) return null
        lastTimestampSec = timestampSec
        lastMeasured = measured
        return measured
    }

    companion object {
        private const val MAX_REFERENCES = 128
        private const val RAW_CLOCK_RESOLUTION = 0.000_000_001
    }
}
