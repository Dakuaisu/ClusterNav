package com.clusternav.core.destinations

import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.session.Itinerary
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class RidePlan(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val destination: Favourite,
    val stops: List<Favourite> = emptyList(),
    val preferences: RoutePreferences = RoutePreferences()
) {
    val cappedStops: List<Favourite> get() = stops.take(Itinerary.MAX_STOPS)

    val summary: String
        get() {
            val parts = mutableListOf("To ${destination.label}")
            if (cappedStops.isNotEmpty()) {
                parts.add("via ${cappedStops.joinToString(", ") { it.label }}")
            }
            if (preferences.avoidTolls) parts.add("no tolls")
            if (preferences.avoidHighways) parts.add("no highways")
            return parts.joinToString(" · ")
        }
}

@Serializable
data class RidePlanList(
    val items: List<RidePlan> = emptyList()
) {
    fun save(plan: RidePlan): Pair<RidePlanList, Boolean> {
        val cleanName = normaliseName(plan)
        val replaces = items.any { it.name.equals(cleanName, ignoreCase = true) }
        if (!replaces && items.size >= MAX_PLANS) return this to false
        val remaining = items.filterNot { it.name.equals(cleanName, ignoreCase = true) }
        val uniqueId = if (remaining.any { it.id == plan.id }) UUID.randomUUID().toString() else plan.id
        val clean = plan.copy(id = uniqueId, name = cleanName, stops = plan.cappedStops)
        return copy(items = listOf(clean) + remaining) to true
    }

    fun add(plan: RidePlan): Pair<RidePlanList, String?> {
        if (items.size >= MAX_PLANS) return this to null
        val shortBase = normaliseName(plan, FavouritesList.MAX_LABEL_LENGTH - 3)
        var candidate = normaliseName(plan)
        var n = 2
        while (items.any { it.name.equals(candidate, ignoreCase = true) }) {
            candidate = "$shortBase $n"
            n++
        }
        val (updated, ok) = save(plan.copy(name = candidate))
        return if (ok) updated to candidate else this to null
    }

    fun remove(id: String): RidePlanList = copy(items = items.filterNot { it.id == id })

    companion object {
        const val MAX_PLANS = 20

        private fun normaliseName(plan: RidePlan, longest: Int = FavouritesList.MAX_LABEL_LENGTH): String {
            fun cut(s: String) = s.trim().take(longest).trim()
            return listOf(plan.name, plan.destination.label).map(::cut).firstOrNull { it.isNotEmpty() } ?: "Ride plan"
        }
    }
}
