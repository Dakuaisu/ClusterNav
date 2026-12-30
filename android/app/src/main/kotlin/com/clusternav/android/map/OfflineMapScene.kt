package com.clusternav.android.map

import com.clusternav.core.destinations.Coordinate

data class MapPin(
    val id: String,
    val coordinate: Coordinate,
    val title: String,
    val symbol: String = "pin"
)

data class MapRider(
    val coordinate: Coordinate,
    val course: Double? = null
)

data class MapCameraPose(
    val centre: Coordinate,
    val distanceMetres: Double,
    val pitch: Double,
    val heading: Double
)

data class MapInsets(
    val topPx: Int = 0,
    val leftPx: Int = 0,
    val bottomPx: Int = 0,
    val rightPx: Int = 0
)

enum class MapFraming { FREE, RIDER, ROUTE }

data class MapRouteLine(
    val index: Int,
    val points: List<Coordinate>
)

data class OfflineMapScene(
    val line: List<Coordinate> = emptyList(),
    val alternativeLines: List<MapRouteLine> = emptyList(),
    val pins: List<MapPin> = emptyList(),
    val rider: MapRider? = null,
    val framing: MapFraming = MapFraming.FREE,
    val focusPlace: Coordinate? = null,
    val pose: MapCameraPose? = null,
    val insets: MapInsets = MapInsets(),
    val animates: Boolean = true,
    val dark: Boolean = true,
    val friendMarkers: List<MapPin> = emptyList()
)
