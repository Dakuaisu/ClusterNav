package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate

object StopPlanner {
    fun bestOrder(stops: List<Coordinate>, start: Coordinate, end: Coordinate): List<Int> {
        val n = stops.size
        if (n <= 1 || n > 12) return stops.indices.toList()
        val all = 1 shl n
        val between = Array(n) { i -> DoubleArray(n) { j -> stops[i].distanceTo(stops[j]) } }
        val home = DoubleArray(n) { i -> stops[i].distanceTo(end) }
        val best = Array(all) { DoubleArray(n) { Double.POSITIVE_INFINITY } }
        val before = Array(all) { IntArray(n) { -1 } }
        for (i in 0 until n) best[1 shl i][i] = start.distanceTo(stops[i])
        for (visited in 1 until all) {
            for (last in 0 until n) {
                val cur = best[visited][last]
                if (!cur.isFinite()) continue
                for (next in 0 until n) {
                    if ((visited and (1 shl next)) != 0) continue
                    val dist = cur + between[last][next]
                    val grown = visited or (1 shl next)
                    if (dist < best[grown][next] - 0.001) {
                        best[grown][next] = dist
                        before[grown][next] = last
                    }
                }
            }
        }
        var visited = all - 1
        var last = (0 until n).minByOrNull { best[visited][it] + home[it] } ?: return stops.indices.toList()
        val order = mutableListOf<Int>()
        while (last >= 0) {
            order.add(last)
            val prev = before[visited][last]
            visited = visited and (1 shl last).inv()
            last = prev
        }
        return order.reversed()
    }

    /** Where a new stop fits with the least extra riding, as the crow flies. */
    fun bestPosition(
        stop: Coordinate,
        among: List<Coordinate>,
        start: Coordinate,
        end: Coordinate
    ): Int {
        val path = listOf(start) + among + listOf(end)
        var bestIndex = among.size
        var bestExtra = Double.POSITIVE_INFINITY
        for (i in 0 until path.size - 1) {
            val a = path[i]
            val b = path[i + 1]
            val extra = a.distanceTo(stop) + stop.distanceTo(b) - a.distanceTo(b)
            if (extra < bestExtra) {
                bestExtra = extra
                bestIndex = i
            }
        }
        return bestIndex
    }
}
