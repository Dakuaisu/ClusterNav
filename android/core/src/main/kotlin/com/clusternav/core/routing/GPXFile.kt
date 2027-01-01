package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.domain.roundHalfAwayFromZero
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.time.OffsetDateTime
import kotlin.math.abs

@Serializable
data class ElevationProfile(
    val ascent: Double,
    val descent: Double,
    val samples: List<Double>
) {
    val highest: Double get() = samples.maxOrNull() ?: 0.0

    val reversed: ElevationProfile
        get() = ElevationProfile(ascent = descent, descent = ascent, samples = samples.reversed())

    companion object {
        const val SAMPLE_COUNT = 80

        fun from(points: List<Pair<Coordinate, Double?>>, noiseMetres: Double = 5.0): ElevationProfile? {
            val known = mutableListOf<Pair<Double, Double>>()
            var along = 0.0
            for (i in points.indices) {
                if (i > 0) along += points[i - 1].first.distanceTo(points[i].first)
                points[i].second?.let { known.add(along to it) }
            }
            if (along <= 0.0 || known.size < 2 || known.size < 0.8 * points.size) return null
            var ascent = 0.0
            var descent = 0.0
            var reference = known[0].second
            for ((_, height) in known) {
                if (abs(height - reference) >= noiseMetres) {
                    if (height > reference) ascent += height - reference else descent += reference - height
                    reference = height
                }
            }
            var next = 1
            val samples = (0 until SAMPLE_COUNT).map { i ->
                val at = along * i.toDouble() / (SAMPLE_COUNT - 1).toDouble()
                while (next < known.size - 1 && known[next].first < at) next++
                val a = known[next - 1]
                val b = known[next]
                val t = if (b.first > a.first) ((at - a.first) / (b.first - a.first)).coerceIn(0.0, 1.0) else 0.0
                (a.second + (b.second - a.second) * t).roundHalfAwayFromZero()
            }
            return ElevationProfile(ascent.roundHalfAwayFromZero(), descent.roundHalfAwayFromZero(), samples)
        }
    }
}

data class GPXFile(
    val name: String?,
    val points: List<Coordinate>,
    val distanceMetres: Double,
    val gaps: List<Int>,
    val longestGapMetres: Double,
    val recordedSeconds: Double?,
    val elevation: ElevationProfile?,
    val waypoints: List<RouteWaypoint>
) {
    sealed class Problem(message: String) : Exception(message) {
        class TooLarge : Problem("GPX file is too large")
        class Unreadable : Problem("GPX file couldn't be read")
        class NoLine : Problem("GPX file has no usable track or route line")
        class TooSparse : Problem("GPX points are too far apart to follow roads")
    }

    companion object {
        const val MAX_BYTES = 40_000_000
        const val MAX_POINTS = 10_000
        const val MINIMUM_SPACING_METRES = 5.0
        const val MAX_AVERAGE_SPACING_METRES = 200.0
        const val MINIMUM_GAP_METRES = 100.0

        fun generated(
            points: List<Coordinate>,
            name: String? = null,
            seconds: Double? = null
        ): GPXFile {
            val dense = densified(points)
            val line = thinned(listOf(dense)).firstOrNull().orEmpty()
            if (line.size < 2) throw Problem.NoLine()
            val steps = (0 until line.size - 1).map { i -> line[i].distanceTo(line[i + 1]) }
            val distance = steps.sum()
            if (distance < 100.0) throw Problem.NoLine()
            val duration = seconds?.takeIf { it.isFinite() && it > 0.0 }
            return GPXFile(
                name = name?.take(FavouritesList.MAX_LABEL_LENGTH),
                points = line,
                distanceMetres = distance,
                gaps = emptyList(),
                longestGapMetres = steps.maxOrNull() ?: 0.0,
                recordedSeconds = duration,
                elevation = null,
                waypoints = emptyList()
            )
        }

        private fun densified(points: List<Coordinate>): List<Coordinate> {
            if (points.size < 2) return points
            val total = (0 until points.size - 1).sumOf { i -> points[i].distanceTo(points[i + 1]) }
            val spacing = maxOf(100.0, total / 8_000.0)
            val out = mutableListOf<Coordinate>()
            for (i in 0 until points.size - 1) {
                val a = points[i]
                val b = points[i + 1]
                out.add(a)
                val dist = a.distanceTo(b)
                val count = maxOf(1, kotlin.math.ceil(dist / spacing).toInt())
                val dLat = b.latitude - a.latitude
                val dLon = RoutePolyline.turn(a.longitude, b.longitude)
                for (s in 1 until count) {
                    val t = s.toDouble() / count.toDouble()
                    val lon = RoutePolyline.turn(0.0, a.longitude + dLon * t)
                    Coordinate.of(a.latitude + dLat * t, lon)?.let { out.add(it) }
                }
            }
            out.add(points.last())
            return out
        }

        fun parse(data: ByteArray): GPXFile {
            if (data.size > MAX_BYTES) throw Problem.TooLarge()
            val reader = Reader()
            try {
                GpxXmlGuard.parse(data, reader)
            } catch (_: Exception) {
                throw Problem.Unreadable()
            }
            reader.finish()
            if (!reader.sawGpx) throw Problem.Unreadable()

            val useTrack = reader.trackStats.rawPoints >= 2
            val rawSegments = if (useTrack) reader.track.filter { it.isNotEmpty() } else listOf(reader.route)
            val stats = if (useTrack) reader.trackStats else reader.routeStats
            val parts = thinned(rawSegments)
            val line = parts.flatten()
            if (line.size < 2) throw Problem.NoLine()

            val starts = mutableListOf<Int>()
            for (i in 0 until parts.size - 1) {
                starts.add((starts.lastOrNull() ?: 0) + parts[i].size)
            }
            val steps = (0 until line.size - 1).map { i -> line[i].distanceTo(line[i + 1]) }
            val distance = steps.sum()
            val jumps = starts.sumOf { steps[it - 1] }
            val ridingDistance = (distance - jumps).coerceAtLeast(0.0)
            if (ridingDistance < 100.0) throw Problem.NoLine()

            val rawNormalSteps = maxOf(stats.rawSteps, 1)
            if (stats.rawDistance > MAX_AVERAGE_SPACING_METRES * rawNormalSteps) throw Problem.TooSparse()

            val recordedSeconds = if (stats.timeCount == stats.rawPoints && stats.timeCount >= 2 &&
                stats.firstTimeMs != null && stats.lastTimeMs != null
            ) {
                val elapsed = (stats.lastTimeMs!! - stats.firstTimeMs!!) / 1000.0
                if (elapsed > 0.0 && (ridingDistance / elapsed) in 1.5..50.0) elapsed else null
            } else {
                null
            }
            return GPXFile(
                name = reader.name?.take(FavouritesList.MAX_LABEL_LENGTH),
                points = line,
                distanceMetres = ridingDistance,
                gaps = starts.filter { steps[it - 1] > MINIMUM_GAP_METRES },
                longestGapMetres = steps.maxOrNull() ?: 0.0,
                recordedSeconds = recordedSeconds,
                elevation = stats.toElevationProfile(),
                waypoints = RouteWaypoint.along(line, distance, reader.waypoints)
            )
        }

        private fun mergeContinuousSegments(segments: List<List<Coordinate>>): List<List<Coordinate>> {
            val nonEmpty = segments.filter { it.isNotEmpty() }
            if (nonEmpty.size <= 1) return nonEmpty
            val merged = mutableListOf<MutableList<Coordinate>>()
            for (seg in nonEmpty) {
                val prev = merged.lastOrNull()
                if (prev != null && prev.last().distanceTo(seg.first()) <= MINIMUM_GAP_METRES) {
                    val startIdx = if (prev.last() == seg.first()) 1 else 0
                    for (i in startIdx until seg.size) prev.add(seg[i])
                } else {
                    merged.add(seg.toMutableList())
                }
            }
            return merged
        }

        private fun mergeSegmentsToFit(segments: List<List<Coordinate>>): List<List<Coordinate>> {
            val merged = mergeContinuousSegments(segments)
            return if (merged.sumOf { minOf(it.size, 2) } <= MAX_POINTS) {
                merged
            } else {
                listOf(merged.flatten())
            }
        }

        internal fun thinned(segments: List<List<Coordinate>>): List<List<Coordinate>> {
            val input = if (segments.size > 1 && segments.sumOf { it.size } > MAX_POINTS) {
                mergeSegmentsToFit(segments)
            } else {
                segments
            }
            var spacing = MINIMUM_SPACING_METRES
            while (true) {
                val thin = thinWithSpacing(input, spacing)
                if (thin.sumOf { it.size } <= MAX_POINTS) return thin
                if (thin.all { it.size <= 2 }) {
                    val flattened = input.flatten()
                    return if (input.size > 1 && flattened.isNotEmpty()) {
                        thinned(listOf(flattened))
                    } else {
                        thin
                    }
                }
                spacing *= 1.5
            }
        }

        private fun thinWithSpacing(segments: List<List<Coordinate>>, spacing: Double): List<List<Coordinate>> =
            segments.map { points ->
                val kept = mutableListOf<Coordinate>()
                for (point in points) {
                    val last = kept.lastOrNull()
                    if (last == null || last.distanceTo(point) >= spacing) kept.add(point)
                }
                val end = points.lastOrNull()
                if (end != null && points.size > 1 && kept.isNotEmpty() && kept.last() != end) {
                    if (kept.size > 1 && kept.last().distanceTo(end) < MINIMUM_SPACING_METRES) {
                        kept[kept.lastIndex] = end
                    } else {
                        kept.add(end)
                    }
                }
                kept
            }

        private class StreamStats(private val noiseMetres: Double = 5.0) {
            var rawPoints = 0
            var rawSteps = 0
            var rawDistance = 0.0
            var timeCount = 0
            var firstTimeMs: Long? = null
            var lastTimeMs: Long? = null
            private var prevCoord: Coordinate? = null
            private var elevAlong = 0.0
            private var knownElev = 0
            private var ascent = 0.0
            private var descent = 0.0
            private var refElev: Double? = null
            private val elevSamples = mutableListOf<Pair<Double, Double>>()
            private var elevSampleStep = 0.0
            private var pendingElevSample: Pair<Double, Double>? = null

            fun startSegment() {
                prevCoord = null
            }

            fun record(coord: Coordinate, timeMs: Long?, elevation: Double?) {
                rawPoints += 1
                val prev = prevCoord
                val d = if (prev != null) prev.distanceTo(coord) else 0.0
                if (prev != null) {
                    rawSteps += 1
                    rawDistance += d
                    elevAlong += d
                }
                prevCoord = coord
                if (timeMs != null) {
                    timeCount += 1
                    if (firstTimeMs == null) firstTimeMs = timeMs
                    lastTimeMs = timeMs
                }
                if (elevation != null) {
                    knownElev += 1
                    val ref = refElev
                    if (ref == null) {
                        refElev = elevation
                    } else if (abs(elevation - ref) >= noiseMetres) {
                        if (elevation > ref) ascent += elevation - ref else descent += ref - elevation
                        refElev = elevation
                    }
                    val lastSample = elevSamples.lastOrNull()
                    if (lastSample == null || elevAlong - lastSample.first >= elevSampleStep) {
                        elevSamples.add(elevAlong to elevation)
                        pendingElevSample = null
                        if (elevSamples.size > 1_600) {
                            val compacted = mutableListOf<Pair<Double, Double>>()
                            for (i in elevSamples.indices) {
                                if (i == 0 || i == elevSamples.lastIndex || i % 2 == 0) compacted.add(elevSamples[i])
                            }
                            elevSamples.clear()
                            elevSamples.addAll(compacted)
                            elevSampleStep = if (elevAlong > 0.0) elevAlong / 800.0 else 0.0
                        }
                    } else {
                        pendingElevSample = elevAlong to elevation
                    }
                }
            }

            fun toElevationProfile(): ElevationProfile? {
                pendingElevSample?.let { tail ->
                    if (elevSamples.lastOrNull() != tail) elevSamples.add(tail)
                    pendingElevSample = null
                }
                if (elevAlong <= 0.0 || knownElev < 2 || knownElev < 0.8 * rawPoints || elevSamples.size < 2) {
                    return null
                }
                var next = 1
                val samples = (0 until ElevationProfile.SAMPLE_COUNT).map { i ->
                    val at = elevAlong * i.toDouble() / (ElevationProfile.SAMPLE_COUNT - 1).toDouble()
                    while (next < elevSamples.size - 1 && elevSamples[next].first < at) next++
                    val a = elevSamples[next - 1]
                    val b = elevSamples[next]
                    val t = if (b.first > a.first) ((at - a.first) / (b.first - a.first)).coerceIn(0.0, 1.0) else 0.0
                    (a.second + (b.second - a.second) * t).roundHalfAwayFromZero()
                }
                return ElevationProfile(ascent.roundHalfAwayFromZero(), descent.roundHalfAwayFromZero(), samples)
            }
        }

        private class Reader : DefaultHandler() {
            var sawGpx = false
            var name: String? = null
            val track = mutableListOf<MutableList<Coordinate>>()
            val route = mutableListOf<Coordinate>()
            val trackStats = StreamStats()
            val routeStats = StreamStats()
            val waypoints = mutableListOf<Triple<Coordinate, String, String>>()
            private var trackBuffered = 0
            private var trackSpacing = MINIMUM_SPACING_METRES
            private var trackFlattened = false
            private var routeSpacing = MINIMUM_SPACING_METRES
            private val path = mutableListOf<String>()
            private val text = StringBuilder()
            private var pendingCoord: Coordinate? = null
            private var pendingTime: Long? = null
            private var pendingElev: Double? = null
            private var pendingTrackTail: Coordinate? = null
            private var pendingRouteTail: Coordinate? = null
            private var pinCoord: Coordinate? = null
            private var pinName = ""
            private var pinSymbol = ""

            private fun local(qName: String, localName: String): String =
                localName.ifEmpty { qName.substringAfterLast(':') }

            private fun flushTrackTail() {
                val tail = pendingTrackTail ?: return
                pendingTrackTail = null
                val seg = track.lastOrNull() ?: return
                if (seg.lastOrNull() != tail) {
                    seg.add(tail)
                    trackBuffered += 1
                    compactTrackIfNeeded()
                }
            }

            private fun flushRouteTail() {
                val tail = pendingRouteTail ?: return
                pendingRouteTail = null
                if (route.lastOrNull() != tail) {
                    route.add(tail)
                    compactRouteIfNeeded()
                }
            }

            private fun compactTrackIfNeeded() {
                while (trackBuffered > MAX_POINTS) {
                    if (track.size > 1) {
                        val prevCount = track.size
                        val merged = mergeSegmentsToFit(track)
                        track.clear()
                        merged.forEach { track.add(it.toMutableList()) }
                        trackBuffered = track.sumOf { it.size }
                        if (track.size < prevCount) {
                            if (track.size == 1) trackFlattened = true
                            if (trackBuffered <= MAX_POINTS) break
                        }
                    }
                    trackSpacing *= 1.5
                    val compacted = thinWithSpacing(track, trackSpacing).filter { it.isNotEmpty() }
                    track.clear()
                    compacted.forEach { track.add(it.toMutableList()) }
                    trackBuffered = track.sumOf { it.size }
                    if (trackBuffered <= 2 || !trackSpacing.isFinite()) break
                }
            }

            private fun compactRouteIfNeeded() {
                while (route.size > MAX_POINTS) {
                    routeSpacing *= 1.5
                    val compacted = thinWithSpacing(listOf(route), routeSpacing).firstOrNull().orEmpty()
                    route.clear()
                    route.addAll(compacted)
                    if (route.size <= 2 || !routeSpacing.isFinite()) break
                }
            }

            fun finish() {
                flushTrackTail()
                flushRouteTail()
                track.removeAll { it.isEmpty() }
            }

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val elem = local(qName.orEmpty(), localName.orEmpty())
                path.add(elem)
                text.setLength(0)
                if (elem == "trkseg") {
                    pendingTrackTail = null
                    if (!trackFlattened || track.isEmpty()) {
                        track.add(mutableListOf())
                    }
                    trackStats.startSegment()
                }
                if (path.size == 1) sawGpx = elem == "gpx"
                if (elem == "trkpt" || elem == "rtept") {
                    pendingCoord = parseCoord(attributes)
                    pendingTime = null
                    pendingElev = null
                } else if (elem == "wpt" && waypoints.size < 2_000) {
                    pinCoord = parseCoord(attributes)
                    pinName = ""
                    pinSymbol = ""
                }
            }

            override fun characters(ch: CharArray?, start: Int, length: Int) {
                if (ch == null || length <= 0 || text.length >= 1_024) return
                val elem = path.lastOrNull() ?: return
                val parent = if (path.size >= 2) path[path.size - 2] else null
                val keep = (elem == "name" && parent in setOf("trk", "rte", "metadata", "wpt")) ||
                    ((elem == "time" || elem == "ele") && (parent == "trkpt" || parent == "rtept")) ||
                    ((elem == "sym" || elem == "type") && parent == "wpt")
                if (!keep) return
                val allowed = minOf(length, 1_024 - text.length)
                if (allowed > 0) text.append(ch, start, allowed)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val elem = path.lastOrNull()
                val parent = if (path.size >= 2) path[path.size - 2] else null
                val value = text.toString().trim()
                when {
                    elem == "name" && name == null && parent in setOf("trk", "rte", "metadata") -> {
                        if (value.isNotEmpty()) name = value
                    }
                    elem == "time" && (parent == "trkpt" || parent == "rtept") -> {
                        pendingTime = runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
                    }
                    elem == "ele" && (parent == "trkpt" || parent == "rtept") -> {
                        val ele = value.toDoubleOrNull()
                        pendingElev = ele?.takeIf { it in -500.0..9_000.0 }
                    }
                    elem == "name" && parent == "wpt" -> pinName = text.toString()
                    (elem == "sym" || elem == "type") && parent == "wpt" -> {
                        if (pinSymbol.length < 512) {
                            pinSymbol = (pinSymbol + " " + value).take(512)
                        }
                    }
                    elem == "wpt" -> {
                        pinCoord?.let { waypoints.add(Triple(it, pinName, pinSymbol)) }
                        pinCoord = null
                    }
                    elem == "trkseg" -> {
                        flushTrackTail()
                        val seg = track.lastOrNull()
                        if (seg != null && seg.isEmpty()) {
                            track.removeAt(track.lastIndex)
                        }
                    }
                    elem == "trkpt" -> {
                        val coord = pendingCoord
                        if (coord != null && track.isNotEmpty()) {
                            trackStats.record(coord, pendingTime, pendingElev)
                            val seg = track.last()
                            val last = seg.lastOrNull()
                            if (last == null || last.distanceTo(coord) >= trackSpacing) {
                                seg.add(coord)
                                pendingTrackTail = null
                                trackBuffered += 1
                                compactTrackIfNeeded()
                            } else if (last != coord) {
                                pendingTrackTail = coord
                            }
                        }
                        pendingCoord = null
                    }
                    elem == "rtept" -> {
                        val coord = pendingCoord
                        if (coord != null) {
                            routeStats.record(coord, pendingTime, pendingElev)
                            val last = route.lastOrNull()
                            if (last == null || last.distanceTo(coord) >= routeSpacing) {
                                route.add(coord)
                                pendingRouteTail = null
                                compactRouteIfNeeded()
                            } else if (last != coord) {
                                pendingRouteTail = coord
                            }
                        }
                        pendingCoord = null
                    }
                }
                if (path.isNotEmpty()) path.removeAt(path.lastIndex)
                text.setLength(0)
            }

            private fun parseCoord(attrs: Attributes?): Coordinate? {
                val lat = attrs?.getValue("lat")?.toDoubleOrNull() ?: return null
                val lon = attrs.getValue("lon")?.toDoubleOrNull() ?: return null
                return Coordinate.of(lat, lon)
            }
        }
    }
}
