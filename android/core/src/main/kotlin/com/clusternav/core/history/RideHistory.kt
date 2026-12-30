package com.clusternav.core.history

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.guidance.secondsDouble
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Serializable
data class RideAbout(
    val title: String? = null,
    val isFree: Boolean = false,
    val inGroup: Boolean = false
) {
    val cleanTitle: String? = title?.takeIf { it.isNotEmpty() }?.take(RideDestination.MAX_LABEL_LENGTH)
}

@Serializable
data class RideSummary(
    val id: RideId,
    val title: String = "Ride",
    val startedAtMs: Long,
    val lastObservedAtMs: Long,
    val activeSeconds: Double,
    val estimatedMetres: Double,
    val outcome: Outcome,
    val revision: Int,
    val consentEpoch: String,
    val about: RideAbout? = null
) {
    @Serializable
    enum class Outcome {
        COMPLETED,
        ENDED_BY_RIDER,
        INTERRUPTED;

        val isTerminal: Boolean get() = this != INTERRUPTED
    }
}

class RideAccumulator(
    baselineSeconds: Double = 0.0,
    baselineMetres: Double = 0.0
) {
    var activeSeconds: Double = baselineSeconds
        private set
    var estimatedMetres: Double = baselineMetres
        private set

    private data class Place(val coordinate: Coordinate, val accuracy: Double, val at: MonotonicInstant)
    private var anchor: Place? = null
    private var suspect: Place? = null
    private var lastSeen: MonotonicInstant? = null
    private var lastGood: MonotonicInstant? = null

    fun add(fix: LocationFix) {
        val at = fix.observedAt
        val prevSeen = lastSeen
        if (prevSeen != null) {
            if (at <= prevSeen) return
            val gap = at - prevSeen
            if (gap <= MAX_GAP) activeSeconds += gap.secondsDouble
        }
        lastSeen = at
        if (!(fix.horizontalAccuracy >= 0.0 && fix.horizontalAccuracy <= MAX_ACCURACY)) return
        val here = Place(fix.coordinate, fix.horizontalAccuracy, at)
        val isBroken = lastGood?.let { (at - it) > MAX_GAP } ?: true
        lastGood = at
        val currentAnchor = anchor
        if (currentAnchor == null || isBroken) {
            anchor = here
            suspect = null
            return
        }
        val stepFromAnchor = step(currentAnchor, here)
        if (stepFromAnchor != null) {
            suspect = null
            if (stepFromAnchor > 0.0) {
                estimatedMetres += stepFromAnchor
                anchor = here
            }
            return
        }
        val currentSuspect = suspect
        val stepFromSuspect = currentSuspect?.let { step(it, here) }
        if (stepFromSuspect != null) {
            estimatedMetres += stepFromSuspect
            anchor = here
            suspect = null
        } else {
            suspect = here
        }
    }

    fun breakSegment() {
        anchor = null
        suspect = null
        lastSeen = null
        lastGood = null
    }

    private fun step(a: Place, b: Place): Double? {
        val metres = b.coordinate.distanceTo(a.coordinate)
        val seconds = (b.at - a.at).secondsDouble
        if (metres <= maxOf(MIN_STEP, a.accuracy + b.accuracy)) return 0.0
        return if (seconds > 0.0 && metres / seconds <= MAX_SPEED) metres else null
    }

    companion object {
        const val MAX_ACCURACY = 25.0
        val MAX_GAP: Duration = 120.seconds
        const val MAX_SPEED = 45.0
        const val MIN_STEP = 5.0
    }
}

object RideHistoryPolicy {
    const val MAX_RIDES = 100
    const val MAX_AGE_MS: Long = 30L * 24L * 60L * 60L * 1000L

    fun pruned(rides: List<RideSummary>, nowMs: Long): List<RideSummary> {
        val best = mutableMapOf<RideId, RideSummary>()
        for (ride in rides) {
            if (nowMs - ride.lastObservedAtMs >= MAX_AGE_MS) continue
            val existing = best[ride.id]
            if (existing == null || ride.revision > existing.revision) {
                best[ride.id] = ride
            }
        }
        return best.values.sortedByDescending { it.startedAtMs }.take(MAX_RIDES)
    }
}

@Serializable
data class TrackPoint(
    val latitude: Double,
    val longitude: Double,
    val timestampMs: Long,
    val speedMps: Double? = null,
    val altitudeMetres: Double? = null,
    val newSegment: Boolean = false
) {
    val coordinate: Coordinate? get() = Coordinate.of(latitude, longitude)
}

@Serializable
data class RideTrack(
    val rideId: RideId,
    val points: List<TrackPoint>
) {
    val segments: List<List<TrackPoint>>
        get() {
            if (points.isEmpty()) return emptyList()
            val out = mutableListOf<MutableList<TrackPoint>>()
            for (pt in points) {
                if (out.isEmpty() || pt.newSegment) out.add(mutableListOf())
                out.last().add(pt)
            }
            return out
        }

    val coordinates: List<Coordinate> get() = points.mapNotNull { it.coordinate }

    val gapIndices: List<Int>
        get() = buildList {
            for (i in 1 until points.size) {
                if (points[i].newSegment) add(i)
            }
        }

    companion object {
        const val MAX_TRACKS = 100
        const val MAX_POINTS_PER_TRACK = 20_000
    }
}

data class HistoryMetrics(
    val rideCount: Int,
    val totalMetres: Double,
    val totalSeconds: Double,
    val longestMetres: Double
) {
    companion object {
        fun compute(rides: List<RideSummary>): HistoryMetrics = HistoryMetrics(
            rideCount = rides.size,
            totalMetres = rides.sumOf { it.estimatedMetres },
            totalSeconds = rides.sumOf { it.activeSeconds },
            longestMetres = rides.maxOfOrNull { it.estimatedMetres } ?: 0.0
        )
    }
}
