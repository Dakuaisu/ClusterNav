package com.clusternav.core.routing

import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.RoutePolyline
import kotlin.math.abs

object Twistiness {
    const val CLEARLY_MORE = 1.3
    const val LEAST = 100.0
    const val MOST_EXTRA_TIME = 1.6
    private const val PIECE = 20.0
    private const val JUNCTION_METRES = 40.0

    fun score(route: PlannedRoute): Double {
        val points = route.steps.flatMap { it.points }
        val line = RoutePolyline.of(points) ?: return 0.0
        val junctions = mutableListOf<Double>()
        var count = 0
        for (step in route.steps) {
            if (step.points.isNotEmpty()) {
                count += step.points.size
                junctions.add(line.alongs[count - 1])
            }
        }
        var total = 0.0
        var next = 0
        var at = PIECE
        val limit = line.length - PIECE
        while (at < limit) {
            while (next < junctions.size && junctions[next] < at - JUNCTION_METRES) next++
            if (next < junctions.size && junctions[next] <= at + JUNCTION_METRES) {
                at += PIECE
                continue
            }
            val turn = abs(line.turnAt(at, PIECE) ?: 0.0)
            if (turn > 3.0) total += turn
            at += PIECE
        }
        return total / maxOf(line.length / 1_000.0, 0.001)
    }

    fun better(
        found: List<Pair<Double, Double>>,
        than: List<Pair<Double, Double>>
    ): Int? {
        val maxKnownScore = than.maxOfOrNull { it.first } ?: 0.0
        val minKnownSeconds = than.minOfOrNull { it.second } ?: Double.POSITIVE_INFINITY
        return found.indices
            .filter { i ->
                found[i].first >= maxOf(LEAST, maxKnownScore * CLEARLY_MORE) &&
                    found[i].second <= minKnownSeconds * MOST_EXTRA_TIME
            }
            .maxByOrNull { found[it].first }
    }

    fun flowing(options: List<Pair<Double, Double>>): Int? {
        val fastest = options
            .map { it.second }
            .filter { it.isFinite() && it >= 0.0 }
            .minOrNull() ?: return null
        val limit = fastest * MOST_EXTRA_TIME
        var bestIdx: Int? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var bestSeconds = Double.POSITIVE_INFINITY
        for (i in options.indices) {
            val (score, seconds) = options[i]
            if (!score.isFinite() || !seconds.isFinite() || seconds < 0.0 || seconds > limit) continue
            val better = bestIdx == null ||
                score > bestScore ||
                (score == bestScore && seconds < bestSeconds)
            if (better) {
                bestIdx = i
                bestScore = score
                bestSeconds = seconds
            }
        }
        return bestIdx
    }

    fun standout(scores: List<Double>): Int? {
        if (scores.size <= 1) return null
        val best = scores.indices.maxByOrNull { scores[it] } ?: return null
        if (scores[best] < LEAST) return null
        return if (scores.indices.all { it == best || scores[best] >= scores[it] * CLEARLY_MORE }) best else null
    }
}
