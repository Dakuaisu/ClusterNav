package com.clusternav.android.navigation

import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.LoopDirection
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RouteOption
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.routing.RouteRequestFailure
import com.clusternav.core.routing.RouteResult
import com.clusternav.core.routing.RouteSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LoopCoordinatorTests {
    @get:Rule
    val temp = TemporaryFolder()

    private fun legCandidate(q: DirectionsQuery): PlannedCandidate = PlannedCandidate(
        route = PlannedRoute(listOf(PlannedStep(listOf(q.origin, q.destination), "Go")), 300.0),
        line = listOf(q.origin, q.destination),
        option = RouteOption(0, "Leg", q.origin.distanceTo(q.destination), 300.0, false, false, 10.0, RouteSource.ON_DEVICE)
    )

    @Test
    fun continuesSearchingAfterInvalidRingAndClosesStartAndEndExactly() = runTest {
        val coord = LoopCoordinator(this, legDelayMs = 0L)
        val start = Coordinate.of(28.6139, 77.2090)!!
        var legCalls = 0
        coord.start(
            from = start,
            distanceMetres = 20_000.0,
            direction = LoopDirection.NORTH,
            preferences = RoutePreferences(),
            routeLeg = { q, cb ->
                legCalls += 1
                // Fail ring 0 leg 1; remaining rings succeed.
                if (legCalls == 1) {
                    cb(RouteResult.Failure(RouteRequestFailure.NoRoute))
                } else {
                    cb(RouteResult.Success(listOf(legCandidate(q))))
                }
            },
            eligible = { true }
        )
        advanceUntilIdle()
        assertTrue(coord.ui.value.candidates.isNotEmpty())
        assertNull(coord.ui.value.message)
        coord.ui.value.candidates.forEach { c ->
            assertEquals(c.points.first(), c.points.last())
        }
    }

    @Test
    fun routeLibraryReplacesSingleUnkeptGeneratedLoopAndKeepRetainsIt() {
        val lib = RouteLibrary(temp.newFolder("routes"))
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.61, 77.20)!!
        val c = Coordinate.of(28.61, 77.21)!!
        val g1 = GPXFile.generated(listOf(a, b, c, a), name = "Loop 1", seconds = 600.0)
        val g2 = GPXFile.generated(listOf(a, b, c, a), name = "Loop 2", seconds = 600.0)

        val (id1, err1) = lib.addGenerated(g1, keep = false, nowMs = 1_000L)
        assertNull(err1)
        assertEquals(1, lib.routes.value.size)
        assertEquals(true, lib.routes.value.first().generated)

        val (id2, err2) = lib.addGenerated(g2, keep = false, nowMs = 2_000L)
        assertNull(err2)
        assertEquals(1, lib.routes.value.size)
        assertEquals(id2, lib.routes.value.first().id)
        assertTrue(id1 != id2)

        assertTrue(lib.keepGenerated(id2!!))
        assertNull(lib.routes.value.first().generated)
        val (_, err3) = lib.addGenerated(g1, keep = false, nowMs = 3_000L)
        assertNull(err3)
        assertEquals(2, lib.routes.value.size)
    }
}
