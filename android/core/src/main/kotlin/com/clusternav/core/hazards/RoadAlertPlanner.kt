package com.clusternav.core.hazards

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.group.bearingTo
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.RoutePolyline
import com.clusternav.core.routing.RouteLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Decides which road alerts are ahead and close enough to mention once per pass. */
class RoadAlertPlanner<ID>(
    private val leastLead: Double,
    private val mostLead: Double = 400.0,
    private val seconds: Double = 12.0
) {
    data class Candidate<ID>(
        val id: ID,
        val at: Coordinate,
        val bearing: Double? = null,
        val oneway: Boolean = false
    )

    data class Alert<ID>(
        val id: ID,
        val metres: Int
    )

    private val alerted = mutableSetOf<ID>()

    fun check(
        candidates: List<Candidate<ID>>,
        from: LocationSample,
        route: Pair<RouteLine, Double>?
    ): List<Alert<ID>> {
        for (candidate in candidates) {
            if (from.coordinate.distanceTo(candidate.at) > 1_000.0) {
                alerted.remove(candidate.id)
            }
        }
        val speed = from.speed
        val course = from.course
        if (speed == null || speed < 3.0 || course == null) return emptyList()
        val lead = (speed * seconds).coerceIn(leastLead, mostLead)
        val result = mutableListOf<Alert<ID>>()
        for (candidate in candidates) {
            val distance = from.coordinate.distanceTo(candidate.at)
            val angle = RoutePolyline.turn(course, from.coordinate.bearingTo(candidate.at))
            val routeDistance = route?.let { (line, along) ->
                line.along(candidate.at, near = along, within = 40.0)?.let { it - along }
            }
            val forward = routeDistance ?: (distance * cos(angle * PI / 180.0))
            if (forward < -100.0) alerted.remove(candidate.id)
            if (candidate.id in alerted || forward <= 0.0) continue
            val metres = if (routeDistance != null) {
                routeDistance
            } else {
                if (abs(angle) > 45.0 || distance * abs(sin(angle * PI / 180.0)) > 30.0) continue
                distance
            }
            if (metres > lead) continue
            val bearing = candidate.bearing
            if (bearing != null) {
                val difference = abs(RoutePolyline.turn(course, bearing))
                if (difference > 45.0 && (candidate.oneway || difference < 135.0)) continue
            }
            alerted.add(candidate.id)
            result.add(Alert(id = candidate.id, metres = metres.roundToInt()))
        }
        return result
    }
}
