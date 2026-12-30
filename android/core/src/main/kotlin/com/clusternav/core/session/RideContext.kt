package com.clusternav.core.session

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.RoutePreferences
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
@JvmInline
value class RideId(val raw: String = UUID.randomUUID().toString()) {
    override fun toString(): String = raw.uppercase(Locale.ROOT)
}

@Serializable
enum class DestinationProvenance {
    MANUAL, SAVED, SHARED, MAP_SELECTION, SEARCH_RESULT, UNKNOWN
}

@Serializable
data class RideDestination(
    val id: String = UUID.randomUUID().toString(),
    val coordinate: Coordinate,
    val label: String,
    val provenance: DestinationProvenance
) {
    val cleanLabel: String = cleaned(label)

    companion object {
        const val MAX_LABEL_LENGTH = 60

        fun cleaned(label: String): String =
            label.trim().take(MAX_LABEL_LENGTH).trim()
    }
}

@Serializable
data class Itinerary(
    val final: RideDestination,
    val stops: List<RideDestination> = emptyList()
) {
    val stop: RideDestination? get() = stops.firstOrNull()
    val isFull: Boolean get() = stops.size >= MAX_STOPS

    fun insertingNext(stop: RideDestination): Itinerary =
        copy(stops = (listOf(stop) + stops).take(MAX_STOPS))

    fun droppingFirstStop(): Itinerary =
        copy(stops = if (stops.isEmpty()) emptyList() else stops.drop(1))

    fun droppingAllStops(): Itinerary = copy(stops = emptyList())

    companion object {
        const val MAX_STOPS = 8
    }
}

@Serializable
enum class LegPhase { TO_STOP, AT_STOP, TO_FINAL }

@Serializable
data class SavedRouteRef(
    val id: String,
    val reversed: Boolean = false
)

@ConsistentCopyVisibility
@Serializable
data class RideContext internal constructor(
    val id: RideId,
    val itinerary: Itinerary,
    val phase: LegPhase,
    val preferences: RoutePreferences,
    val savedRoute: SavedRouteRef?
) {
    val activeTarget: RideDestination
        get() = when (phase) {
            LegPhase.TO_STOP -> itinerary.stop ?: itinerary.final
            LegPhase.AT_STOP -> itinerary.stops.drop(1).firstOrNull() ?: itinerary.final
            LegPhase.TO_FINAL -> itinerary.final
        }

    val isFinalLeg: Boolean get() = phase == LegPhase.TO_FINAL

    internal fun arrivingAtStop(): RideContext = copy(phase = LegPhase.AT_STOP)

    internal fun leavingStopBehind(): RideContext {
        val next = itinerary.droppingFirstStop()
        return copy(itinerary = next, phase = if (next.stop == null) LegPhase.TO_FINAL else LegPhase.TO_STOP)
    }

    internal fun goingFirstTo(stop: RideDestination): RideContext =
        copy(itinerary = itinerary.insertingNext(stop), phase = LegPhase.TO_STOP)

    companion object {
        fun of(
            id: RideId = RideId(),
            itinerary: Itinerary,
            phase: LegPhase? = null,
            preferences: RoutePreferences = RoutePreferences(),
            savedRoute: SavedRouteRef? = null
        ): RideContext? {
            val resolved = phase ?: if (itinerary.stop == null) LegPhase.TO_FINAL else LegPhase.TO_STOP
            if (resolved != LegPhase.TO_FINAL && itinerary.stop == null) return null
            val cleaned = if (resolved == LegPhase.TO_FINAL) itinerary.droppingAllStops() else itinerary
            return RideContext(id, cleaned, resolved, preferences, savedRoute)
        }
    }
}
