package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec2(val x: Double, val y: Double)

data class Projection(val along: Double, val offset: Double)

class RoutePolyline private constructor(
    val length: Double,
    val alongs: DoubleArray,
    private val points: List<Vec2>,
    private val cumulative: DoubleArray,
    private val firstLongitude: Double
) {
    internal val closesAtStart: Boolean
        get() {
            if (points.size < 2) return false
            val first = points.first()
            val last = points.last()
            if (first == last) return true
            val scale = metresPerDegree((first.y + last.y) / 2.0)
            return vecLength((last.x - first.x) * scale.x, (last.y - first.y) * scale.y) < 1.0
        }

    fun project(
        coordinate: Coordinate,
        lower: Double,
        upper: Double,
        course: Double? = null
    ): Projection? {
        if (!lower.isFinite() || !upper.isFinite() || lower > minOf(upper, length)) return null
        val here = Vec2(turn(firstLongitude, coordinate.longitude), coordinate.latitude)
        val scale = metresPerDegree(coordinate.latitude)
        val usableCourse = course?.takeIf { it.isFinite() }
        var best: Projection? = null
        for (i in segmentAt(lower) until points.size - 1) {
            if (cumulative[i] > upper) break
            if (usableCourse != null && runs(i, usableCourse)) continue
            val fit = nearest(i, here, scale, lower, upper)
            if (best == null || fit.offset < best.offset) {
                best = Projection(fit.along, fit.offset)
            }
        }
        return best
    }

    fun projectForward(
        coordinate: Coordinate,
        from: Double,
        upper: Double
    ): Projection? {
        if (!from.isFinite() || !upper.isFinite() || from > minOf(upper, length)) return null
        val here = Vec2(turn(firstLongitude, coordinate.longitude), coordinate.latitude)
        val scale = metresPerDegree(coordinate.latitude)
        for (i in segmentAt(from) until points.size - 1) {
            if (cumulative[i] > upper) break
            val fit = nearest(i, here, scale, from, upper)
            if (fit.isAtEnd && i + 2 < points.size && cumulative[i + 1] < upper) continue
            return Projection(fit.along, fit.offset)
        }
        return null
    }

    fun runsAgainst(course: Double, at: Double): Boolean = runs(segmentAt(at), course)

    private fun runs(segment: Int, course: Double): Boolean {
        val a = points[segment]
        val b = points[segment + 1]
        val scale = metresPerDegree(a.y)
        val wx = (b.x - a.x) * scale.x
        val wy = (b.y - a.y) * scale.y
        val angle = course * PI / 180.0
        return wx * sin(angle) + wy * cos(angle) < 0.0
    }

    private data class NearestResult(val along: Double, val offset: Double, val isAtEnd: Boolean)

    private fun nearest(
        i: Int,
        here: Vec2,
        scale: Vec2,
        lower: Double,
        upper: Double
    ): NearestResult {
        val p0 = points[i]
        val p1 = points[i + 1]
        val ax = (p0.x - here.x) * scale.x
        val ay = (p0.y - here.y) * scale.y
        val abx = (p1.x - p0.x) * scale.x
        val aby = (p1.y - p0.y) * scale.y
        val segLen = cumulative[i + 1] - cumulative[i]
        val denom = abx * abx + aby * aby
        if (!(segLen > 0.0) || !(denom > 0.0) || !denom.isFinite()) {
            return NearestResult(
                along = cumulative[i],
                offset = vecLength(ax, ay),
                isAtEnd = false
            )
        }
        val least = ((lower - cumulative[i]) / segLen).coerceIn(0.0, 1.0)
        val most = ((upper - cumulative[i]) / segLen).coerceIn(least, 1.0)
        val t = (-(ax * abx + ay * aby) / denom).coerceIn(least, most)
        return NearestResult(
            along = cumulative[i] + t * segLen,
            offset = vecLength(ax + abx * t, ay + aby * t),
            isAtEnd = t == 1.0
        )
    }

    private fun segmentAt(along: Double): Int {
        var lo = 0
        var hi = cumulative.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (cumulative[mid] <= along) lo = mid else hi = mid
        }
        return lo
    }

    private fun positionAt(along: Double): Vec2 {
        val i = segmentAt(along)
        val segLen = cumulative[i + 1] - cumulative[i]
        if (!(segLen > 0.0)) return points[i]
        val t = ((along - cumulative[i]) / segLen).coerceIn(0.0, 1.0)
        val p0 = points[i]
        val p1 = points[i + 1]
        return Vec2(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
    }

    fun positions(every: Double): List<Vec2> {
        if (!every.isFinite() || every <= 0.0) return emptyList()
        val result = mutableListOf<Vec2>()
        var i = 0
        var along = 0.0
        while (along <= length) {
            while (i < cumulative.size - 2 && cumulative[i + 1] <= along) i++
            val segLen = cumulative[i + 1] - cumulative[i]
            val p0 = points[i]
            if (segLen > 0.0) {
                val t = ((along - cumulative[i]) / segLen).coerceIn(0.0, 1.0)
                val p1 = points[i + 1]
                result.add(Vec2(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t))
            } else {
                result.add(p0)
            }
            along += every
        }
        return result
    }

    fun coordinateAt(along: Double): Coordinate {
        val pos = positionAt(along)
        val lon = turn(0.0, firstLongitude + pos.x)
        return Coordinate.of(pos.y.coerceIn(-90.0, 90.0), lon) ?: Coordinate.of(0.0, 0.0)!!
    }

    fun bearing(from: Double, to: Double): Double? = bearing(positionAt(from), positionAt(to))

    fun turnAt(along: Double, arm: Double): Double? {
        val incoming = bearing(along - arm, along) ?: return null
        val outgoing = bearing(along, along + arm) ?: return null
        return turn(incoming, outgoing)
    }

    fun turnSpan(from: Double, to: Double, piece: Double = 15.0): Double {
        if (!from.isFinite() || !to.isFinite() || !piece.isFinite() || piece <= 0.0) return 0.0
        var total = 0.0
        var last = bearing(from, from + piece)
        var at = from + piece
        while (at < to) {
            val next = bearing(at, at + piece)
            if (next != null) {
                if (last != null) total += turn(last, next)
                last = next
            }
            at += piece
        }
        return total
    }

    fun turning(from: Double, to: Double, side: Double): Pair<Double, Double> {
        val turns = mutableListOf<Pair<Double, Double>>()
        for (i in maxOf(segmentAt(from), 1) until points.size - 1) {
            if (cumulative[i] < from) continue
            if (cumulative[i] > to) break
            val scale = metresPerDegree(points[i].y)
            val prev = points[i - 1]
            val cur = points[i]
            val next = points[i + 1]
            val inHeading = heading((cur.x - prev.x) * scale.x, (cur.y - prev.y) * scale.y)
            val outHeading = heading((next.x - cur.x) * scale.x, (next.y - cur.y) * scale.y)
            turns.add(cumulative[i] to side * turn(inHeading, outHeading))
        }
        val degrees = turns.sumOf { it.second }
        if (degrees <= 0.0) return degrees to 0.0
        var sum = 0.0
        var first: Double? = null
        var last: Double? = null
        for ((along, delta) in turns) {
            sum += delta
            if (first == null && sum >= degrees * 0.1) first = along
            if (sum < degrees * 0.9) last = null else if (last == null) last = along
        }
        return degrees to maxOf((last ?: to) - (first ?: from), 0.0)
    }

    fun isBackOnCourse(from: Double, to: Double): Boolean {
        val into = bearing(from - 20.0, from) ?: return false
        val out = bearing(to, to + 20.0) ?: return false
        if (abs(turn(into, out)) >= 15.0) return false
        val before = positionAt(from)
        val after = positionAt(to)
        val angle = into * PI / 180.0
        val scale = metresPerDegree(before.y)
        val wx = (after.x - before.x) * scale.x
        val wy = (after.y - before.y) * scale.y
        return abs(wx * cos(angle) - wy * sin(angle)) < 5.0
    }

    companion object {
        fun of(coordinates: List<Coordinate>): RoutePolyline? {
            val first = coordinates.firstOrNull() ?: return null
            val firstLon = first.longitude
            val points = mutableListOf(Vec2(0.0, first.latitude))
            val cumulative = mutableListOf(0.0)
            val alongs = mutableListOf(0.0)
            var east = 0.0
            for (i in 1 until coordinates.size) {
                val before = coordinates[i - 1]
                val c = coordinates[i]
                east += turn(before.longitude, c.longitude)
                val last = points.last()
                val p = Vec2(east, c.latitude)
                val scale = metresPerDegree((p.y + last.y) / 2.0)
                val step = vecLength((p.x - last.x) * scale.x, (p.y - last.y) * scale.y)
                if (step > 0.01) {
                    points.add(p)
                    cumulative.add(cumulative.last() + step)
                }
                alongs.add(cumulative.last())
            }
            if (points.size < 2) return null
            return RoutePolyline(
                length = cumulative.last(),
                alongs = alongs.toDoubleArray(),
                points = points,
                cumulative = cumulative.toDoubleArray(),
                firstLongitude = firstLon
            )
        }

        fun bearing(start: Vec2, end: Vec2): Double? {
            val scale = metresPerDegree(start.y)
            val wx = (end.x - start.x) * scale.x
            val wy = (end.y - start.y) * scale.y
            return if (vecLength(wx, wy) > 1.0) heading(wx, wy) else null
        }

        private fun heading(wx: Double, wy: Double): Double {
            val degrees = atan2(wx, wy) * 180.0 / PI
            return if (degrees < 0.0) degrees + 360.0 else degrees
        }

        fun turn(incoming: Double, outgoing: Double): Double {
            var d = (outgoing - incoming) % 360.0
            if (d <= -180.0) d += 360.0
            if (d > 180.0) d -= 360.0
            return d
        }

        private fun metresPerDegree(latitude: Double): Vec2 =
            Vec2(cos(latitude * PI / 180.0) * 111_320.0, 110_574.0)

        private fun vecLength(x: Double, y: Double): Double = sqrt(x * x + y * y)
    }
}
