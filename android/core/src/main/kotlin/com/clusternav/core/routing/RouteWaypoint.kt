package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.RoutePolyline
import kotlinx.serialization.Serializable
import java.util.Locale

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

        fun along(
            line: List<Coordinate>,
            metres: Double,
            found: List<Triple<Coordinate, String, String>>
        ): List<RouteWaypoint> {
            if (found.isEmpty()) return emptyList()
            val polyline = RoutePolyline.of(line) ?: return emptyList()
            return found.mapNotNull { (at, rawName, symbol) ->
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
