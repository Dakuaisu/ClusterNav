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
    val cleanTitle: String?
        get() = title?.takeIf { it.isNotEmpty() }?.take(RideDestination.MAX_LABEL_LENGTH)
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
        const val MAX_SPEED = 85.0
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
    val points: List<TrackPoint>,
    val startedAtMs: Long = 0L,
    val endedAtMs: Long? = null,
    val complete: Boolean = true,
    val about: RideAbout? = null,
    val consentEpoch: String = "local"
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

    val estimatedMetres: Double
        get() {
            var total = 0.0
            for (segment in segments) {
                for (i in 1 until segment.size) {
                    val a = segment[i - 1].coordinate ?: continue
                    val b = segment[i].coordinate ?: continue
                    total += a.distanceTo(b)
                }
            }
            return total
        }

    val highestMetres: Double?
        get() = points.mapNotNull { it.altitudeMetres?.takeIf { a -> a.isFinite() } }.maxOrNull()

    val averageKmh: Double?
        get() {
            val speeds = points.mapNotNull { it.speedMps?.takeIf { s -> s.isFinite() && s >= 0.0 } }
            return if (speeds.isEmpty()) null else speeds.average() * 3.6
        }

    val maximumKmh: Double?
        get() = points.mapNotNull { it.speedMps?.takeIf { s -> s.isFinite() && s >= 0.0 } }.maxOrNull()?.times(3.6)

    companion object {
        const val MAX_TRACKS = 100
        const val MAX_POINTS_PER_TRACK = 20_000
        const val SEGMENT_GAP_MS = 5_000L
        const val CHECKPOINT_INTERVAL_MS = 20_000L
    }
}

@Serializable
data class RideTrackMetadata(
    val rideId: RideId,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val complete: Boolean = true,
    val pointCount: Int = 0,
    val segmentCount: Int = 0,
    val distanceMetres: Double? = null,
    val averageKmh: Double? = null,
    val maximumKmh: Double? = null,
    val highestMetres: Double? = null,
    val about: RideAbout? = null,
    val finishing: Boolean = false,
    val unreadable: Boolean = false
) {
    companion object {
        fun from(track: RideTrack): RideTrackMetadata {
            val firstTime = track.points.firstOrNull()?.timestampMs ?: 0L
            return RideTrackMetadata(
                rideId = track.rideId,
                startedAtMs = if (track.startedAtMs > 0L) track.startedAtMs else firstTime,
                endedAtMs = track.endedAtMs,
                complete = track.complete,
                pointCount = track.points.size,
                segmentCount = track.segments.count { it.isNotEmpty() },
                distanceMetres = if (track.points.size >= 2) track.estimatedMetres else null,
                averageKmh = track.averageKmh,
                maximumKmh = track.maximumKmh,
                highestMetres = track.highestMetres,
                about = track.about
            )
        }
    }
}

@Serializable
data class RideHistoryArchive(
    val rides: Int = 0,
    val metres: Double = 0.0,
    val seconds: Double = 0.0,
    val longestMetres: Double = 0.0,
    val ids: List<RideId> = emptyList()
) {
    fun adding(ride: RideSummary): RideHistoryArchive {
        if (ride.id in ids) return this
        val d = if (ride.estimatedMetres.isFinite()) maxOf(ride.estimatedMetres, 0.0) else 0.0
        val s = if (ride.activeSeconds.isFinite()) maxOf(ride.activeSeconds, 0.0) else 0.0
        return RideHistoryArchive(
            rides = rides + 1,
            metres = metres + d,
            seconds = seconds + s,
            longestMetres = maxOf(longestMetres, d),
            ids = ids + ride.id
        )
    }

    fun removing(ride: RideSummary, remainingLongestMetres: Double? = null): RideHistoryArchive {
        if (ride.id !in ids) return this
        val d = if (ride.estimatedMetres.isFinite()) maxOf(ride.estimatedMetres, 0.0) else 0.0
        val s = if (ride.activeSeconds.isFinite()) maxOf(ride.activeSeconds, 0.0) else 0.0
        val nextRides = (rides - 1).coerceAtLeast(0)
        val nextMetres = (metres - d).coerceAtLeast(0.0)
        return RideHistoryArchive(
            rides = nextRides,
            metres = nextMetres,
            seconds = (seconds - s).coerceAtLeast(0.0),
            longestMetres = when {
                nextRides == 0 -> 0.0
                remainingLongestMetres != null && remainingLongestMetres.isFinite() ->
                    remainingLongestMetres.coerceIn(0.0, nextMetres)
                else -> minOf(longestMetres, nextMetres)
            },
            ids = ids.filterNot { it == ride.id }
        )
    }
}

data class RideHistoryEntry(
    val id: RideId,
    val summary: RideSummary?,
    val track: RideTrackMetadata?
) {
    enum class Filter(val title: String) {
        ALL("All"),
        ROUTES("Routes"),
        GROUP("Group"),
        FREE("Free")
    }

    val about: RideAbout? get() = summary?.about ?: track?.about
    val isFree: Boolean get() = about?.isFree == true
    val inGroup: Boolean get() = about?.inGroup == true
    val isRoute: Boolean get() = about != null && !about!!.isFree

    val title: String
        get() = when {
            summary != null -> summary.title
            about?.cleanTitle != null -> about!!.cleanTitle!!
            isFree -> "Free ride"
            else -> "Ride"
        }

    val startedAtMs: Long
        get() = summary?.startedAtMs?.takeIf { it > 0L } ?: track?.startedAtMs?.takeIf { it > 0L } ?: 0L

    val estimatedMetres: Double
        get() = summary?.estimatedMetres ?: track?.distanceMetres ?: 0.0

    val activeSeconds: Double
        get() = summary?.activeSeconds ?: run {
            val start = startedAtMs
            if (start <= 0L) return@run 0.0
            val end = track?.endedAtMs ?: return@run 0.0
            ((end - start) / 1000.0).coerceAtLeast(0.0)
        }

    val highestMetres: Double?
        get() = track?.highestMetres

    fun matches(filter: Filter): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.ROUTES -> isRoute
        Filter.GROUP -> inGroup
        Filter.FREE -> isFree
    }

    fun matches(query: String, formattedDate: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return title.contains(q, ignoreCase = true) || formattedDate.contains(q, ignoreCase = true)
    }

    companion object {
        fun merged(summaries: List<RideSummary>, tracks: List<RideTrackMetadata>): List<RideHistoryEntry> {
            val summaryById = summaries.associateBy { it.id }
            val trackById = tracks.associateBy { it.rideId }
            val ids = (summaryById.keys + trackById.keys).toSet()
            return ids.map { id ->
                RideHistoryEntry(id = id, summary = summaryById[id], track = trackById[id])
            }.sortedByDescending { it.startedAtMs }
        }
    }
}

data class HistoryMetrics(
    val rideCount: Int,
    val totalMetres: Double,
    val totalSeconds: Double,
    val longestMetres: Double
) {
    companion object {
        private fun cleanMetric(value: Double): Double =
            if (value.isFinite() && value >= 0.0) value else 0.0

        fun compute(rides: List<RideSummary>): HistoryMetrics = HistoryMetrics(
            rideCount = rides.size,
            totalMetres = rides.sumOf { cleanMetric(it.estimatedMetres) },
            totalSeconds = rides.sumOf { cleanMetric(it.activeSeconds) },
            longestMetres = rides.maxOfOrNull { cleanMetric(it.estimatedMetres) } ?: 0.0
        )

        fun computeEntries(entries: List<RideHistoryEntry>, archive: RideHistoryArchive = RideHistoryArchive()): HistoryMetrics {
            val readable = entries.filter { !(it.summary == null && it.track?.unreadable == true) }
            val archivedIds = archive.ids.toHashSet()
            val unarchived = readable.filter { it.id !in archivedIds }
            val count = archive.rides + unarchived.size
            val metres = cleanMetric(archive.metres) + unarchived.sumOf { cleanMetric(it.estimatedMetres) }
            val seconds = cleanMetric(archive.seconds) + unarchived.sumOf { cleanMetric(it.activeSeconds) }
            val longest = maxOf(cleanMetric(archive.longestMetres), unarchived.maxOfOrNull { cleanMetric(it.estimatedMetres) } ?: 0.0)
            return HistoryMetrics(count, metres, seconds, longest)
        }
    }
}
