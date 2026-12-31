package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import kotlinx.serialization.Serializable

enum class RouteSource {
    ON_DEVICE,
    SAVED
}

data class DirectionsQuery(
    val origin: Coordinate,
    val destination: Coordinate,
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val heading: Double? = null,
    val alternatives: Boolean = false,
    val avoiding: List<BlockedRoad> = emptyList(),
    val curviness: RouteCurviness = RouteCurviness.FAST,
    val prefersPaved: Boolean = false
)

data class RouteOption(
    val id: Int,
    val name: String,
    val distanceMetres: Double,
    val expectedSeconds: Double,
    val hasTolls: Boolean,
    val hasHighways: Boolean,
    val twistiness: Double,
    val source: RouteSource
)

data class PlannedCandidate(
    val route: PlannedRoute,
    val line: List<Coordinate>,
    val option: RouteOption
)

@Serializable
data class RouteProbe(
    val from: Coordinate,
    val to: Coordinate
)

sealed class OnDeviceEngineFailure(message: String) : Exception(message) {
    class NotReady : OnDeviceEngineFailure("Offline routing engine is not ready")
    class Engine(val code: Int, val detail: String = "") : OnDeviceEngineFailure("Routing error $code")
}

sealed class RouteRequestFailure(val userMessage: String) {
    data object Network : RouteRequestFailure("No route service available right now.")
    data object NoOfflineMap : RouteRequestFailure("Download an offline map for this region to route without Google Maps.")
    data object NoRoute : RouteRequestFailure("No route could be found between these points.")
    data object Blocked : RouteRequestFailure("No way round the blocked road was found from here. If you turn back, another route is looked for.")
    data class Unreachable(val reason: String) : RouteRequestFailure(reason)
    data class Other(val detail: String) : RouteRequestFailure("Couldn't find a route ($detail).")
}

sealed class RouteResult<out T> {
    data class Success<T>(val value: T) : RouteResult<T>()
    data class Failure(val error: RouteRequestFailure) : RouteResult<Nothing>()
}
