package com.clusternav.android.navigation

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.SavedRouteRef
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

data class FollowedRoute(
    val ref: SavedRouteRef,
    val name: String,
    val line: RouteLine,
    val waypoints: List<RouteWaypoint> = emptyList(),
    val joinsNearest: Boolean = false
)

data class RouteApproach(
    val metres: Double,
    val bearing: Double
) {
    val compass: String get() = compass(spanish = false)

    fun compass(spanish: Boolean): String {
        val names = if (spanish) {
            listOf("norte", "noreste", "este", "sureste", "sur", "suroeste", "oeste", "noroeste")
        } else {
            listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
        }
        if (!bearing.isFinite()) return names[0]
        val eighth = ((bearing % 360.0) / 45.0).roundToInt()
        return names[((eighth % 8) + 8) % 8]
    }

    companion object {
        fun between(from: Coordinate, to: Coordinate): RouteApproach {
            val p1 = from.latitude * PI / 180.0
            val p2 = to.latitude * PI / 180.0
            val dl = (to.longitude - from.longitude) * PI / 180.0
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            val deg = (atan2(y, x) * 180.0 / PI + 360.0) % 360.0
            return RouteApproach(metres = from.distanceTo(to), bearing = deg)
        }
    }
}
