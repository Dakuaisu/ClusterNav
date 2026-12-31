package com.clusternav.core.safety

import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.AdmittedFix

/** Experimental evidence only; its thresholds have not been validated on a ride. */
class CrashDetector(val tuning: CrashTuning = CrashTuning()) {
    sealed class Event {
        data class Peak(val peak: CrashPeak) : Event()
        data class PossibleCrash(val evidence: CrashEvidence) : Event()
    }

    private data class Speed(
        val measuredAt: MonotonicInstant,
        val expiresAt: MonotonicInstant,
        val metresPerSecond: Double
    )

    private data class EarlierMotion(
        val at: MonotonicInstant,
        val totalG: Double,
        val gravity: CrashVector
    )

    private data class Candidate(
        val startedAt: MonotonicInstant,
        var peakAt: MonotonicInstant,
        var peakG: Double,
        val beforeSpeed: Double?,
        val suspectedDrop: Boolean,
        val referenceGravity: CrashVector?,
        var peakReported: Boolean = false,
        var stoppedSince: MonotonicInstant? = null,
        var stillSince: MonotonicInstant? = null,
        var tilted: Boolean = false
    )

    private var speed: Speed? = null
    private val earlierSpeeds = mutableListOf<Speed>()
    private var firstEvictedSpeed: Speed? = null
    private var secondEvictedAt: MonotonicInstant? = null
    private var lastEvictedSpeed: Speed? = null
    private var lastMotion: MonotonicInstant? = null
    private var filteredAcceleration: Double? = null
    private val history = mutableListOf<EarlierMotion>()
    private var aboveImpact = false
    private var candidate: Candidate? = null
    private var completed = false

    fun reset() {
        speed = null
        earlierSpeeds.clear()
        firstEvictedSpeed = null
        secondEvictedAt = null
        lastEvictedSpeed = null
        lastMotion = null
        filteredAcceleration = null
        history.clear()
        aboveImpact = false
        candidate = null
        completed = false
    }

    fun accept(fix: AdmittedFix, now: MonotonicInstant): List<Event> {
        val sample = fix.sample
        val value = sample.speed ?: return emptyList()
        val previous = currentSpeed(now)
        if (previous == null) {
            candidate?.stoppedSince = null
            candidate?.stillSince = null
            candidate?.tilted = false
        }
        val speedAcc = sample.speedAccuracy
        if (fix.measuredAt > now || now >= fix.expiresAt || (now - fix.measuredAt) >= tuning.maximumGPSAge ||
            !sample.horizontalAccuracy.isFinite() || sample.horizontalAccuracy !in 0.0..tuning.maximumPositionAccuracy ||
            !value.isFinite() || value < 0.0 ||
            (speedAcc != null && (!speedAcc.isFinite() || speedAcc < 0.0 || speedAcc > tuning.maximumSpeedAccuracy)) ||
            (speed != null && fix.measuredAt <= speed!!.measuredAt)
        ) {
            return emptyList()
        }
        candidate?.let { current ->
            if (value <= tuning.maximumStoppedSpeed && fix.measuredAt >= current.startedAt) {
                if (current.stoppedSince == null || previous == null ||
                    previous.metresPerSecond > tuning.maximumStoppedSpeed ||
                    previous.measuredAt < current.startedAt
                ) {
                    current.stoppedSince = fix.measuredAt
                    current.stillSince = null
                    current.tilted = false
                }
            } else {
                current.stoppedSince = null
                current.stillSince = null
                current.tilted = false
            }
        }
        speed?.let { prev ->
            earlierSpeeds.add(prev)
            if (earlierSpeeds.size > MAX_SPEED_HISTORY_SAMPLES) {
                val evicted = earlierSpeeds.removeAt(0)
                if (firstEvictedSpeed == null) {
                    firstEvictedSpeed = evicted
                } else if (secondEvictedAt == null) {
                    secondEvictedAt = evicted.measuredAt
                }
                lastEvictedSpeed = evicted
            }
        }
        val maxExpire = fix.measuredAt + tuning.maximumGPSAge
        speed = Speed(
            measuredAt = fix.measuredAt,
            expiresAt = if (fix.expiresAt < maxExpire) fix.expiresAt else maxExpire,
            metresPerSecond = value
        )
        return confirm(now)
    }

    fun accept(sample: CrashMotionSample, now: MonotonicInstant): List<Event> {
        val at = sample.measuredAt
        if (at > now || (now - at) >= tuning.maximumMotionAge ||
            !sample.totalAccelerationG.isFinite || !sample.gravityG.isFinite || !sample.rotationRadians.isFinite ||
            (lastMotion != null && at <= lastMotion!!)
        ) {
            return emptyList()
        }
        val total = sample.totalAccelerationG.magnitude
        val linear = (sample.totalAccelerationG - sample.gravityG).magnitude
        if (!linear.isFinite()) return emptyList()
        val prevMotion = lastMotion
        if (prevMotion != null && (at - prevMotion) > tuning.maximumMotionGap) {
            candidate?.stillSince = null
            candidate?.tilted = false
        }
        lastMotion = at
        val alpha = tuning.filterAlpha.coerceIn(0.0, 1.0)
        filteredAcceleration = filteredAcceleration?.let { it + alpha * (linear - it) } ?: linear
        history.removeAll { (at - it.at) > tuning.beforeImpact }

        val newImpact = total >= tuning.impactG && !aboveImpact
        val events = mutableListOf<Event>()
        candidate?.let { current ->
            if ((at - current.startedAt) > tuning.confirmationLimit) candidate = null
        }
        val current = candidate
        if (current != null) {
            val age = at - current.startedAt
            if (!current.peakReported && age <= tuning.afterImpact && total > current.peakG) {
                current.peakG = total
                current.peakAt = at
            }
            if (!current.peakReported && age >= tuning.afterImpact) {
                current.peakReported = true
                events.add(
                    Event.Peak(
                        CrashPeak(
                            measuredAt = current.peakAt,
                            peakG = current.peakG,
                            suspectedDrop = current.suspectedDrop,
                            speedBeforeMetresPerSecond = current.beforeSpeed
                        )
                    )
                )
            }
            val beforeAtNew = if (current.peakReported && age > tuning.afterImpact && newImpact &&
                !(hasFreeFall() && age <= tuning.maximumRelatedLandingDelay)
            ) {
                speedAtImpact(at)?.takeIf {
                    it.measuredAt > current.startedAt && it.metresPerSecond > tuning.minimumRideSpeed
                }
            } else {
                null
            }
            val newDrop = hasFreeFall()
            if (beforeAtNew != null && (current.suspectedDrop || current.beforeSpeed == null || !newDrop)) {
                candidate = Candidate(
                    startedAt = at,
                    peakAt = at,
                    peakG = total,
                    beforeSpeed = beforeAtNew.metresPerSecond,
                    suspectedDrop = newDrop,
                    referenceGravity = history.lastOrNull()?.gravity
                )
            } else if (current.peakReported && (current.suspectedDrop || current.beforeSpeed == null)) {
                candidate = null
            } else {
                if (current.peakReported) {
                    val tilted = current.referenceGravity?.let { isTilted(it, sample.gravityG) } ?: false
                    val rotation = sample.rotationRadians.magnitude
                    val quiet = (filteredAcceleration ?: Double.POSITIVE_INFINITY) <= tuning.stillAccelerationG
                    val stopped = (current.stoppedSince?.let { it <= at } == true) &&
                        (currentSpeed(now)?.let { it.metresPerSecond <= tuning.maximumStoppedSpeed } == true)
                    if (stopped && quiet &&
                        (rotation <= tuning.stillRotationRadians || (tilted && rotation <= tuning.tiltedRotationRadians))
                    ) {
                        if (current.stillSince == null) current.stillSince = at
                        current.tilted = current.tilted || tilted
                    } else {
                        current.stillSince = null
                        current.tilted = false
                        if (currentSpeed(now) == null) current.stoppedSince = null
                    }
                }
                events.addAll(confirm(now))
            }
        } else if (!completed && newImpact) {
            val before = speedAtImpact(at)?.takeIf { it.metresPerSecond > tuning.minimumRideSpeed }?.metresPerSecond
            candidate = Candidate(
                startedAt = at,
                peakAt = at,
                peakG = total,
                beforeSpeed = before,
                suspectedDrop = hasFreeFall(),
                referenceGravity = history.lastOrNull()?.gravity
            )
        }
        aboveImpact = total >= tuning.impactG
        history.add(EarlierMotion(at = at, totalG = total, gravity = sample.gravityG))
        val limit = maxOf(1, tuning.maximumHistorySamples)
        if (history.size > limit) {
            history.subList(0, history.size - limit).clear()
        }
        return events
    }

    private fun confirm(now: MonotonicInstant): List<Event> {
        val current = candidate ?: return emptyList()
        val before = current.beforeSpeed ?: return emptyList()
        val stoppedSince = current.stoppedSince ?: return emptyList()
        val stillSince = current.stillSince ?: return emptyList()
        val latestMotion = lastMotion ?: return emptyList()
        val after = currentSpeed(now) ?: return emptyList()
        if (!current.peakReported || current.suspectedDrop ||
            stillSince < stoppedSince ||
            (now - current.startedAt) > tuning.confirmationLimit ||
            (now - stillSince) < tuning.stillness ||
            now < latestMotion || (now - latestMotion) > tuning.maximumMotionGap ||
            after.measuredAt < current.startedAt || after.metresPerSecond > tuning.maximumStoppedSpeed
        ) {
            return emptyList()
        }
        completed = true
        candidate = null
        return listOf(
            Event.PossibleCrash(
                CrashEvidence(
                    measuredAt = current.peakAt,
                    peakG = current.peakG,
                    speedBeforeMetresPerSecond = before,
                    speedAfterMetresPerSecond = after.metresPerSecond,
                    suspectedDrop = false,
                    tilted = current.tilted
                )
            )
        )
    }

    private fun currentSpeed(now: MonotonicInstant): Speed? {
        val s = speed ?: return null
        return s.takeIf { it.measuredAt <= now && now < it.expiresAt }
    }

    private fun speedAtImpact(at: MonotonicInstant): Speed? {
        val preceding = speed?.takeIf { it.measuredAt <= at }
            ?: earlierSpeeds.lastOrNull { it.measuredAt <= at }
            ?: lastEvictedSpeed?.takeIf { it.measuredAt <= at }
            ?: firstEvictedSpeed?.takeIf {
                it.measuredAt <= at && (secondEvictedAt == null || at < secondEvictedAt!!)
            }
        // An expired newer fix still supersedes an older, longer-lived fix.
        return preceding?.takeIf { at < it.expiresAt }
    }

    private fun hasFreeFall(): Boolean {
        var start: MonotonicInstant? = null
        var previous: MonotonicInstant? = null
        for (sample in history) {
            if (sample.totalG <= tuning.freeFallG) {
                if (previous != null && (sample.at - previous) > tuning.maximumMotionGap) start = null
                if (start == null) start = sample.at
                if ((sample.at - start) >= tuning.minimumFreeFall) return true
                previous = sample.at
            } else {
                start = null
                previous = null
            }
        }
        return false
    }

    private fun isTilted(old: CrashVector, current: CrashVector): Boolean {
        val a = old.magnitude
        val b = current.magnitude
        if (a < tuning.minimumGravityG || b < tuning.minimumGravityG) return false
        return old.dot(current) / a / b <= tuning.tiltCosine
    }

    companion object {
        private const val MAX_SPEED_HISTORY_SAMPLES = 128
    }
}
