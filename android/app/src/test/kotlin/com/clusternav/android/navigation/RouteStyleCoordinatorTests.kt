package com.clusternav.android.navigation

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RouteOption
import com.clusternav.core.routing.RouteSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteStyleCoordinatorTests {
    private fun candidate(id: Int, twistiness: Double, seconds: Double): PlannedCandidate {
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.65, 77.25)!!
        return PlannedCandidate(
            route = PlannedRoute(listOf(PlannedStep(listOf(a, b), "Go")), seconds),
            line = listOf(a, b),
            option = RouteOption(id, "R$id", 5_000.0, seconds, false, false, twistiness, RouteSource.ON_DEVICE)
        )
    }

    @Test
    fun findsClearlyTwistierRouteWithinTimeLimitAndReportsNothingOnTimeout() = runTest {
        val coord = RouteStyleCoordinator(this)
        val fast = listOf(candidate(0, twistiness = 20.0, seconds = 100.0))
        var result: PlannedCandidate? = null
        var callback: ((List<PlannedCandidate>?) -> Unit)? = null
        coord.search(fast, runQuery = { callback = it }, onComplete = { result = it })
        assertEquals(TwistySearchState.SEARCHING, coord.state.value)

        callback?.invoke(listOf(candidate(1, twistiness = 180.0, seconds = 150.0)))
        assertNotNull(result)
        assertEquals(1, result!!.option.id)
        assertEquals(TwistySearchState.IDLE, coord.state.value)

        var cancelled = false
        var timedOutResult: PlannedCandidate? = candidate(9, 1.0, 1.0)
        coord.search(
            known = fast,
            runQuery = {},
            onCancel = { cancelled = true },
            onComplete = { timedOutResult = it }
        )
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue(cancelled)
        assertNull(timedOutResult)
        assertEquals(TwistySearchState.NOTHING, coord.state.value)
    }

    @Test
    fun cancelIgnoresLateCallback() = runTest {
        val coord = RouteStyleCoordinator(this)
        var callback: ((List<PlannedCandidate>?) -> Unit)? = null
        var called = false
        coord.search(listOf(candidate(0, 10.0, 100.0)), runQuery = { callback = it }, onComplete = { called = true })
        coord.cancel()
        assertEquals(TwistySearchState.IDLE, coord.state.value)
        callback?.invoke(listOf(candidate(1, 200.0, 120.0)))
        assertEquals(false, called)
    }
}
