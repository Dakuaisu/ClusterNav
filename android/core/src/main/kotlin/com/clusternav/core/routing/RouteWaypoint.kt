package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

@Serializable
data class RouteWaypoint(
    val at: Coordinate,
    val name: String,
    val kind: Kind,
    val alongMetres: Double
) {
    @Serializable
    enum class Kind { FUEL, FOOD, VIEW, PASS, SLEEP, CAMP, PARKING, OTHER }

    companion object {
        const val MAX_COUNT = 100
        const val MAX_NAME_LENGTH = 40
        const val MAX_OFF_ROUTE_METRES = 2_000.0

        private val keywords: List<Pair<Kind, Set<String>>> = listOf(
            Kind.FUEL to setOf("gas", "fuel", "petrol"),
            Kind.FOOD to setOf("restaurant", "food", "cafe", "café", "coffee", "chai", "tea", "dhaba", "diner", "bakery"),
            Kind.CAMP to setOf("camp", "campground", "campsite", "camping"),
            Kind.SLEEP to setOf("hotel", "lodging", "lodge", "hostel", "homestay"),
            Kind.PARKING to setOf("parking"),
            Kind.VIEW to setOf("view", "viewpoint", "scenic", "overlook", "panorama", "lookout"),
            Kind.PASS to setOf("pass", "summit", "peak", "mountain", "ghat")
        )

        fun kind(symbol: String, name: String): Kind {
            for (text in listOf(symbol, name)) {
                val words = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }.toSet()
                val match = keywords.firstOrNull { (_, kws) -> kws.any { it in words } }
                if (match != null) return match.first
            }
            return Kind.OTHER
        }

        private data class Box(
            val minLat: Double,
            val maxLat: Double,
            val minLon: Double,
            val maxLon: Double,
            val checkLon: Boolean
        ) {
            fun contains(c: Coordinate): Boolean =
                c.latitude in minLat..maxLat && (!checkLon || c.longitude in minLon..maxLon)
        }

        private fun paddedBox(line: List<Coordinate>, start: Int, endExclusive: Int, padMetres: Double): Box {
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            var wraps = false
            for (i in start until endExclusive) {
                val p = line[i]
                if (p.latitude < minLat) minLat = p.latitude
                if (p.latitude > maxLat) maxLat = p.latitude
                if (p.longitude < minLon) minLon = p.longitude
                if (p.longitude > maxLon) maxLon = p.longitude
                if (i > start && abs(p.longitude - line[i - 1].longitude) > 180.0) wraps = true
            }
            val latPad = padMetres / 110_574.0 + 0.002
            val maxAbsLat = maxOf(abs(minLat), abs(maxLat))
            val cosLat = cos(maxAbsLat * PI / 180.0)
            val lonPad = if (cosLat >= 0.05) padMetres / (111_320.0 * cosLat) + 0.002 else 360.0
            val checkLon = !wraps &&
                cosLat >= 0.05 &&
                (maxLon - minLon) <= 180.0 &&
                (minLon - lonPad) >= -180.0 &&
                (maxLon + lonPad) <= 180.0
            return Box(
                minLat = minLat - latPad,
                maxLat = maxLat + latPad,
                minLon = minLon - lonPad,
                maxLon = maxLon + lonPad,
                checkLon = checkLon
            )
        }

        private const val CHUNK_SEGMENTS = 64

        fun along(
            line: List<Coordinate>,
            metres: Double,
            found: List<Triple<Coordinate, String, String>>
        ): List<RouteWaypoint> {
            if (found.isEmpty() || !metres.isFinite() || metres < 0.0) return emptyList()
            val polyline = RoutePolyline.of(line) ?: return emptyList()
            val overall = paddedBox(line, 0, line.size, MAX_OFF_ROUTE_METRES)
            val chunks = if (line.size > CHUNK_SEGMENTS + 1) {
                buildList {
                    var start = 0
                    while (start < line.lastIndex) {
                        val end = minOf(start + CHUNK_SEGMENTS + 1, line.size)
                        add(paddedBox(line, start, end, MAX_OFF_ROUTE_METRES))
                        start += CHUNK_SEGMENTS
                    }
                }
            } else {
                emptyList()
            }
            return found.mapNotNull { (at, rawName, symbol) ->
                if (!overall.contains(at)) return@mapNotNull null
                if (chunks.isNotEmpty() && chunks.none { it.contains(at) }) return@mapNotNull null
                val near = polyline.project(at, 0.0, polyline.length) ?: return@mapNotNull null
                if (near.offset > MAX_OFF_ROUTE_METRES) return@mapNotNull null
                val unwrapped = rawName.replace('\n', ' ').replace('\r', ' ').trim()
                RouteWaypoint(
                    at = at,
                    name = unwrapped.take(MAX_NAME_LENGTH),
                    kind = kind(symbol, unwrapped),
                    alongMetres = near.along * metres / polyline.length
                )
            }.sortedBy { it.alongMetres }.take(MAX_COUNT)
        }
    }
}
