package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

@ConsistentCopyVisibility
@Serializable
data class BlockedRoad internal constructor(
    val points: List<Coordinate>
) {
    fun isUsedBy(route: List<Coordinate>): Boolean {
        if (!boundsOverlap(points, route, SAME_ROAD_METRES * 1.5)) return false
        val blocked = RoutePolyline.of(points) ?: return false
        val line = RouteLine.of(route) ?: return false
        val isShort = blocked.length <= ALONG_METRES
        val step = if (isShort) 5.0 else SAME_ROAD_METRES
        var run = 0.0
        var minAlong: Double? = null
        var maxAlong: Double? = null
        var along = 0.0
        while (along <= line.length) {
            val place = blocked.project(line.pointAt(along), 0.0, blocked.length)
            if (place == null || place.offset > SAME_ROAD_METRES) {
                run = 0.0
                minAlong = null
                maxAlong = null
                along += step
                continue
            }
            run += step
            if (!isShort && run > ALONG_METRES) return true
            minAlong = minOf(minAlong ?: place.along, place.along)
            maxAlong = maxOf(maxAlong ?: place.along, place.along)
            if (isShort && maxAlong - minAlong >= blocked.length * 0.6) return true
            along += step
        }
        return false
    }

    fun samples(spacing: Double = 60.0, inset: Double = 30.0): List<Coordinate> {
        val line = RouteLine.of(points) ?: return emptyList()
        if (!spacing.isFinite() || !inset.isFinite() || spacing < 1.0 || inset < 0.0 || line.length < 2.0 * inset) {
            return listOf(line.pointAt(line.length / 2.0))
        }
        val out = mutableListOf<Coordinate>()
        var along = inset
        while (along <= line.length - inset) {
            out.add(line.pointAt(along))
            along += spacing
        }
        return out
    }

    fun endOn(line: RouteLine, after: Double): Double? {
        if (!after.isFinite()) return null
        val ends = listOf(points.first(), points.last()).mapNotNull { line.along(it, after, SAME_ROAD_METRES) }
        if (ends.size != 2) return null
        val end = ends.maxOrNull() ?: return null
        return if (end > after) minOf(end + 50.0, line.length) else null
    }

    val waysRound: List<List<Coordinate>>
        get() {
            val line = RoutePolyline.of(points) ?: return emptyList()
            val bearing = line.bearing(0.0, minOf(50.0, line.length)) ?: return emptyList()
            return listOf(400.0, 1_000.0, 2_500.0).map { metres ->
                listOf(90.0, -90.0).mapNotNull { points.first().moved(metres, bearing + it) }
            }
        }

    companion object {
        const val SAME_ROAD_METRES = 20.0
        const val ALONG_METRES = 100.0

        fun of(points: List<Coordinate>): BlockedRoad? {
            if (RoutePolyline.of(points) == null) return null
            return BlockedRoad(points)
        }

        fun on(line: RouteLine, from: Double, metres: Double, speed: Double): BlockedRoad? {
            if (!from.isFinite() || !metres.isFinite() || metres <= 0.0 || !speed.isFinite()) return null
            val safeSpeed = speed.coerceAtLeast(0.0)
            return of(line.ahead(from + maxOf(50.0, safeSpeed * 5.0), metres))
        }

        private fun boundsOverlap(a: List<Coordinate>, b: List<Coordinate>, padMetres: Double): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            var aMinLat = Double.POSITIVE_INFINITY
            var aMaxLat = Double.NEGATIVE_INFINITY
            var aMinLon = Double.POSITIVE_INFINITY
            var aMaxLon = Double.NEGATIVE_INFINITY
            var aWraps = false
            for (i in a.indices) {
                val p = a[i]
                if (p.latitude < aMinLat) aMinLat = p.latitude
                if (p.latitude > aMaxLat) aMaxLat = p.latitude
                if (p.longitude < aMinLon) aMinLon = p.longitude
                if (p.longitude > aMaxLon) aMaxLon = p.longitude
                if (i > 0 && abs(p.longitude - a[i - 1].longitude) > 180.0) aWraps = true
            }
            var bMinLat = Double.POSITIVE_INFINITY
            var bMaxLat = Double.NEGATIVE_INFINITY
            var bMinLon = Double.POSITIVE_INFINITY
            var bMaxLon = Double.NEGATIVE_INFINITY
            var bWraps = false
            for (i in b.indices) {
                val p = b[i]
                if (p.latitude < bMinLat) bMinLat = p.latitude
                if (p.latitude > bMaxLat) bMaxLat = p.latitude
                if (p.longitude < bMinLon) bMinLon = p.longitude
                if (p.longitude > bMaxLon) bMaxLon = p.longitude
                if (i > 0 && abs(p.longitude - b[i - 1].longitude) > 180.0) bWraps = true
            }
            val latPad = padMetres / 110_574.0
            if (aMaxLat + latPad < bMinLat || bMaxLat + latPad < aMinLat) return false
            if (aWraps || bWraps || (aMaxLon - aMinLon) > 180.0 || (bMaxLon - bMinLon) > 180.0) return true
            val maxAbsLat = maxOf(abs(aMinLat), abs(aMaxLat), abs(bMinLat), abs(bMaxLat))
            val cosLat = cos(maxAbsLat * PI / 180.0)
            if (cosLat < 0.05) return true
            val lonPad = padMetres / (111_320.0 * cosLat)
            if (aMinLon - lonPad < -180.0 || aMaxLon + lonPad > 180.0 || bMinLon - lonPad < -180.0 || bMaxLon + lonPad > 180.0) {
                return true
            }
            return !(aMaxLon + lonPad < bMinLon || bMaxLon + lonPad < aMinLon)
        }
    }
}
