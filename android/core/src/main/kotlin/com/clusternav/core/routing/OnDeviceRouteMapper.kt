package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.protocol.Maneuver
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object OnDeviceRouteMapper {
    private const val ENTER_ROUNDABOUT = 26
    private const val LEAVE_ROUNDABOUT = 27
    private val jsonCodec = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Answer(
        val trip: Trip,
        val alternates: List<Alternate>? = null
    )

    @Serializable
    private data class Alternate(val trip: Trip)

    @Serializable
    private data class Trip(
        val legs: List<Leg>,
        val summary: Summary,
        val units: String? = null
    )

    @Serializable
    private data class Summary(
        val time: Double,
        val length: Double,
        @SerialName("has_toll") val hasToll: Boolean? = null,
        @SerialName("has_highway") val hasHighway: Boolean? = null
    )

    @Serializable
    private data class Leg(
        val shape: String,
        val maneuvers: List<Turn>
    )

    @Serializable
    private data class Turn(
        val type: Int,
        @SerialName("begin_shape_index") val beginShapeIndex: Int,
        @SerialName("end_shape_index") val endShapeIndex: Int,
        val length: Double? = null,
        @SerialName("street_names") val streetNames: List<String>? = null,
        @SerialName("begin_street_names") val beginStreetNames: List<String>? = null,
        @SerialName("roundabout_exit_count") val roundaboutExitCount: Int? = null
    ) {
        val road: String? get() = roadName(beginStreetNames) ?: roadName(streetNames)
    }

    private data class Placed(val turn: Turn, val after: MutableList<Coordinate>)

    fun result(answer: Result<String>): RouteResult<List<PlannedCandidate>> {
        val json = answer.getOrElse { error ->
            return when (error) {
                is OnDeviceEngineFailure.NotReady -> RouteResult.Failure(RouteRequestFailure.Network)
                is OnDeviceEngineFailure.Engine -> RouteResult.Failure(failure(error.code))
                else -> RouteResult.Failure(RouteRequestFailure.Other(error.message ?: "unknown"))
            }
        }
        val list = candidates(json)
            ?: return RouteResult.Failure(RouteRequestFailure.Other("on-device answer unreadable"))
        return RouteResult.Success(list)
    }

    fun failure(code: Int): RouteRequestFailure = when (code) {
        171, 441 -> RouteRequestFailure.Unreachable("The offline map has no road near the start or the end of this trip.")
        442 -> RouteRequestFailure.NoRoute
        170 -> RouteRequestFailure.NoOfflineMap
        154 -> RouteRequestFailure.Other("route too long")
        else -> RouteRequestFailure.Other("on-device $code")
    }

    fun candidates(json: String): List<PlannedCandidate>? {
        val answer = runCatching { jsonCodec.decodeFromString(Answer.serializer(), json) }.getOrNull() ?: return null
        val trips = buildList {
            add(answer.trip)
            answer.alternates?.forEach { add(it.trip) }
        }.take(3)
        val found = mutableListOf<PlannedCandidate>()
        for ((id, trip) in trips.withIndex()) {
            val candidate = candidate(trip, id)
            if (candidate != null) {
                found.add(candidate)
            } else if (id == 0) {
                return null
            }
        }
        return found.sortedBy { it.option.expectedSeconds }
    }

    private fun candidate(trip: Trip, id: Int): PlannedCandidate? {
        val turns = turns(trip.legs) ?: return null
        if (!trip.summary.time.isFinite() || trip.summary.time < 0.0 || !trip.summary.length.isFinite()) return null
        val route = PlannedRoute(steps = steps(turns), expectedTravelSeconds = trip.summary.time)
        val named = turns.filter { it.turn.road != null }.maxByOrNull { it.turn.length ?: 0.0 }
        val routeName = named?.let { roadName(it.turn.streetNames) ?: it.turn.road } ?: ""
        val unitScale = if (trip.units == "miles") 1_609.344 else 1_000.0
        val option = RouteOption(
            id = id,
            name = routeName,
            distanceMetres = trip.summary.length * unitScale,
            expectedSeconds = trip.summary.time,
            hasTolls = trip.summary.hasToll ?: false,
            hasHighways = trip.summary.hasHighway ?: false,
            twistiness = Twistiness.score(route),
            source = RouteSource.ON_DEVICE
        )
        val fullLine = mutableListOf<Coordinate>()
        for (placed in turns) join(fullLine, placed.after)
        return PlannedCandidate(route = route, line = fullLine, option = option)
    }

    private fun turns(legs: List<Leg>): List<Placed>? {
        val all = mutableListOf<Placed>()
        for (leg in legs) {
            val points = decodePolyline6(leg.shape) ?: return null
            if (leg.maneuvers.size < 2) return null
            var reached = 0
            val placed = mutableListOf<Placed>()
            for (turn in leg.maneuvers) {
                if (turn.beginShapeIndex < reached ||
                    turn.endShapeIndex < turn.beginShapeIndex ||
                    turn.endShapeIndex >= points.size
                ) {
                    return null
                }
                reached = turn.beginShapeIndex
                placed.add(Placed(turn, points.subList(turn.beginShapeIndex, turn.endShapeIndex + 1).toMutableList()))
            }
            if (all.isEmpty()) {
                all.addAll(placed)
            } else {
                all.removeAt(all.lastIndex)
                join(all.last().after, placed.first().after)
                all.addAll(placed.drop(1))
            }
        }
        return all.ifEmpty { null }
    }

    private fun steps(turns: List<Placed>): List<PlannedStep> {
        val steps = mutableListOf<PlannedStep>()
        var road = turns[0].after.toMutableList()
        var next = 1
        while (next < turns.size) {
            val turn = turns[next].turn
            if (turn.type == ENTER_ROUNDABOUT && next + 1 < turns.size && turns[next + 1].turn.type == LEAVE_ROUNDABOUT) {
                join(road, turns[next].after)
                steps.add(
                    PlannedStep(
                        points = road.toList(),
                        instructions = "",
                        maneuver = Maneuver.ROUNDABOUT_CLOCKWISE,
                        road = turns[next + 1].turn.road,
                        roundaboutExit = turn.roundaboutExitCount?.takeIf { it >= 1 }
                    )
                )
                next += 1
            } else {
                steps.add(
                    PlannedStep(
                        points = road.toList(),
                        instructions = "",
                        maneuver = maneuver(turn.type) ?: Maneuver.UNSUPPORTED,
                        road = turn.road
                    )
                )
            }
            road = turns[next].after.toMutableList()
            next += 1
        }
        return steps
    }

    private fun join(points: MutableList<Coordinate>, more: List<Coordinate>) {
        if (more.isEmpty()) return
        val start = if (points.isNotEmpty() && points.last() == more.first()) 1 else 0
        for (i in start until more.size) points.add(more[i])
    }

    fun maneuver(type: Int): Maneuver? = when (type) {
        1, 2, 3 -> null
        4, 5, 6 -> Maneuver.ARRIVAL
        7, 8, 17, 22, 29 -> Maneuver.STRAIGHT
        9 -> Maneuver.SLIGHT_RIGHT
        10 -> Maneuver.TURN_RIGHT
        11 -> Maneuver.SHARP_RIGHT
        12 -> Maneuver.U_TURN_RIGHT
        13 -> Maneuver.U_TURN_LEFT
        14 -> Maneuver.SHARP_LEFT
        15 -> Maneuver.TURN_LEFT
        16 -> Maneuver.SLIGHT_LEFT
        18, 20 -> Maneuver.RAMP_RIGHT
        19, 21 -> Maneuver.RAMP_LEFT
        23 -> Maneuver.KEEP_RIGHT
        24 -> Maneuver.KEEP_LEFT
        25, 37, 38 -> Maneuver.MERGE
        LEAVE_ROUNDABOUT -> Maneuver.ROUNDABOUT_CLOCKWISE
        28 -> Maneuver.FERRY
        else -> Maneuver.UNSUPPORTED
    }

    fun roadName(names: List<String>?): String? {
        if (names.isNullOrEmpty()) return null
        for (raw in names) {
            val name = raw.trim()
            if (name.isEmpty()) continue
            val hasLatinOrDigit = name.any { ch ->
                (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9')
            }
            if (hasLatinOrDigit) return name
        }
        return null
    }

    fun decodePolyline6(text: String): List<Coordinate>? {
        val points = mutableListOf<Coordinate>()
        var latitude = 0L
        var longitude = 0L
        var index = 0
        val bytes = text.encodeToByteArray()

        fun readNumber(): Long? {
            if (index >= bytes.size) return null
            var result = 0L
            var shift = 0
            while (true) {
                if (index >= bytes.size) return null
                val b = bytes[index++].toInt() and 0xFF
                if (b !in 63..126 || shift > 35) return null
                val bits = b - 63
                result = result or ((bits and 0x1F).toLong() shl shift)
                shift += 5
                if (bits < 0x20) {
                    return if ((result and 1L) == 1L) (result ushr 1).inv() else (result ushr 1)
                }
            }
        }

        while (index < bytes.size) {
            val dLat = readNumber() ?: return null
            val dLon = readNumber() ?: return null
            try {
                latitude = Math.addExact(latitude, dLat)
                longitude = Math.addExact(longitude, dLon)
            } catch (_: ArithmeticException) {
                return null
            }
            val point = Coordinate.of(latitude / 1e6, longitude / 1e6) ?: return null
            points.add(point)
        }
        return if (points.size >= 2) points else null
    }
}
