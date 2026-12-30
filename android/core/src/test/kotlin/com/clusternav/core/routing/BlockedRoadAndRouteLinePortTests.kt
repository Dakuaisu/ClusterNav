package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.GuidanceEngine
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.protocol.Maneuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class BlockedRoadAndRouteLinePortTests {
    private val origin = Coordinate.of(28.6000, 77.2000)!!

    private fun at(x: Double, y: Double): Coordinate =
        origin.moved(y, 0.0)!!.moved(x, 90.0)!!

    private fun leg(from: Pair<Double, Double>, to: Pair<Double, Double>, step: Double = 20.0): List<Coordinate> {
        val len = hypot(to.first - from.first, to.second - from.second)
        val out = mutableListOf<Coordinate>()
        var d = 0.0
        while (d < len) {
            out.add(at(from.first + (to.first - from.first) * d / len, from.second + (to.second - from.second) * d / len))
            d += step
        }
        out.add(at(to.first, to.second))
        return out
    }

    private fun maneuvers(route: PlannedRoute, side: DrivingSide = DrivingSide.LEFT): List<Maneuver> =
        GuidanceEngine.create(
            route,
            SessionId(),
            RouteGeneration(0),
            com.clusternav.core.guidance.GuidanceEngineConfiguration(drivingSide = side)
        )?.maneuvers?.map { it.maneuver }.orEmpty()

    @Test
    fun blockedRoadDetectsAlongVsCrossingShortBlocksWaysRoundAndSamples() {
        val line = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 5_000.0)))!!
        val blocked = BlockedRoad.on(line, from = 1_000.0, metres = 500.0, speed = 0.0)!!
        assertTrue(blocked.points.first().distanceTo(at(0.0, 1_050.0)) < 2.0)
        assertTrue(blocked.points.last().distanceTo(at(0.0, 1_550.0)) < 2.0)
        assertNull(BlockedRoad.on(line, from = 4_990.0, metres = 500.0, speed = 0.0))

        assertTrue(blocked.isUsedBy(listOf(at(0.0, 1_000.0), at(0.0, 5_000.0))))
        assertTrue(blocked.isUsedBy(listOf(at(0.0, 5_000.0), at(0.0, 0.0))))
        assertFalse(blocked.isUsedBy(listOf(at(-900.0, 1_300.0), at(900.0, 1_300.0))))
        assertFalse(blocked.isUsedBy(listOf(at(0.0, 1_000.0), at(0.0, 1_060.0), at(600.0, 1_060.0), at(600.0, 5_000.0))))
        assertFalse(blocked.isUsedBy(listOf(at(40.0, 1_000.0), at(40.0, 5_000.0))))

        listOf(15.0, 30.0, 55.0, 80.0).forEach { m ->
            val short = BlockedRoad.on(line, from = 4_950.0 - m, metres = 500.0, speed = 0.0)!!
            assertTrue(short.isUsedBy(listOf(at(0.0, 4_000.0), at(0.0, 5_000.0))))
            assertFalse(short.isUsedBy(listOf(at(-900.0, 5_000.0 - m / 2.0), at(900.0, 5_000.0 - m / 2.0))))
        }

        assertEquals(3, blocked.waysRound.size)
        assertTrue(blocked.waysRound[0][0].distanceTo(at(400.0, 1_050.0)) < 5.0)
        assertTrue(blocked.waysRound[0][1].distanceTo(at(-400.0, 1_050.0)) < 5.0)

        val samples = blocked.samples()
        assertEquals(8, samples.size)
        assertTrue(samples.first().distanceTo(at(0.0, 1_080.0)) < 2.0)
        assertEquals(1, blocked.samples(spacing = 0.0).size)

        assertTrue(abs((blocked.endOn(line, 1_000.0) ?: 0.0) - 1_600.0) < 3.0)
        assertNull(blocked.endOn(line, 1_700.0))
    }

    @Test
    fun joinedRoutesMergeWithoutMiddleArrivalAndRespectDrivingSide() {
        val one = PlannedRoute(listOf(PlannedStep(listOf(at(0.0, 0.0), at(0.0, 500.0)), "Arrive", Maneuver.ARRIVAL, "Side St", 1)), 60.0)
        val two = PlannedRoute(listOf(PlannedStep(listOf(at(0.0, 500.0), at(700.0, 500.0)), "Arrive", Maneuver.ARRIVAL, "Main Rd")), 90.0)
        val joined = one.joined(two, DrivingSide.LEFT)
        assertEquals(150.0, joined.expectedTravelSeconds, 0.001)
        assertEquals(listOf(Maneuver.TURN_RIGHT, Maneuver.ARRIVAL), maneuvers(joined))
        assertNull(joined.steps[0].road)
        assertEquals("Main Rd", joined.steps[1].road)

        val there = PlannedRoute(listOf(PlannedStep(listOf(at(0.0, 0.0), at(0.0, 500.0)), "Arrive")), 60.0)
        val back = PlannedRoute(listOf(PlannedStep(listOf(at(0.0, 500.0), at(0.0, 0.0)), "Arrive")), 60.0)
        assertEquals(Maneuver.U_TURN_RIGHT, there.joined(back, DrivingSide.LEFT).steps.first().maneuver)
        assertEquals(Maneuver.U_TURN_LEFT, there.joined(back, DrivingSide.RIGHT).steps.first().maneuver)
    }

    @Test
    fun routeLineJoinsRejoinsSkipsGapsAndDetectsRoundaboutRings() {
        val linePts = leg(0.0 to 0.0, 0.0 to 1_000.0) +
            leg(0.0 to 1_000.0, 1_000.0 to 1_000.0).drop(1) +
            leg(1_000.0 to 1_000.0, 1_000.0 to 2_000.0).drop(1)
        val line = RouteLine.of(linePts)!!

        assertEquals(listOf(Maneuver.TURN_RIGHT, Maneuver.TURN_LEFT, Maneuver.ARRIVAL), maneuvers(line.route(0.0, drivingSide = DrivingSide.LEFT)))
        assertEquals(listOf(Maneuver.TURN_LEFT, Maneuver.ARRIVAL), maneuvers(line.route(1_500.0, drivingSide = DrivingSide.LEFT)))

        assertEquals(RouteLine.Join.OnLine(0.0), line.join(at(20.0, -50.0), null))
        val onLine = line.join(at(10.0, 600.0), null) as RouteLine.Join.OnLine
        assertTrue(abs(onLine.along - 600.0) < 2.0)
        assertEquals(RouteLine.Join.Reach(line.points[0], 0.0), line.join(at(5_000.0, 0.0), null))
        val rejoin = line.join(at(300.0, 600.0), 400.0) as RouteLine.Join.Reach
        assertTrue(abs(rejoin.along - 750.0) < 2.0)

        // Gap skips across missing segment without inventing turns.
        val g1 = leg(0.0 to 0.0, 0.0 to 1_000.0)
        val g2 = leg(2_000.0 to 1_000.0, 2_000.0 to 2_000.0)
        val broken = RouteLine.of(g1 + g2, gaps = listOf(g1.size))!!
        val across = broken.join(at(700.0, 1_000.0), 1_000.0) as RouteLine.Join.Reach
        assertTrue(across.coordinate.distanceTo(at(2_000.0, 1_000.0)) < 2.0)
        assertEquals(listOf(Maneuver.ARRIVAL), maneuvers(broken.route(0.0, drivingSide = DrivingSide.LEFT)))

        // Roundabout ring recognized as a single maneuver.
        val ring = (0..12).map { i ->
            val a = i / 12.0 * PI
            at(-30.0 * sin(a), 530.0 - 30.0 * cos(a))
        }
        val rbRoad = RouteLine.of(leg(0.0 to 0.0, 0.0 to 500.0) + ring.drop(1) + leg(0.0 to 560.0, 0.0 to 1_000.0).drop(1))!!
        assertEquals(listOf(Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ARRIVAL), maneuvers(rbRoad.route(0.0, drivingSide = DrivingSide.LEFT)))
        assertNotNull(RouteLine.of(rbRoad.route(0.0, drivingSide = DrivingSide.LEFT)))
    }
}
