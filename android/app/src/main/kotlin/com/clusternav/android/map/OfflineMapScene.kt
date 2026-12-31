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
    val place: Coordinate? = null,
    val framing: MapFraming = MapFraming.FREE,
    val focusPlace: Coordinate? = null,
    val pose: MapCameraPose? = null,
    val insets: MapInsets = MapInsets(),
    val animates: Boolean = true,
    val dark: Boolean = true,
    val friendMarkers: List<MapPin> = emptyList(),
    val hazardMarkers: List<MapPin> = emptyList()
)

object OfflineMapSwitch {
    const val RETURN_DELAY_MS = 3_000L
    const val WEAK_SIGNAL_DELAY_MS = 30_000L
    const val SETTLED_MS = 60_000L

    fun returnDelayMs(signalIsWeak: Boolean): Long =
        if (signalIsWeak) WEAK_SIGNAL_DELAY_MS else RETURN_DELAY_MS

    fun shouldShowOffline(
        online: Boolean,
        place: Coordinate?,
        forced: Boolean,
        covers: (Coordinate) -> Boolean
    ): Boolean {
        if (forced) return place != null && covers(place)
        if (online) return false
        return place != null && covers(place)
    }

    class Hysteresis {
        private var signalIsWeak = false
        private var settledAtMs: Long? = null
        private var goBackAtMs: Long? = null
        var isShown: Boolean = false
            private set

        fun update(wanted: Boolean, nowMs: Long): Boolean {
            settledAtMs?.let { deadline ->
                if (nowMs >= deadline) {
                    settledAtMs = null
                }
            }
            if (wanted) {
                goBackAtMs = null
                if (!isShown) {
                    signalIsWeak = settledAtMs != null
                    isShown = true
                }
                return true
            }
            if (!isShown) {
                goBackAtMs = null
                return false
            }
            val deadline = goBackAtMs ?: (nowMs + returnDelayMs(signalIsWeak)).also { goBackAtMs = it }
            if (nowMs >= deadline) {
                goBackAtMs = null
                settledAtMs = nowMs + SETTLED_MS
                isShown = false
                return false
            }
            return true
        }
    }
}
