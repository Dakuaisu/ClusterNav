package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LoopPlannerTests {
    @Test
    fun ringsGenerateThreeClosedFivePointSquares() {
        val start = Coordinate.of(28.6139, 77.2090)!!
        val rings = LoopPlanner.rings(start, 60_000.0, LoopDirection.NORTH)
        assertEquals(3, rings.size)
        rings.forEach { ring ->
            assertEquals(5, ring.size)
            assertEquals(start, ring.first())
            assertEquals(start, ring.last())
        }
        assertTrue(LoopPlanner.rings(start, 0.0, LoopDirection.EAST).isEmpty())
    }

    @Test
    fun ratingPrefersTargetDistanceAndPenalisesRepeatedRoad() {
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.65, 77.20)!!
        val c = Coordinate.of(28.65, 77.25)!!
        val d = Coordinate.of(28.60, 77.25)!!
        val clean = PlannedRoute(listOf(PlannedStep(listOf(a, b, c, d, a), "Loop")), 1_800.0)
        val outAndBack = PlannedRoute(listOf(PlannedStep(listOf(a, b, a), "Back")), 1_800.0)
        val rClean = LoopPlanner.rating(clean, 20_000.0)!!
        val rBack = LoopPlanner.rating(outAndBack, 11_000.0)!!
        assertTrue(rBack.repeatedMetres > 0.0)
        assertEquals(0, LoopPlanner.ranked(listOf(clean, outAndBack), 20_000.0).first())
        assertTrue(rClean.value > rBack.value)
    }

    @Test
    fun generatedGpxDensifiesLongSegmentsSoReimportPassesSpacingCheck() {
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.62, 77.20)!!
        val c = Coordinate.of(28.62, 77.22)!!
        val file = GPXFile.generated(listOf(a, b, c, a), name = "Morning loop", seconds = 900.0)
        assertTrue(file.points.size > 10)
        val xml = GPXExport.route("Morning loop", file.points, file.gaps, file.waypoints)
        val reparsed = GPXFile.parse(xml.toByteArray())
        assertEquals("Morning loop", reparsed.name)
        assertTrue(reparsed.distanceMetres > 1_000.0)
    }
}
