package com.clusternav.core.guidance

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SharpBend(
    val isLeft: Boolean,
    val isHairpin: Boolean,
    val distanceMetres: Int,
    val isHeavy: Boolean,
    val along: Double
)

internal data class RoadBend(
    val along: Double,
    val radius: Double,
    val turn: Double
) {
    val comfortableSpeed: Double get() = sqrt(COMFORTABLE * radius)

    fun isHeavy(speed: Double): Boolean = speed * speed / radius >= HEAVY

    fun warningMetres(speed: Double): Double? {
        if (!(speed >= LEAST_SPEED && speed > comfortableSpeed)) return null
        return speed * REACTION_SECONDS +
            (speed * speed - comfortableSpeed * comfortableSpeed) / (2.0 * GENTLE_BRAKING)
    }

    companion object {
        const val COMFORTABLE = 0.3 * 9.81
        const val HEAVY = 0.5 * 9.81
        const val GENTLE_BRAKING = 2.0
        const val REACTION_SECONDS = 2.0
        const val LEAST_SPEED = 30.0 / 3.6
        const val TIGHTEST_WORTH_KEEPING = 90.0

        private const val STEP = 5.0
        private const val STEPS = 4
        private const val ARM = STEP * STEPS
        private const val JUNCTION_METRES = 40.0
        private const val BEND_METRES = 8.0

        fun all(line: RoutePolyline, junctions: List<ClosedFloatingPointRange<Double>>): List<RoadBend> {
            val found = mutableListOf<RoadBend>()
            var runFirst: Double? = null
            var runTightest = 0.0
            var runTurn = 0.0

            fun close(end: Double) {
                val first = runFirst ?: return
                runFirst = null
                val hitsJunction = junctions.any {
                    it.start < end + JUNCTION_METRES && first - JUNCTION_METRES < it.endInclusive
                }
                if (hitsJunction) return
                val side = if (runTurn > 0.0) 1.0 else -1.0
                var turn = side * line.turnSpan(first - 30.0, end + 30.0)
                val (ownDegrees, ownSpread) = line.turning(first - 5.0, end + 5.0, side)
                if (ownSpread >= BEND_METRES && !line.isBackOnCourse(first - 35.0, end + 35.0)) {
                    turn = maxOf(turn, ownDegrees)
                }
                if (turn < 45.0) return
                found.add(RoadBend(along = first, radius = runTightest, turn = side * turn))
            }

            val places = line.positions(STEP)
            for (i in STEPS..(places.size - 1 - STEPS)) {
                val at = i * STEP
                val into = RoutePolyline.bearing(places[i - STEPS], places[i])
                val out = RoutePolyline.bearing(places[i], places[i + STEPS])
                val turn = if (into != null && out != null) RoutePolyline.turn(into, out) else 0.0
                val radius = if (abs(turn) > 1.0) ARM / (abs(turn) * PI / 180.0) else Double.POSITIVE_INFINITY
                if (radius > TIGHTEST_WORTH_KEEPING) {
                    if (runFirst != null) close(at - STEP)
                    continue
                }
                if (runFirst != null && runTurn * turn < 0.0) close(at - STEP)
                if (runFirst == null) {
                    runFirst = at
                    runTightest = radius
                } else {
                    runTightest = minOf(runTightest, radius)
                }
                runTurn = turn
            }
            if (runFirst != null) close(line.length - ARM)
            return found
        }
    }
}

fun GuidanceEngine.sharpBend(speed: Double): SharpBend? {
    if (onRouteSince == null || !speed.isFinite()) return null
    val close = bends.filter { bend ->
        bend.along > progressMetres &&
            (bend.warningMetres(speed)?.let { bend.along - progressMetres <= it } == true)
    }
    val bend = close.firstOrNull { it.isHeavy(speed) } ?: close.firstOrNull() ?: return null
    return SharpBend(
        isLeft = bend.turn < 0.0,
        isHairpin = abs(bend.turn) >= 120.0 && bend.radius <= 30.0,
        distanceMetres = (bend.along - progressMetres).roundToInt(),
        isHeavy = bend.isHeavy(speed),
        along = bend.along
    )
}
