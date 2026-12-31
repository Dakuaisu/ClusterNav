package com.clusternav.core.hazards

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.routing.RouteLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.cos

class RoadAlertPlannerTests {
    private fun at(eastMetres: Double, northMetres: Double): Coordinate {
        val lat = northMetres / 111_319.49079327358
        val lon = eastMetres / (111_319.49079327358 * cos(Math.toRadians(lat)))
        return Coordinate.of(lat, lon)!!
    }

    private fun sample(
        x: Double = 0.0,
        y: Double = 0.0,
        speed: Double? = 12.5,
        course: Double? = 0.0
    ): LocationSample = LocationSample(
        coordinate = at(x, y),
        horizontalAccuracy = 5.0,
        timestampMs = 0L,
        speed = speed,
        course = course
    )

    private fun candidate(
        id: Int,
        x: Double,
        y: Double,
        bearing: Double? = null,
        oneway: Boolean = false
    ) = RoadAlertPlanner.Candidate(id = id, at = at(x, y), bearing = bearing, oneway = oneway)

    @Test
    fun alertsAheadOnlyOnce() {
        val planner = RoadAlertPlanner<Int>(leastLead = 100.0)
        val candidates = listOf(candidate(1, 0.0, 100.0), candidate(2, 0.0, -100.0), candidate(3, 40.0, 100.0))
        assertEquals(listOf(1), planner.check(candidates, sample(), null).map { it.id })
        assertTrue(planner.check(candidates, sample(), null).isEmpty())
    }

    @Test
    fun roadDirectionFiltersCrossingsAndOppositeCarriageways() {
        val planner = RoadAlertPlanner<Int>(leastLead = 100.0)
        val candidates = listOf(
            candidate(1, 0.0, 100.0, bearing = 90.0),
            candidate(2, 0.0, 100.0, bearing = 180.0, oneway = true),
            candidate(3, 0.0, 100.0, bearing = 180.0)
        )
        assertEquals(listOf(3), planner.check(candidates, sample(), null).map { it.id })
    }

    @Test
    fun leadGrowsWithSpeedAndNeedsACourse() {
        val pin = candidate(1, 0.0, 250.0)
        val planner = RoadAlertPlanner<Int>(leastLead = 100.0)
        assertTrue(planner.check(listOf(pin), sample(speed = 12.5), null).isEmpty())
        assertTrue(planner.check(listOf(pin), sample(speed = 2.0), null).isEmpty())
        assertTrue(planner.check(listOf(pin), sample(speed = 25.0, course = null), null).isEmpty())
        assertEquals(listOf(1), planner.check(listOf(pin), sample(speed = 25.0), null).map { it.id })
    }

    @Test
    fun passedPlaceCanAlertAgain() {
        val pin = candidate(1, 0.0, 100.0)
        val planner = RoadAlertPlanner<Int>(leastLead = 100.0)
        assertEquals(1, planner.check(listOf(pin), sample(), null).size)
        assertTrue(planner.check(listOf(pin), sample(0.0, 250.0), null).isEmpty())
        assertEquals(1, planner.check(listOf(pin), sample(), null).size)
    }

    @Test
    fun hairpinUsesDistanceAlongTheRoute() {
        val line = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 400.0), at(30.0, 400.0), at(30.0, 0.0)))!!
        val pin = candidate(1, 30.0, 300.0)
        val planner = RoadAlertPlanner<Int>(leastLead = 250.0)
        val alerts = planner.check(listOf(pin), sample(0.0, 300.0), line to 300.0)
        assertEquals(1, alerts.size)
        assertTrue(abs(alerts.first().metres - 230) < 10)
    }
}
