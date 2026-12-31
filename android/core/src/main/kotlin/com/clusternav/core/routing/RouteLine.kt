package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.ManeuverClassifier
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.guidance.RoutePolyline
import com.clusternav.core.protocol.Maneuver
import kotlin.math.abs

class RouteLine private constructor(
    val points: List<Coordinate>,
    val seconds: Double,
    val gaps: List<Int>,
    private val polyline: RoutePolyline
) {
    sealed class Join {
        data class OnLine(val along: Double) : Join()
        data class Reach(val coordinate: Coordinate, val along: Double) : Join()
    }

    data class Corner(
        val along: Double,
        val angle: Double,
        val maneuver: Maneuver? = null,
        val instructions: String = ""
    )

    val length: Double = polyline.length
    val alongs: DoubleArray = polyline.alongs

    private val lastStart: Double get() = maxOf(length - 5.0, 0.0)

    private fun gap(along: Double): ClosedFloatingPointRange<Double>? =
        gaps.asSequence()
            .map { alongs[it - 1]..alongs[it] }
            .firstOrNull { it.start + 1.0 < along && along < it.endInclusive - 1.0 }

    fun join(position: Coordinate, progress: Double?, resuming: Boolean = false): Join {
        if (progress == null && !resuming) {
            if (position.distanceTo(points[0]) <= ENDPOINT_METRES) return Join.OnLine(0.0)
            val near = polyline.project(position, 0.0, length)
            if (near != null && near.offset <= ON_LINE_METRES && length - near.along > ENDPOINT_METRES && gap(near.along) == null) {
                return Join.OnLine(near.along)
            }
            return Join.Reach(points[0], 0.0)
        }
        val from = (progress ?: 0.0).coerceIn(0.0, length)
        var nearest = polyline.project(
            position,
            from,
            if (progress == null) length else minOf(from + REJOIN_WINDOW_METRES, length)
        )
        if (nearest == null || nearest.offset > REJOIN_MAX_OFFSET_METRES) {
            nearest = polyline.project(position, from, length)
        }
        val hit = nearest ?: return Join.Reach(points.last(), length)
        gap(hit.along)?.let { return Join.Reach(pointAt(it.endInclusive), it.endInclusive) }
        if (hit.offset <= ON_LINE_METRES) return Join.OnLine(hit.along)
        var along = minOf(hit.along + REJOIN_LEAD_METRES, length)
        gap(along)?.let { along = it.endInclusive }
        return Join.Reach(pointAt(along), along)
    }

    fun along(position: Coordinate, near: Double, within: Double): Double? {
        val windows = listOf(
            maxOf(near - REJOIN_WINDOW_METRES, 0.0) to minOf(near + REJOIN_WINDOW_METRES, length),
            0.0 to length
        )
        for ((from, to) in windows) {
            val found = polyline.project(position, from, to)
            if (found != null && found.offset <= within) return found.along
        }
        return null
    }

    fun nearest(position: Coordinate, start: Double, end: Double): Pair<Double, Double>? {
        val proj = polyline.project(position, maxOf(start, 0.0), minOf(end, length)) ?: return null
        return proj.along to proj.offset
    }

    fun ahead(from: Double, metres: Double): List<Coordinate> {
        val start = from.coerceIn(0.0, length)
        val end = minOf(start + metres, length)
        return if (end - start > 1.0) slice(start, end) else emptyList()
    }

    fun beginning(route: PlannedRoute, toEnd: Double): PlannedRoute {
        if (!toEnd.isFinite()) return PlannedRoute(emptyList(), 0.0)
        val clampedEnd = toEnd.coerceIn(0.0, length)
        val steps = mutableListOf<PlannedStep>()
        var first = 0
        for (step in route.steps) {
            if (step.points.isEmpty()) continue
            if (first >= alongs.size) break
            val from = alongs[first]
            val lastIdx = (first + step.points.size - 1).coerceAtMost(alongs.lastIndex)
            first += step.points.size
            if (alongs[lastIdx] <= clampedEnd) {
                steps.add(step)
                continue
            }
            val pts = ahead(from, clampedEnd - from)
            if (pts.isNotEmpty()) steps.add(step.copy(points = pts))
            break
        }
        return PlannedRoute(steps = steps, expectedTravelSeconds = route.expectedTravelSeconds * clampedEnd / length)
    }

    fun route(start: Double, leadIn: PlannedRoute? = null, drivingSide: DrivingSide): PlannedRoute {
        val steps = leadIn?.steps?.toMutableList() ?: mutableListOf()
        val along = minOf(start, if (steps.isEmpty()) lastStart else length)
        if (steps.isNotEmpty()) {
            steps[steps.lastIndex] = steps.last().withoutManeuver()
        }
        var from = along
        for (corner in corners(drivingSide)) {
            if (corner.along <= along + 10.0) continue
            steps.add(
                PlannedStep(
                    points = slice(from, corner.along),
                    instructions = corner.instructions,
                    maneuver = corner.maneuver
                )
            )
            from = corner.along
        }
        if (length - from > 1.0) {
            steps.add(PlannedStep(points = slice(from, length), instructions = "", maneuver = Maneuver.ARRIVAL))
        }
        return PlannedRoute(
            steps = steps,
            expectedTravelSeconds = (leadIn?.expectedTravelSeconds ?: 0.0) + seconds * maxOf(length - along, 0.0) / length
        )
    }

    fun remainder(route: PlannedRoute, start: Double): PlannedRoute {
        val along = minOf(start, lastStart)
        val steps = mutableListOf<PlannedStep>()
        var first = 0
        for ((i, step) in route.steps.withIndex()) {
            if (step.points.isEmpty()) continue
            if (first >= alongs.size) break
            val end = first + step.points.size
            val keep = end <= alongs.size && (alongs[end - 1] > along + 1.0 || i == route.steps.lastIndex)
            if (keep) {
                val updated = if (alongs[first] < along) {
                    val pts = buildList {
                        add(pointAt(along))
                        for (j in first until end) {
                            if (alongs[j] > along) add(points[j])
                        }
                    }
                    step.copy(points = pts)
                } else {
                    step
                }
                steps.add(updated)
            }
            first = end
        }
        return PlannedRoute(
            steps = steps,
            expectedTravelSeconds = route.expectedTravelSeconds * maxOf(length - along, 0.0) / length
        )
    }

    fun reversed(): RouteLine = of(
        points = points.reversed(),
        seconds = seconds,
        gaps = gaps.map { points.size - it }.reversed()
    ) ?: this

    fun corners(drivingSide: DrivingSide): List<Corner> {
        var found = mutableListOf<Corner>()
        var at = 25.0
        while (at <= length - 25.0) {
            val inGap = gaps.any { alongs[it - 1] - 25.0 < at && at < alongs[it] + 25.0 }
            if (!inGap) {
                val angle = bend(at)
                if (angle != null && abs(angle) >= 50.0) {
                    val last = found.lastOrNull()
                    if (last != null && at - last.along <= 40.0 && (last.angle > 0.0) == (angle > 0.0)) {
                        if (abs(angle) > abs(last.angle)) {
                            found[found.lastIndex] = Corner(at, angle)
                        }
                    } else {
                        found.add(Corner(at, angle))
                    }
                }
            }
            at += 5.0
        }
        val circulation = if (drivingSide == DrivingSide.LEFT) 1.0 else -1.0
        val rings = rings(circulation)
        found = found.filter { corner -> rings.none { it.first - 30.0 < corner.along && corner.along < it.second + 30.0 } }.toMutableList()
        val combined = (
            found.filter { !isSwerve(it, found) } +
                rings.map { Corner(along = it.second, angle = -circulation * 90.0, instructions = RING_INSTRUCTIONS) }
            ).sortedBy { it.along }

        val result = mutableListOf<Corner>()
        var i = 0
        while (i < combined.size) {
            var corner = combined[i]
            if (corner.instructions.isNotEmpty()) {
                result.add(corner)
                i += 1
                continue
            }
            val exitIdx = if (corner.angle * circulation < 0.0) {
                ((i + 1) until combined.size).firstOrNull { combined[it].angle * circulation < 0.0 }
            } else {
                null
            }
            if (exitIdx != null &&
                combined[exitIdx].along - corner.along <= 200.0 &&
                isRing(corner.along + 10.0, combined[exitIdx].along - 10.0, circulation)
            ) {
                corner = combined[exitIdx].copy(instructions = RING_INSTRUCTIONS)
                i = exitIdx
            } else {
                corner = corner.copy(maneuver = ManeuverClassifier.byGeometry(corner.angle, drivingSide))
            }
            result.add(corner)
            i += 1
        }
        return result
    }

    private fun rings(circulation: Double): List<Pair<Double, Double>> {
        val step = 5.0
        val places = polyline.positions(step)
        if (places.size <= 6) return emptyList()
        val ways: List<Double?> = (1 until places.size - 1).map { RoutePolyline.bearing(places[it - 1], places[it + 1]) }
        val turns: List<Double?> = (0 until ways.size - 1).map { idx ->
            val a = ways[idx]
            val b = ways[idx + 1]
            if (a == null || b == null) null else RoutePolyline.turn(a, b) * circulation
        }

        fun swing(start: Int): Pair<Int, Double> {
            var end = start
            var degrees = 0.0
            while (end < turns.size && end - start < 4) {
                val t = turns[end] ?: break
                if (t >= -5.0) break
                degrees -= t
                end++
            }
            return end to degrees
        }

        fun place(start: Int, end: Int): Double = ((start + end) / 2.0 + 1.0) * step

        val found = mutableListOf<Pair<Double, Double>>()
        var i = 0
        while (i < turns.size) {
            val (intoEnd, intoDegrees) = swing(i)
            if (intoDegrees < 45.0) {
                i++
                continue
            }
            var end = intoEnd
            var round = 0.0
            var turning = 0
            while (end < turns.size && end - intoEnd <= 40) {
                val t = turns[end] ?: break
                if (t < -5.0) break
                round += t
                if (t > 4.0) turning++
                end++
            }
            val (outEnd, outDegrees) = swing(end)
            if (outDegrees >= 45.0 && round >= 50.0 && turning >= 0.7 * (end - intoEnd)) {
                found.add(place(i, intoEnd) to place(end, outEnd))
                i = outEnd
            } else {
                i++
            }
        }
        return found.filter { ring -> gaps.none { alongs[it - 1] - 25.0 < ring.second && ring.first < alongs[it] + 25.0 } }
    }

    private fun isSwerve(corner: Corner, among: List<Corner>): Boolean {
        val into = polyline.bearing(corner.along - 60.0, corner.along - 35.0) ?: return false
        val out = polyline.bearing(corner.along + 35.0, corner.along + 60.0) ?: return false
        if (abs(RoutePolyline.turn(into, out)) >= 25.0) return false
        return among.none { (it.angle > 0.0) != (corner.angle > 0.0) && abs(it.along - corner.along) < 80.0 }
    }

    private fun isRing(a: Double, b: Double, circulation: Double): Boolean {
        val bearings = mutableListOf<Double>()
        var at = a
        while (at <= b - 10.0) {
            polyline.bearing(at, at + 10.0)?.let(bearings::add)
            at += 10.0
        }
        val turns = (0 until bearings.size - 1).map { RoutePolyline.turn(bearings[it], bearings[it + 1]) * circulation }
        return turns.sum() >= 60.0 && turns.count { it > 5.0 } >= 0.7 * turns.size
    }

    private fun bend(at: Double): Double? {
        val into = polyline.bearing(at - 25.0, at - 8.0) ?: return null
        val out = polyline.bearing(at + 8.0, at + 25.0) ?: return null
        return RoutePolyline.turn(into, out)
    }

    private fun slice(from: Double, to: Double): List<Coordinate> {
        val first = firstIndexAtOrPast(from + 0.1)
        val end = firstIndexAtOrPast(to - 0.1)
        return buildList {
            add(pointAt(from))
            if (first < end) {
                for (i in first until end) add(points[i])
            }
            add(pointAt(to))
        }
    }

    private fun firstIndexAtOrPast(along: Double): Int {
        var low = 0
        var high = alongs.size
        while (low < high) {
            val mid = (low + high) / 2
            if (alongs[mid] < along) low = mid + 1 else high = mid
        }
        return low
    }

    fun pointAt(along: Double): Coordinate {
        val i = firstIndexAtOrPast(along).coerceIn(1, points.size - 1)
        val span = alongs[i] - alongs[i - 1]
        val t = if (span > 0.0) ((along - alongs[i - 1]) / span).coerceIn(0.0, 1.0) else 0.0
        val a = points[i - 1]
        val b = points[i]
        val lon = a.longitude + RoutePolyline.turn(a.longitude, b.longitude) * t
        return Coordinate.of(a.latitude + (b.latitude - a.latitude) * t, RoutePolyline.turn(0.0, lon)) ?: a
    }

    override fun equals(other: Any?): Boolean =
        other is RouteLine && points == other.points && seconds == other.seconds && gaps == other.gaps

    override fun hashCode(): Int {
        var r = points.hashCode()
        r = 31 * r + seconds.hashCode()
        r = 31 * r + gaps.hashCode()
        return r
    }

    companion object {
        const val ON_LINE_METRES = 35.0
        const val ENDPOINT_METRES = 60.0
        const val REJOIN_LEAD_METRES = 150.0
        const val REJOIN_WINDOW_METRES = 5_000.0
        const val REJOIN_MAX_OFFSET_METRES = 2_000.0
        const val DEFAULT_METRES_PER_SECOND = 40.0 / 3.6
        private const val RING_INSTRUCTIONS = "Take the exit at the roundabout"

        fun of(route: PlannedRoute): RouteLine? =
            of(points = route.steps.flatMap { it.points }, seconds = route.expectedTravelSeconds)

        fun of(points: List<Coordinate>, seconds: Double? = null, gaps: List<Int> = emptyList()): RouteLine? {
            val polyline = RoutePolyline.of(points) ?: return null
            val validGaps = gaps.filter { it in 1 until points.size }
            return RouteLine(
                points = points,
                seconds = seconds ?: (polyline.length / DEFAULT_METRES_PER_SECOND),
                gaps = validGaps,
                polyline = polyline
            )
        }
    }
}

fun PlannedRoute.joined(to: PlannedRoute, drivingSide: DrivingSide): PlannedRoute {
    val mine = RouteLine.of(this) ?: return this
    val other = RouteLine.of(to) ?: return this
    var back = 0.0
    while (back + 20.0 <= minOf(mine.length - 50.0, other.length - 50.0) &&
        mine.pointAt(mine.length - back - 20.0).distanceTo(other.pointAt(back + 20.0)) <= 15.0
    ) {
        back += 20.0
    }
    val first = (if (back > 0.0) mine.beginning(this, mine.length - back) else this).steps.toMutableList()
    val second = if (back > 0.0) other.remainder(to, back) else to
    if (first.isEmpty()) return second
    var last = first.last().withoutManeuver()
    val into = RoutePolyline.of(first.flatMap { it.points })
    val out = RoutePolyline.of(second.steps.flatMap { it.points })
    if (into != null && out != null) {
        val before = into.bearing(into.length - 30.0, into.length)
        val after = out.bearing(0.0, 30.0)
        if (before != null && after != null) {
            val angle = RoutePolyline.turn(before, after)
            if (kotlin.math.abs(angle) >= 30.0) {
                last = last.copy(maneuver = ManeuverClassifier.byGeometry(angle, drivingSide))
            }
        }
    }
    first[first.lastIndex] = last
    return PlannedRoute(
        steps = first + second.steps,
        expectedTravelSeconds = (if (back > 0.0) mine.beginning(this, mine.length - back).expectedTravelSeconds else expectedTravelSeconds) +
            second.expectedTravelSeconds
    )
}
