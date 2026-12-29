package com.clusternav.core.history

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.input.HandlebarBindings
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.input.HandlebarRecognizer
import com.clusternav.core.input.RiderAction
import com.clusternav.core.session.RideId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HandlebarAndHistoryTests {
    @Test
    fun recognizesShortLongAndRepeatPressesAndPersistsBindings() {
        val clock = ManualClock()
        val rec = HandlebarRecognizer(clock)
        assertTrue(rec.handle(HandlebarEvent(HandlebarButton.select, HandlebarEvent.Kind.Down)).isEmpty())
        clock.advanceMillis(200)
        val shortUp = rec.handle(HandlebarEvent(HandlebarButton.select, HandlebarEvent.Kind.Up))
        assertEquals(1, shortUp.size)
        assertEquals(HandlebarPress.SHORT, shortUp[0].press)
        assertFalse(shortUp[0].isRepeat)

        clock.advanceMillis(100)
        rec.handle(HandlebarEvent(HandlebarButton.select, HandlebarEvent.Kind.Down))
        clock.advanceMillis(650)
        val longPoll = rec.poll()
        assertEquals(1, longPoll.size)
        assertEquals(HandlebarPress.LONG, longPoll[0].press)
        assertTrue(rec.handle(HandlebarEvent(HandlebarButton.select, HandlebarEvent.Kind.Up)).isEmpty())

        val bindings = HandlebarBindings()
        assertEquals(RiderAction.REPEAT_INSTRUCTION, bindings.action(HandlebarButton.select, HandlebarPress.SHORT))
        assertEquals(RiderAction.ROAD_BLOCKED, bindings.action(HandlebarButton.select, HandlebarPress.LONG))
        val updated = bindings.setting(null, HandlebarButton.select, HandlebarPress.SHORT)
        assertNull(updated.action(HandlebarButton.select, HandlebarPress.SHORT))
        assertEquals(12, RiderAction.entries.size)
    }

    @Test
    fun accumulatesDistanceFiltersSpikesAndPrunesHistory() {
        val clock = ManualClock()
        val acc = RideAccumulator()
        val p0 = Coordinate.of(28.600, 77.200)!!
        val p1 = p0.moved(200.0, 0.0)!!
        val spike = p0.moved(5_000.0, 90.0)!!
        val p2 = p1.moved(200.0, 0.0)!!

        acc.add(LocationFix(p0, 5.0, clock.now))
        clock.advanceSeconds(10)
        acc.add(LocationFix(p1, 5.0, clock.now))
        val d01 = p0.distanceTo(p1)
        assertEquals(d01, acc.estimatedMetres, 1.0)
        clock.advanceSeconds(1)
        acc.add(LocationFix(spike, 5.0, clock.now))
        assertEquals(d01, acc.estimatedMetres, 1.0)
        clock.advanceSeconds(9)
        acc.add(LocationFix(p2, 5.0, clock.now))
        assertEquals(d01 + p1.distanceTo(p2), acc.estimatedMetres, 1.0)

        val now = 1_767_000_000_000L
        val old = RideSummary(RideId("old"), "Old", now - RideHistoryPolicy.MAX_AGE_MS - 1, now - RideHistoryPolicy.MAX_AGE_MS - 1, 120.0, 1_000.0, RideSummary.Outcome.COMPLETED, 1, "e1")
        val fresh = RideSummary(RideId("new"), "New", now - 10_000L, now - 5_000L, 200.0, 2_500.0, RideSummary.Outcome.COMPLETED, 2, "e1")
        val pruned = RideHistoryPolicy.pruned(listOf(old, fresh), now)
        assertEquals(listOf(RideId("new")), pruned.map { it.id })
        assertEquals(2_500.0, HistoryMetrics.compute(pruned).totalMetres, 0.01)
    }
}
