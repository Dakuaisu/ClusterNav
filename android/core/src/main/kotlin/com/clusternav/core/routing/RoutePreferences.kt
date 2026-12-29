package com.clusternav.core.routing

import kotlinx.serialization.Serializable

@Serializable
data class RoutePreferences(
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false
)
