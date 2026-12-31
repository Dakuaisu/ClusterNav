package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.RoutePolyline
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

enum class LoopDirection(val title: String, val bearingDegrees: Double) {
    NORTH("North", 0.0),
    NORTH_EAST("North-east", 45.0),
    EAST("East", 90.0),
    SOUTH_EAST("South-east", 135.0),
    SOUTH("South", 180.0),
    SOUTH_WEST("South-west", 225.0),
    WEST("West", 270.0),
    NORTH_WEST("North-west", 315.0)
}

object LoopPlanner {
    data class Rating(
        val distanceMetres: Double,
        val twistiness: Double,
        val repeatedMetres: Double,
        val value: Double
    )

    private const val ROAD_FACTOR = 1.3
    private const val GRID_SPACING = 50.0
    private const val NEAR_METRES = 30.0
    private val VARIANTS = listOf(
        -25.0 to 1.0,
        0.0 to -1.0,
        25.0 to 1.0
    )

    fun rings(
        start: Coordinate,
        distanceMetres: Double,
        direction: LoopDirection
    ): List<List<Coordinate>> {
        if (!distanceMetres.isFinite() || distanceMetres <= 0.0) return emptyList()
        val radius = distanceMetres / (ROAD_FACTOR * 4.0 * sqrt(2.0))
        return VARIANTS.mapNotNull { (rotation, turnSign) ->
            val bearing = direction.bearingDegrees + rotation
            val centre = move(start, radius, bearing) ?: return@mapNotNull null
            val via = (1..3).mapNotNull { step ->
                move(centre, radius, bearing + 180.0 + turnSign * 90.0 * step.toDouble())
            }
            if (via.size != 3) return@mapNotNull null
            listOf(start) + via + listOf(start)
        }
    }

    fun rating(route: PlannedRoute, targetMetres: Double): Rating? {
        if (!targetMetres.isFinite() || targetMetres <= 0.0) return null
        val points = route.steps.flatMap { it.points }
        val line = RouteLine.of(points, seconds = route.expectedTravelSeconds) ?: return null
        if (!line.length.isFinite() || line.length <= 0.0) return null
        val twistiness = Twistiness.score(route)
        val repeated = repeatedMetres(line)
        val error = kotlin.math.abs(line.length - targetMetres) / targetMetres
        val value = minOf(twistiness, 600.0) / 100.0 - 8.0 * error - 8.0 * repeated / line.length
        return Rating(
            distanceMetres = line.length,
            twistiness = twistiness,
            repeatedMetres = repeated,
            value = value
        )
    }

    fun ranked(routes: List<PlannedRoute>, targetMetres: Double): List<Int> =
        routes.indices
            .mapNotNull { i -> rating(routes[i], targetMetres)?.let { i to it.value } }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .map { it.first }

    fun repeatedMetres(line: RouteLine): Double {
        if (line.points.isEmpty() || line.length <= 0.0) return 0.0
        val origin = line.points.first()
        val cosLat = cos(origin.latitude * PI / 180.0).coerceAtLeast(1e-3)
        val cells = mutableMapOf<Pair<Int, Int>, MutableList<Pair<Int, Coordinate>>>()
        var repeated = 0.0
        var along = 0.0
        var index = 0
        while (along <= line.length) {
            val point = line.pointAt(along)
            val x = RoutePolyline.turn(origin.longitude, point.longitude) * 111_320.0 * cosLat
            val y = (point.latitude - origin.latitude) * 110_574.0
            val cx = floor(x / GRID_SPACING).toInt()
            val cy = floor(y / GRID_SPACING).toInt()
            var seen = false
            outer@ for (dx in -1..1) {
                for (dy in -1..1) {
                    val bucket = cells[(cx + dx) to (cy + dy)] ?: continue
                    for ((priorIdx, priorPt) in bucket) {
                        if (index - priorIdx > 2 && point.distanceTo(priorPt) <= NEAR_METRES) {
                            seen = true
                            break@outer
                        }
                    }
                }
            }
            if (seen) repeated += GRID_SPACING
            cells.getOrPut(cx to cy) { mutableListOf() }.add(index to point)
            along += GRID_SPACING
            index += 1
        }
        return minOf(repeated, line.length)
    }

    private fun move(start: Coordinate, metres: Double, bearingDegrees: Double): Coordinate? {
        val rad = bearingDegrees * PI / 180.0
        val latRad = start.latitude * PI / 180.0
        val dLat = metres * cos(rad) / 110_574.0
        val denom = (111_320.0 * cos(latRad)).takeIf { kotlin.math.abs(it) > 1e-3 } ?: return null
        val dLon = metres * sin(rad) / denom
        val rawLon = start.longitude + dLon
        val wrappedLon = RoutePolyline.turn(0.0, rawLon)
        return Coordinate.of(start.latitude + dLat, wrappedLon)
    }
}
