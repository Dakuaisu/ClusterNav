package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.protocol.Maneuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OnDeviceRoutingTests {
    private fun encodePolyline6(points: List<Pair<Double, Double>>): String {
        val sb = StringBuilder()
        var prevLat = 0
        var prevLon = 0
        fun encodeVal(v: Int) {
            var x = if (v < 0) (v shl 1).inv() else (v shl 1)
            while (x >= 0x20) {
                sb.append(((0x20 or (x and 0x1F)) + 63).toChar())
                x = x shr 5
            }
            sb.append((x + 63).toChar())
        }
        for ((lat, lon) in points) {
            val iLat = Math.round(lat * 1e6).toInt()
            val iLon = Math.round(lon * 1e6).toInt()
            encodeVal(iLat - prevLat)
            encodeVal(iLon - prevLon)
            prevLat = iLat
            prevLon = iLon
        }
        return sb.toString()
    }

    @Test
    fun buildsValhallaRequestWithMotorcycleOptionsHeadingAndExclusions() {
        val origin = Coordinate.of(28.60, 77.20)!!
        val dest = Coordinate.of(28.70, 77.30)!!
        val blocked = BlockedRoad.of(listOf(Coordinate.of(28.65, 77.25)!!, Coordinate.of(28.652, 77.252)!!))!!
        val query = DirectionsQuery(
            origin = origin,
            destination = dest,
            avoidTolls = true,
            avoidHighways = true,
            heading = -10.0,
            alternatives = true,
            avoiding = listOf(blocked)
        )
        val json = OnDeviceRouteRequest.json(query)
        assertTrue(json.contains("\"costing\":\"motorcycle\""))
        assertTrue(json.contains("\"use_highways\":0.0"))
        assertTrue(json.contains("\"use_tolls\":0.0"))
        assertTrue(json.contains("\"heading\":350"))
        assertTrue(json.contains("\"alternates\":0"))
        assertTrue(json.contains("\"exclude_locations\""))
    }

    @Test
    fun mapsValhallaResponseRoundaboutMergeAndAsciiFilter() {
        val shape = encodePolyline6(
            listOf(
                28.6000 to 77.2000,
                28.6050 to 77.2000,
                28.6055 to 77.2005,
                28.6100 to 77.2050
            )
        )
        val response = """
            {
              "trip": {
                "units": "kilometers",
                "summary": {"time": 120.0, "length": 1.5, "has_toll": false, "has_highway": true},
                "legs": [{
                  "shape": "${shape.replace("\\", "\\\\")}",
                  "maneuvers": [
                    {"type": 1, "begin_shape_index": 0, "end_shape_index": 1, "length": 0.5, "street_names": ["Janpath"]},
                    {"type": 26, "begin_shape_index": 1, "end_shape_index": 2, "roundabout_exit_count": 2},
                    {"type": 27, "begin_shape_index": 2, "end_shape_index": 3, "length": 0.8, "street_names": ["Rajpath"]},
                    {"type": 4, "begin_shape_index": 3, "end_shape_index": 3}
                  ]
                }]
              }
            }
        """.trimIndent()

        val result = OnDeviceRouteMapper.result(Result.success(response))
        assertTrue(result is RouteResult.Success)
        val candidates = (result as RouteResult.Success).value
        assertEquals(1, candidates.size)
        val first = candidates.first()
        assertEquals(1_500.0, first.option.distanceMetres, 1e-6)
        assertTrue(first.option.hasHighways)
        assertEquals("Rajpath", first.option.name)
        assertEquals(2, first.route.steps.size)
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, first.route.steps[0].maneuver)
        assertEquals(2, first.route.steps[0].roundaboutExit)
        assertEquals(Maneuver.ARRIVAL, first.route.steps[1].maneuver)

        assertNull(OnDeviceRouteMapper.roadName(listOf("राजपथ")))
        assertEquals("NH 48", OnDeviceRouteMapper.roadName(listOf("NH 48")))
        assertNotNull(OnDeviceRouteMapper.failure(170) as? RouteRequestFailure.NoOfflineMap)
        assertNotNull(OnDeviceRouteMapper.failure(442) as? RouteRequestFailure.NoRoute)
        assertNotNull(OnDeviceRouteMapper.failure(171) as? RouteRequestFailure.Unreachable)
    }

    @Test
    fun twistinessDistinguishesStandoutAndForwardRouteAvoidsUTurn() {
        assertEquals(1, Twistiness.standout(listOf(40.0, 220.0, 60.0)))
        assertNull(Twistiness.standout(listOf(40.0, 80.0)))

        val north = Coordinate.of(28.600, 77.200)!!
        val northEnd = north.moved(250.0, 0.0)!!
        val southEnd = north.moved(250.0, 180.0)!!
        val uTurnRoute = com.clusternav.core.guidance.PlannedRoute(
            listOf(com.clusternav.core.guidance.PlannedStep(listOf(north, southEnd), "")),
            expectedTravelSeconds = 60.0
        )
        val straightRoute = com.clusternav.core.guidance.PlannedRoute(
            listOf(com.clusternav.core.guidance.PlannedStep(listOf(north, northEnd), "")),
            expectedTravelSeconds = 120.0
        )
        assertEquals(1, ForwardRoute.best(listOf(uTurnRoute, straightRoute), course = 0.0))
    }
}
