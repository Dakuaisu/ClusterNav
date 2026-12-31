package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.domain.roundHalfAwayFromZero
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.time.Instant
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.round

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
            if (containsForbiddenDtd(data)) throw Problem.Unreadable()
            val reader = Reader()
            try {
                val factory = SAXParserFactory.newInstance()
                factory.isNamespaceAware = true
                for (feature in listOf(
                    XMLConstants.FEATURE_SECURE_PROCESSING to true,
                    "http://apache.org/xml/features/disallow-doctype-decl" to true,
                    "http://xml.org/sax/features/external-general-entities" to false,
                    "http://xml.org/sax/features/external-parameter-entities" to false,
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
                )) {
                    try {
                        factory.setFeature(feature.first, feature.second)
                    } catch (_: Exception) {
                    }
                }
                val parser = factory.newSAXParser()
                val xmlReader = parser.xmlReader
                xmlReader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
                xmlReader.contentHandler = reader
                xmlReader.parse(InputSource(ByteArrayInputStream(data)))
            } catch (_: Exception) {
                throw Problem.Unreadable()
            }
            if (!reader.sawGpx) throw Problem.Unreadable()

            val trackTotal = reader.track.sumOf { it.size }
            val segments = if (trackTotal >= 2) reader.track.filter { it.isNotEmpty() } else listOf(reader.route)
            val raw = segments.flatten()
            val parts = thinned(segments.map { seg -> seg.map { it.coordinate } })
            val line = parts.flatten()
            if (line.size < 2) throw Problem.NoLine()

            val starts = mutableListOf<Int>()
            for (i in 0 until parts.size - 1) {
                starts.add((starts.lastOrNull() ?: 0) + parts[i].size)
            }
            val steps = (0 until line.size - 1).map { i -> line[i].distanceTo(line[i + 1]) }
            val distance = steps.sum()
            if (distance < 100.0) throw Problem.NoLine()

            val jumps = starts.sumOf { steps[it - 1] }
            val normalSteps = maxOf(steps.size - starts.size, 1)
            if (distance - jumps > MAX_AVERAGE_SPACING_METRES * normalSteps) throw Problem.TooSparse()

            val times = raw.mapNotNull { it.timeEpochMs }
            val recordedSeconds = if (times.size == raw.size && times.size >= 2) {
                val elapsed = (times.last() - times.first()) / 1000.0
                if (elapsed > 0.0 && (distance / elapsed) in 1.5..50.0) elapsed else null
            } else {
                null
            }
            return GPXFile(
                name = reader.name?.take(FavouritesList.MAX_LABEL_LENGTH),
                points = line,
                distanceMetres = distance,
                gaps = starts.filter { steps[it - 1] > MINIMUM_GAP_METRES },
                longestGapMetres = steps.maxOrNull() ?: 0.0,
                recordedSeconds = recordedSeconds,
                elevation = ElevationProfile.from(raw.map { it.coordinate to it.elevation }),
                waypoints = RouteWaypoint.along(line, distance, reader.waypoints)
            )
        }

        private fun containsForbiddenDtd(data: ByteArray): Boolean {
            return containsAsciiIgnoreCase(data, DOCTYPE_BYTES) || containsAsciiIgnoreCase(data, ENTITY_BYTES)
        }

        private fun containsAsciiIgnoreCase(haystack: ByteArray, needleLower: ByteArray): Boolean {
            val limit = haystack.size - needleLower.size
            if (limit < 0) return false
            var i = 0
            while (i <= limit) {
                if (haystack[i] == '<'.code.toByte()) {
                    var matched = true
                    for (j in 1 until needleLower.size) {
                        val b = haystack[i + j].toInt() and 0xFF
                        val lower = if (b in 'A'.code..'Z'.code) b + 32 else b
                        if (lower != (needleLower[j].toInt() and 0xFF)) {
                            matched = false
                            break
                        }
                    }
                    if (matched) return true
                }
                i++
            }
            return false
        }

        private val DOCTYPE_BYTES = "<!doctype".toByteArray(Charsets.US_ASCII)
        private val ENTITY_BYTES = "<!entity".toByteArray(Charsets.US_ASCII)

        internal fun thinned(segments: List<List<Coordinate>>): List<List<Coordinate>> {
            var spacing = MINIMUM_SPACING_METRES
            while (true) {
                val thin = segments.map { points ->
                    val kept = mutableListOf<Coordinate>()
                    for (point in points) {
                        val last = kept.lastOrNull()
                        if (last == null || last.distanceTo(point) >= spacing) kept.add(point)
                    }
                    val end = points.lastOrNull()
                    if (end != null && kept.size > 1 && kept.last() != end) {
                        if (kept.last().distanceTo(end) < MINIMUM_SPACING_METRES) {
                            kept[kept.lastIndex] = end
                        } else {
                            kept.add(end)
                        }
                    }
                    kept
                }
                if (thin.sumOf { it.size } <= MAX_POINTS) return thin
                if (thin.all { it.size <= 2 }) return thinned(listOf(thin.flatten()))
                spacing *= 1.5
            }
        }

        private data class RawPoint(
            val coordinate: Coordinate,
            var timeEpochMs: Long? = null,
            var elevation: Double? = null
        )

        private class Reader : DefaultHandler() {
            var sawGpx = false
            var name: String? = null
            val track = mutableListOf<MutableList<RawPoint>>()
            val route = mutableListOf<RawPoint>()
            val waypoints = mutableListOf<Triple<Coordinate, String, String>>()
            private val path = mutableListOf<String>()
            private val text = StringBuilder()
            private var pending: RawPoint? = null
            private var pinCoord: Coordinate? = null
            private var pinName = ""
            private var pinSymbol = ""

            private fun local(qName: String, localName: String): String =
                localName.ifEmpty { qName.substringAfterLast(':') }

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val elem = local(qName.orEmpty(), localName.orEmpty())
                path.add(elem)
                text.setLength(0)
                if (elem == "trkseg") track.add(mutableListOf())
                if (path.size == 1) sawGpx = elem == "gpx"
                if (elem == "trkpt" || elem == "rtept") {
                    pending = parseCoord(attributes)?.let { RawPoint(it) }
                } else if (elem == "wpt" && waypoints.size < 2_000) {
                    pinCoord = parseCoord(attributes)
                    pinName = ""
                    pinSymbol = ""
                }
            }

            override fun characters(ch: CharArray?, start: Int, length: Int) {
                if (ch != null) text.append(ch, start, length)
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
                        pending?.timeEpochMs = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
                    }
                    elem == "ele" && (parent == "trkpt" || parent == "rtept") -> {
                        val ele = value.toDoubleOrNull()
                        pending?.elevation = ele?.takeIf { it in -500.0..9_000.0 }
                    }
                    elem == "name" && parent == "wpt" -> pinName = text.toString()
                    (elem == "sym" || elem == "type") && parent == "wpt" -> pinSymbol += " $value"
                    elem == "wpt" -> {
                        pinCoord?.let { waypoints.add(Triple(it, pinName, pinSymbol)) }
                        pinCoord = null
                    }
                    elem == "trkpt" -> {
                        val p = pending
                        if (p != null && track.isNotEmpty()) track.last().add(p)
                        pending = null
                    }
                    elem == "rtept" -> {
                        pending?.let { route.add(it) }
                        pending = null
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
