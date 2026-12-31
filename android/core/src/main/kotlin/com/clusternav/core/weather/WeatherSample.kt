package com.clusternav.core.weather

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.RouteLine
import kotlin.math.abs
import kotlin.math.roundToLong

data class WeatherSample(
    val coordinate: Coordinate,
    val arrivalMs: Long
)

object WeatherSampler {
    /**
     * The ends, a midpoint or the highest interior point, and up to two planned stops.
     * Arrival times do not include time spent at a stop.
     */
    fun samples(
        along: RouteLine,
        departingMs: Long,
        stops: List<Coordinate> = emptyList(),
        elevation: ElevationProfile? = null,
        elevationLine: RouteLine? = null
    ): List<WeatherSample> {
        if (!along.length.isFinite() || along.length <= 0.0 ||
            !along.seconds.isFinite() || along.seconds < 0.0
        ) {
            return emptyList()
        }

        var middle = 0.5
        val heights = elevation?.samples
        if (heights != null && heights.size > 2) {
            val highest = heights.indices
                .filter { heights[it].isFinite() }
                .maxByOrNull { heights[it] }
            if (highest != null && highest > 0 && highest < heights.lastIndex) {
                val saved = elevationLine ?: along
                val peak = saved.pointAt(saved.length * highest.toDouble() / (heights.size - 1).toDouble())
                val projected = along.nearest(peak, 0.0, along.length)
                if (projected != null &&
                    projected.second < 50.0 &&
                    projected.first > 50.0 &&
                    projected.first < along.length - 50.0
                ) {
                    middle = projected.first / along.length
                }
            }
        }

        val anchors = listOf(0.0, along.length * middle, along.length)
        val onRoute = stops.mapNotNull { stop ->
            along.nearest(stop, 0.0, along.length)?.let { stop to it.first }
        }.sortedBy { it.second }

        val distinct = mutableListOf<Pair<Coordinate, Double>>()
        for (stop in onRoute) {
            if (anchors.none { abs(it - stop.second) < 50.0 } &&
                distinct.none { abs(it.second - stop.second) < 50.0 }
            ) {
                distinct.add(stop)
            }
        }
        val selected = if (distinct.size > 2) listOf(distinct.first(), distinct.last()) else distinct

        val positions = buildList {
            add(along.pointAt(0.0) to 0.0)
            add(along.pointAt(along.length * middle) to (along.length * middle))
            addAll(selected)
            add(along.pointAt(along.length) to along.length)
        }

        return positions.sortedBy { it.second }.map { (coord, metres) ->
            val offsetSeconds = along.seconds * metres / along.length
            val arrivalMs = departingMs + (offsetSeconds * 1000.0).roundToLong()
            WeatherSample(coordinate = coord, arrivalMs = arrivalMs)
        }
    }
}
