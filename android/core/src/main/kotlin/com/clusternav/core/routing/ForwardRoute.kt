package com.clusternav.core.routing

import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.RoutePolyline
import kotlin.math.abs

object ForwardRoute {
    const val LEAST_SPEED = 20.0 / 3.6
    private const val WORTH_TURNING_SECONDS = 120.0
    private const val WATCHED_METRES = 150.0
    private const val REVERSAL_DEGREES = 150.0
    private const val REVERSED_METRES = 40.0

    fun best(candidates: List<PlannedRoute>, course: Double): Int? {
        val valid = candidates.indices.filter { candidates[it].expectedTravelSeconds.isFinite() }
        val quickest = valid.minByOrNull { candidates[it].expectedTravelSeconds } ?: return null
        if (!course.isFinite() || !turnsBack(candidates[quickest], course)) return quickest
        return valid
            .filter { i ->
                candidates[i].expectedTravelSeconds <= candidates[quickest].expectedTravelSeconds + WORTH_TURNING_SECONDS &&
                    !turnsBack(candidates[i], course)
            }
            .minByOrNull { candidates[it].expectedTravelSeconds } ?: quickest
    }

    fun turnsBack(route: PlannedRoute, course: Double): Boolean {
        if (!course.isFinite()) return false
        val line = RoutePolyline.of(route.steps.flatMap { it.points }) ?: return false
        var since: Double? = null
        val limit = minOf(WATCHED_METRES + REVERSED_METRES, maxOf(line.length - 10.0, 0.0))
        var along = 0.0
        while (along <= limit) {
            val end = minOf(along + 20.0, line.length)
            val bearing = line.bearing(along, end)
            if (bearing == null || abs(RoutePolyline.turn(course, bearing)) <= REVERSAL_DEGREES) {
                since = null
                along += 10.0
                continue
            }
            val start = since ?: along
            since = start
            if (start >= WATCHED_METRES) return false
            if (end - start >= REVERSED_METRES || end == line.length) return true
            along += 10.0
        }
        return false
    }
}
