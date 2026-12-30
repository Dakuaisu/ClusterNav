package com.clusternav.core.routing

import com.clusternav.core.domain.ManualClock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.TimeZone

class RouteRequestGateTests {
    private val ist: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    private fun clock(iso: String) = ManualClock(initialWallMs = Instant.parse(iso).toEpochMilli())

    private fun gate(
        policy: RouteRequestPolicy,
        clock: ManualClock,
        store: InMemoryUsageCounterStore = InMemoryUsageCounterStore()
    ) = RouteRequestGate(policy, store, clock, ist)

    @Test
    fun disabledProviderNeverAuthorizes() {
        val store = InMemoryUsageCounterStore()
        val g = gate(RouteRequestPolicy.Disabled("GATE-1 open"), clock("2026-11-11T04:00:00Z"), store)
        assertEquals(
            RouteAuthorization.Denied(RouteRequestDenial.ProviderDisabled("GATE-1 open")),
            g.authorize(1)
        )
        assertNull(store.saved)
    }

    @Test
    fun countsBeforeDispatchAndCoalescesRepeatedStarts() {
        val c = clock("2026-11-11T04:00:00Z")
        val store = InMemoryUsageCounterStore()
        val g = gate(RouteRequestPolicy.Metered(), c, store)
        val ticket = (g.authorize(1) as RouteAuthorization.Authorized).ticket
        assertEquals(1, store.saved?.dayCount)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.RequestInFlight), g.authorize(1))
        g.finish(RouteTicket(destinationCount = 1)) // wrong ticket ignored
        assertNotNull(g.inFlight)
        g.finish(ticket)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.TooSoon), g.authorize(1))
        c.advanceSeconds(2)
        assertTrue(g.authorize(3) is RouteAuthorization.Authorized)
        assertEquals(4, g.usage.dayCount)
        assertEquals(4, g.usage.monthCount)
    }

    @Test
    fun failedRequestsAreNotRefundedOrRetried() {
        val c = clock("2026-11-11T04:00:00Z")
        val g = gate(RouteRequestPolicy.Metered(), c)
        val ticket = (g.authorize(1) as RouteAuthorization.Authorized).ticket
        g.finish(ticket)
        assertEquals(1, g.usage.dayCount)
        assertNull(g.inFlight)
    }

    @Test
    fun dailyAndMonthlyLimitsRejectBeforeDispatch() {
        val c = clock("2026-11-11T04:00:00Z")
        val store = InMemoryUsageCounterStore(UsageCounters("2026-11-11", 19, "2026-11", 100))
        val g = gate(RouteRequestPolicy.Metered(), c, store)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.DailyLimitReached(20)), g.authorize(2))
        val ticket = (g.authorize(1) as RouteAuthorization.Authorized).ticket
        g.finish(ticket)
        c.advanceSeconds(3)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.DailyLimitReached(20)), g.authorize(1))

        val monthStore = InMemoryUsageCounterStore(UsageCounters("2026-11-11", 0, "2026-11", 600))
        val g2 = gate(RouteRequestPolicy.Metered(), c, monthStore)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.MonthlyLimitReached(600)), g2.authorize(1))
    }

    @Test
    fun dayAndMonthRollOverInConfiguredTimeZone() {
        // 2026-11-30 23:59 IST
        val c = clock("2026-11-30T18:29:00Z")
        val store = InMemoryUsageCounterStore(UsageCounters("2026-11-30", 20, "2026-11", 600))
        val g = gate(RouteRequestPolicy.Metered(), c, store)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.DailyLimitReached(20)), g.authorize(1))
        c.advanceSeconds(60)
        val ticket = (g.authorize(1) as RouteAuthorization.Authorized).ticket
        g.finish(ticket)
        assertEquals(UsageCounters("2026-12-01", 1, "2026-12", 1), store.saved)
        val usage = g.usage
        assertEquals(Instant.parse("2026-12-01T18:30:00Z").toEpochMilli(), usage.dayResetsAtMs)
        assertEquals(Instant.parse("2026-12-31T18:30:00Z").toEpochMilli(), usage.monthResetsAtMs)
    }

    @Test
    fun unmeteredFallbackStillSerialisesButDoesNotCount() {
        val store = InMemoryUsageCounterStore()
        val g = gate(RouteRequestPolicy.Unmetered, clock("2026-11-11T04:00:00Z"), store)
        assertTrue(g.authorize(1) is RouteAuthorization.Authorized)
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.RequestInFlight), g.authorize(1))
        assertNull(store.saved)
        assertNull(g.usage.limits)
    }

    @Test
    fun strangeCountersDoNotEndTheApp() {
        for (count in listOf(Int.MIN_VALUE, -5, Int.MAX_VALUE)) {
            val store = InMemoryUsageCounterStore(UsageCounters("2026-07-10", count, "2026-07", count))
            val c = clock("2026-07-10T10:00:00Z")
            val g = gate(RouteRequestPolicy.Metered(RouteRequestLimits(20, 600)), c, store)
            val first = g.authorize(1)
            assertTrue(first is RouteAuthorization.Authorized || count == Int.MAX_VALUE)
            if (first is RouteAuthorization.Authorized) g.finish(first.ticket)
            c.advanceSeconds(3)
            assertTrue(g.authorize(Int.MAX_VALUE) is RouteAuthorization.Denied)
        }
    }

    @Test
    fun rejectsEmptyRequests() {
        val g = gate(RouteRequestPolicy.Metered(), clock("2026-11-11T04:00:00Z"))
        assertEquals(RouteAuthorization.Denied(RouteRequestDenial.InvalidDestinationCount), g.authorize(0))
    }
}
