package com.clusternav.core.routing

data class MotorcycleCosting(
    val useCurvature: Double,
    val useHighways: Double,
    val useTracks: Double? = null,
    val useTrails: Double? = null
) {
    companion object {
        fun from(preferences: RoutePreferences): MotorcycleCosting {
            val (curvature, highways) = when (preferences.curviness) {
                RouteCurviness.FAST -> 0.5 to 0.5
                RouteCurviness.FLOWING -> 0.75 to 0.3
                RouteCurviness.TWISTY -> 1.0 to 0.1
            }
            return MotorcycleCosting(
                useCurvature = curvature,
                useHighways = if (preferences.avoidHighways) 0.0 else highways,
                useTracks = if (preferences.prefersPaved) 0.0 else null,
                useTrails = if (preferences.prefersPaved) 0.0 else null
            )
        }
    }
}
