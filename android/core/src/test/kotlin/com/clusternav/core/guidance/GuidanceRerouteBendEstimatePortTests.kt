package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.routing.ForwardRoute
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

class GuidanceRerouteBendEstimatePortTests {
    private val origin = Coordinate.of(28.6000, 77.2000)!!

    private fun at(x: Double, y: Double): Coordinate {
        val north = origin.moved(y, 0.0)!!
        return north.moved(x, 90.0)!!
    }

    private fun roundaboutRoute(
        radius: Double,
        sweep: Double,
        instructions: String = "At the traffic circle, take the second exit onto Exit Road",
        exitRoad: Double = 200.0,
        drivingSide: DrivingSide = DrivingSide.LEFT
    ): PlannedRoute {
        val mirror = if (drivingSide == DrivingSide.LEFT) 1.0 else -1.0
        fun p(x: Double, y: Double) = at(mirror * x, y)
        val leg = mutableListOf<Coordinate>()
        val startY = -radius - 300.0
        for (i in 0..30) leg.add(p(0.0, startY + (-radius - startY) * i / 30.0))
        var theta = -90.0
        val end = -90.0 - sweep
        while (theta > end) {
            theta -= 3.0
            val t = maxOf(theta, end) * PI / 180.0
            leg.add(p(radius * cos(t), radius * sin(t)))
        }
        val t = end * PI / 180.0
        val ex = radius * cos(t)
        val ey = radius * sin(t)
        val out = listOf(p(ex, ey), p(ex + cos(t) * exitRoad, ey + sin(t) * exitRoad))
        return PlannedRoute(
            steps = listOf(
                PlannedStep(listOf(leg[0]), ""),
                PlannedStep(leg, instructions),
                PlannedStep(out, "Arrive at the destination")
            ),
            expectedTravelSeconds = 120.0
        )
    }

    private fun bendRoad(vararg bends: Pair<Double, Double>, apart: Double = 0.0): List<Coordinate> {
        var x = 0.0
        var y = 0.0
        var heading = 0.0
        val pts = mutableListOf(at(0.0, 0.0))
        fun go(metres: Double, turning: Double) {
            val pieces = kotlin.math.ceil(metres / 10.0).toInt().coerceAtLeast(1)
            val piece = metres / pieces
            repeat(pieces) {
                heading += turning / pieces / 2.0
                x += piece * sin(heading * PI / 180.0)
                y += piece * cos(heading * PI / 180.0)
                heading += turning / pieces / 2.0
                pts.add(at(x, y))
            }
        }
        go(600.0, 0.0)
        bends.forEachIndexed { idx, (radius, degrees) ->
            if (idx > 0 && apart > 0.0) go(apart, 0.0)
            go(radius * abs(degrees) * PI / 180.0, degrees)
        }
        go(600.0, 0.0)
        return pts
    }

    @Test
    fun forwardRoutePrefersGoingOnUnlessMoreThanTwoMinutesSlower() {
        fun route(pts: List<Coordinate>, secs: Double) =
            PlannedRoute(listOf(PlannedStep(pts, "")), secs)
        val back = route(listOf(at(0.0, 0.0), at(0.0, -2_000.0)), 300.0)
        val uTurnAhead = route(listOf(at(0.0, 0.0), at(0.0, 100.0), at(8.0, 100.0), at(8.0, -2_000.0)), 300.0)
        val on = route(listOf(at(0.0, 0.0), at(0.0, 800.0), at(500.0, 800.0), at(500.0, -2_000.0)), 400.0)
        val tooSlow = route(listOf(at(0.0, 0.0), at(0.0, 800.0), at(500.0, 800.0), at(500.0, -2_000.0)), 430.0)

        assertEquals(1, ForwardRoute.best(listOf(back, on), course = 0.0))
        assertEquals(1, ForwardRoute.best(listOf(uTurnAhead, on), course = 0.0))
        assertEquals(0, ForwardRoute.best(listOf(back, tooSlow), course = 0.0))
        assertNull(ForwardRoute.best(emptyList(), course = 0.0))
        assertTrue(ForwardRoute.turnsBack(route(listOf(at(0.0, 0.0), at(0.0, -18.0)), 5.0), course = 0.0))
        assertFalse(ForwardRoute.turnsBack(route(listOf(at(0.0, 0.0), at(0.0, 18.0)), 5.0), course = 0.0))
    }

    @Test
    fun drivingSideAndRoundaboutsHandleLeftAndRightAndMidRideSwitch() {
        listOf("IN", "gb", "AU", "JP").forEach {
            assertEquals(DrivingSide.LEFT, DrivingSidePreference.AUTOMATIC.resolved(it))
        }
        listOf("US", "DE", "ES", "", null).forEach {
            assertEquals(DrivingSide.RIGHT, DrivingSidePreference.AUTOMATIC.resolved(it))
        }
        assertEquals(DrivingSide.LEFT, DrivingSidePreference.LEFT.resolved("US"))
        assertEquals(DrivingSide.RIGHT, DrivingSidePreference.RIGHT.resolved("IN"))

        val leftRb = GuidanceEngine.create(
            roundaboutRoute(40.0, 270.0, drivingSide = DrivingSide.LEFT),
            SessionId(),
            RouteGeneration(0),
            GuidanceEngineConfiguration(drivingSide = DrivingSide.LEFT)
        )!!
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, leftRb.maneuvers.first().maneuver)
        assertEquals(RoundaboutDirection.RIGHT, leftRb.maneuvers.first().roundaboutDirection)
        assertEquals(2, leftRb.maneuvers.first().exitNumber)

        val rightRb = GuidanceEngine.create(
            roundaboutRoute(40.0, 270.0, drivingSide = DrivingSide.RIGHT),
            SessionId(),
            RouteGeneration(0),
            GuidanceEngineConfiguration(drivingSide = DrivingSide.RIGHT)
        )!!
        assertEquals(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, rightRb.maneuvers.first().maneuver)
        assertEquals(RoundaboutDirection.LEFT, rightRb.maneuvers.first().roundaboutDirection)

        // Switching driving side mid-ride updates roundabout circulation without losing progress.
        val engine = GuidanceEngine.create(
            roundaboutRoute(40.0, 270.0, drivingSide = DrivingSide.RIGHT),
            SessionId(),
            RouteGeneration(0),
            GuidanceEngineConfiguration(drivingSide = DrivingSide.LEFT)
        )!!
        val fix = LocationFix(at(0.0, -240.0), 5.0, MonotonicInstant(0.seconds))
        val before = engine.update(fix).snapshot
        val progress = engine.progressMetres
        engine.setDrivingSide(DrivingSide.RIGHT)
        assertEquals(progress, engine.progressMetres, 1e-6)
        val after = engine.update(fix).snapshot
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, before.step?.maneuver)
        assertEquals(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, after.step?.maneuver)
    }

    @Test
    fun sharpBendDetectsHairpinAndRespectsSpeedThresholdsAndStraightRoads() {
        val route = PlannedRoute(listOf(PlannedStep(bendRoad(15.0 to -170.0), "")), 100.0)
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0))!!
        for (y in 0..500 step 10) {
            engine.update(LocationFix(at(0.0, y.toDouble()), 5.0, MonotonicInstant((y / 10).seconds)))
        }
        assertEquals(1, engine.bends.size)
        val fast = engine.sharpBend(80.0 / 3.6)
        assertNotNull(fast)
        assertTrue(fast!!.isLeft && fast.isHairpin && fast.isHeavy)
        assertTrue(fast.distanceMetres in 60..110)
        assertNull(engine.sharpBend(40.0 / 3.6))

        val straight = GuidanceEngine.create(
            PlannedRoute(listOf(PlannedStep(bendRoad(200.0 to 90.0), "")), 100.0),
            SessionId(),
            RouteGeneration(0)
        )!!
        assertTrue(straight.bends.isEmpty())
    }

    @Test
    fun guidanceEstimateCountsDownThroughGpsGapAndStopsWhenPastTurnOrStopped() {
        val route = PlannedRoute(
            listOf(
                PlannedStep(listOf(at(0.0, 0.0), at(0.0, 2_000.0)), "Turn left onto First Cross"),
                PlannedStep(listOf(at(0.0, 2_000.0), at(-500.0, 2_000.0)), "Arrive at the destination")
            ),
            expectedTravelSeconds = 300.0
        )
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0))!!
        for (y in 0..1_200 step 300) {
            engine.update(LocationFix(at(0.0, y.toDouble()), 5.0, MonotonicInstant((y / 10).seconds)))
        }
        engine.update(LocationFix(at(0.0, 1_400.0), 5.0, MonotonicInstant(300.seconds)))

        assertNull(engine.estimate(MonotonicInstant(304.seconds), speed = 10.0))
        val e10 = engine.estimate(MonotonicInstant(310.seconds), speed = 10.0)
        assertNotNull(e10)
        assertEquals(Maneuver.TURN_LEFT, e10!!.step.maneuver)
        assertEquals(500, e10.step.distanceMetres)
        assertFalse(e10.isNear)

        val e50 = engine.estimate(MonotonicInstant(350.seconds), speed = 10.0)
        assertNotNull(e50)
        assertTrue(e50!!.isNear)

        assertNull(engine.estimate(MonotonicInstant(361.seconds), speed = 10.0))
        assertNull(engine.estimate(MonotonicInstant(310.seconds), speed = 1.0))
        assertTrue(abs(engine.progressMetres - 1_400.0) < 5.0)
    }

    @Test
    fun offRouteRerouteRespectsThreeFixThresholdAndCooldown() {
        val route = PlannedRoute(
            listOf(
                PlannedStep(listOf(at(0.0, 0.0), at(0.0, 1_000.0)), "Turn right"),
                PlannedStep(listOf(at(0.0, 1_000.0), at(500.0, 1_000.0)), "Arrive")
            ),
            expectedTravelSeconds = 120.0
        )
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0))!!
        engine.update(LocationFix(at(0.0, 0.0), 5.0, MonotonicInstant(0.seconds)))
        assertFalse(engine.update(LocationFix(at(-120.0, 10.0), 5.0, MonotonicInstant(1.seconds))).requestReroute)
        assertFalse(engine.update(LocationFix(at(-120.0, 20.0), 5.0, MonotonicInstant(2.seconds))).requestReroute)
        assertTrue(engine.update(LocationFix(at(-120.0, 30.0), 5.0, MonotonicInstant(3.seconds))).requestReroute)
        // Within 15 s cooldown: no second reroute request yet.
        assertFalse(engine.update(LocationFix(at(-120.0, 40.0), 5.0, MonotonicInstant(10.seconds))).requestReroute)
        assertTrue(engine.update(LocationFix(at(-120.0, 50.0), 5.0, MonotonicInstant(20.seconds))).requestReroute)
    }
}
