package com.clusternav.core.routing

import com.clusternav.core.domain.roundHalfAwayFromZeroToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object OnDeviceRouteRequest {
    const val ALTERNATIVES_METRES = 500_000.0
    const val MOST_EXCLUDED = 50

    private val jsonCodec = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    private data class Location(
        val lat: Double,
        val lon: Double,
        val type: String? = null,
        val heading: Int? = null,
        @SerialName("heading_tolerance") val headingTolerance: Int? = null
    )

    @Serializable
    private data class Motorcycle(
        @SerialName("use_highways") val useHighways: Double,
        @SerialName("use_tolls") val useTolls: Double,
        @SerialName("use_curvature") val useCurvature: Double? = null,
        @SerialName("use_tracks") val useTracks: Double? = null,
        @SerialName("use_trails") val useTrails: Double? = null
    )

    @Serializable
    private data class CostingOptions(val motorcycle: Motorcycle)

    @Serializable
    private data class Body(
        val alternates: Int,
        val costing: String = "motorcycle",
        @SerialName("costing_options") val costingOptions: CostingOptions,
        @SerialName("directions_type") val directionsType: String = "maneuvers",
        @SerialName("exclude_locations") val excludeLocations: List<Location>? = null,
        val locations: List<Location>,
        @SerialName("roundabout_exits") val roundaboutExits: Boolean = true,
        val units: String = "kilometers"
    )

    fun json(query: DirectionsQuery): String {
        val rawHeading = query.heading?.takeIf { it.isFinite() }?.let { h ->
            val whole = h.roundHalfAwayFromZeroToInt() % 360
            if (whole < 0) whole + 360 else whole
        }
        val from = Location(
            lat = query.origin.latitude,
            lon = query.origin.longitude,
            type = "break",
            heading = rawHeading,
            headingTolerance = if (rawHeading != null) 60 else null
        )
        val to = Location(
            lat = query.destination.latitude,
            lon = query.destination.longitude,
            type = "break"
        )
        val excluded = query.avoiding
            .asReversed()
            .flatMap { it.samples() }
            .take(MOST_EXCLUDED)
            .map { Location(lat = it.latitude, lon = it.longitude) }
        val isShort = query.origin.distanceTo(query.destination) <= ALTERNATIVES_METRES
        val nonDefaultStyle = query.curviness != RouteCurviness.FAST || query.prefersPaved
        val costing = MotorcycleCosting.from(
            RoutePreferences(
                avoidTolls = query.avoidTolls,
                avoidHighways = query.avoidHighways,
                curviness = query.curviness,
                prefersPaved = query.prefersPaved
            )
        )
        val body = Body(
            alternates = if (query.alternatives && from.heading == null && isShort) 2 else 0,
            costingOptions = CostingOptions(
                Motorcycle(
                    useHighways = if (nonDefaultStyle) costing.useHighways else if (query.avoidHighways) 0.0 else 0.5,
                    useTolls = if (query.avoidTolls) 0.0 else 0.5,
                    useCurvature = if (query.curviness != RouteCurviness.FAST) costing.useCurvature else null,
                    useTracks = costing.useTracks,
                    useTrails = costing.useTrails
                )
            ),
            excludeLocations = excluded.ifEmpty { null },
            locations = listOf(from, to)
        )
        return jsonCodec.encodeToString(Body.serializer(), body)
    }
}
