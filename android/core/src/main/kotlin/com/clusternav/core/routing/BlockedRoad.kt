package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable

@ConsistentCopyVisibility
@Serializable
data class BlockedRoad internal constructor(
    val points: List<Coordinate>
) {
    fun isUsedBy(route: List<Coordinate>): Boolean {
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
        if (line.length < 2.0 * inset || spacing < 1.0) return listOf(line.pointAt(line.length / 2.0))
        val out = mutableListOf<Coordinate>()
        var along = inset
        while (along <= line.length - inset) {
            out.add(line.pointAt(along))
            along += spacing
        }
        return out
    }

    fun endOn(line: RouteLine, after: Double): Double? {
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

        fun on(line: RouteLine, from: Double, metres: Double, speed: Double): BlockedRoad? =
            of(line.ahead(from + maxOf(50.0, speed * 5.0), metres))
    }
}
