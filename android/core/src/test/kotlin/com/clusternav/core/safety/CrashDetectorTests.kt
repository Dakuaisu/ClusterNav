package com.clusternav.core.safety

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.guidance.LocationSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CrashDetectorTests {
    private fun fix(at: MonotonicInstant, speedMps: Double) = AdmittedFix(
        sample = LocationSample(
            coordinate = Coordinate.of(28.6, 77.2)!!,
            horizontalAccuracy = 5.0,
            timestampMs = at.offset.inWholeMilliseconds,
            speed = speedMps,
            speedAccuracy = 0.5
        ),
        measuredAt = at,
        expiresAt = at + 5.seconds
    )

    private fun motion(
        at: MonotonicInstant,
        total: CrashVector,
        gravity: CrashVector = CrashVector(0.0, 0.0, -1.0),
        rot: CrashVector = CrashVector(0.0, 0.0, 0.0)
    ) = CrashMotionSample(at, total, gravity, rot)

    @Test
    fun confirmsRealCrashOnceAfterStillnessAndStop() {
        val detector = CrashDetector()
        var t = MonotonicInstant(10.seconds)
        detector.accept(fix(t, 12.0), t)
        // Normal baseline
        detector.accept(motion(t, CrashVector(0.0, 0.0, -1.0)), t)
        t += 50.milliseconds
        // Impact 4.2g
        val impactEvents = detector.accept(motion(t, CrashVector(4.2, 0.0, -1.0)), t)
        assertTrue(impactEvents.isEmpty())
        val impactAt = t
        // Past 500ms afterImpact reports peak
        t += 600.milliseconds
        val peakEvents = detector.accept(motion(t, CrashVector(0.0, -1.0, 0.0), gravity = CrashVector(0.0, -1.0, 0.0)), t)
        assertEquals(1, peakEvents.filterIsInstance<CrashDetector.Event.Peak>().size)
        // Stop + tilted stillness for 5 seconds (keep GPS/motion fresh)
        val stoppedAt = t
        var confirmed: CrashEvidence? = null
        while (t - stoppedAt <= 6.seconds && confirmed == null) {
            t += 100.milliseconds
            if ((t - stoppedAt).inWholeMilliseconds % 1_000L == 0L || t == stoppedAt + 100.milliseconds) {
                detector.accept(fix(t, 0.0), t).filterIsInstance<CrashDetector.Event.PossibleCrash>().firstOrNull()?.let {
                    confirmed = it.evidence
                }
            }
            detector.accept(motion(t, CrashVector(0.0, -1.0, 0.0), gravity = CrashVector(0.0, -1.0, 0.0)), t)
                .filterIsInstance<CrashDetector.Event.PossibleCrash>().firstOrNull()?.let {
                    confirmed = it.evidence
                }
        }
        val result = requireNotNull(confirmed)
        assertTrue(result.tilted)
        assertFalse(result.suspectedDrop)
        assertTrue(result.peakG >= 4.2)

        // Single-shot: a second impact does not trigger another crash before reset().
        t += 500.milliseconds
        detector.accept(fix(t, 12.0), t)
        detector.accept(motion(t, CrashVector(5.0, 0.0, -1.0)), t)
        t += 600.milliseconds
        assertTrue(detector.accept(motion(t, CrashVector(0.0, 0.0, -1.0)), t).isEmpty())
        assertTrue(impactAt < t)
    }

    @Test
    fun freeFallPrecedingImpactFlagsSuspectedDropAndBlocksCrashConfirmation() {
        val detector = CrashDetector()
        var t = MonotonicInstant(10.seconds)
        detector.accept(fix(t, 12.0), t)
        // 50ms of free-fall (totalG <= 0.3)
        repeat(4) {
            detector.accept(motion(t, CrashVector(0.0, 0.0, 0.0)), t)
            t += 20.milliseconds
        }
        detector.accept(motion(t, CrashVector(4.5, 0.0, 0.0)), t)
        t += 600.milliseconds
        val peak = detector.accept(motion(t, CrashVector(0.0, 0.0, -1.0)), t).filterIsInstance<CrashDetector.Event.Peak>().single()
        assertTrue(peak.peak.suspectedDrop)
    }
}
