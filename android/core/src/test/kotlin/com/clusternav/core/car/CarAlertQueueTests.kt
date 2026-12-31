package com.clusternav.core.car

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarAlertQueueTests {
    @Test
    fun urgentPreemptsNonUrgentInFifoOrder() {
        val queue = CarAlertQueue()
        queue.enqueue(urgent = false) { "weather" }
        queue.enqueue(urgent = true) { "bend1" }
        queue.enqueue(urgent = true) { "bend2" }
        queue.enqueue(urgent = false) { "traffic" }

        assertEquals(CarResolvedAlert("bend1", urgent = true), queue.next())
        assertEquals(CarResolvedAlert("bend2", urgent = true), queue.next())
        assertEquals(CarResolvedAlert("weather", urgent = false), queue.next())
        assertEquals(CarResolvedAlert("traffic", urgent = false), queue.next())
        assertNull(queue.next())
    }

    @Test
    fun endGuidancePreservesGroupSosAtIndexZero() {
        val queue = CarAlertQueue()
        var sosAlive = true
        queue.enqueue(urgent = false) { "weather" }
        queue.enqueueGroupSOS { if (sosAlive) "Alex needs help" else null }
        assertEquals(CarResolvedAlert("Alex needs help", urgent = true, isGroupSOS = true), queue.next())

        queue.enqueue(urgent = true) { "bend" }
        queue.endGuidance()

        assertEquals(CarResolvedAlert("Alex needs help", urgent = true, isGroupSOS = true), queue.next())
        assertNull(queue.next())

        sosAlive = false
        queue.enqueueGroupSOS { if (sosAlive) "Alex needs help" else null }
        assertNull(queue.next())
    }

    @Test
    fun revalidateDropsStalePendingAndReportsStaleCurrent() {
        val queue = CarAlertQueue()
        var currentValid = true
        var pendingValid = true
        queue.enqueue(urgent = true) { if (currentValid) "bend" else null }
        queue.enqueue(urgent = false) { if (pendingValid) "weather" else null }

        assertEquals(CarResolvedAlert("bend", urgent = true), queue.next())
        pendingValid = false
        assertFalse(queue.revalidate())

        currentValid = false
        assertTrue(queue.revalidate())
        assertNull(queue.next())
    }
}
