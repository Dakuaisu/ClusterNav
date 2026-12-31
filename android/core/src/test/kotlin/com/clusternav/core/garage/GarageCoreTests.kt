package com.clusternav.core.garage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GarageCoreTests {
    @Test
    fun defaultsAndStatusesFollowThresholds() {
        val now = 1_700_000_000_000L
        val items = ServiceItem.defaults(lastDoneKm = 1_000.0, lastDoneAtMs = now)
        assertEquals(6, items.size)
        val chain = items.first { it.kind == ServiceItem.Kind.ChainLube }
        assertEquals(ServiceItem.Status.FINE, chain.status(1_449.0, now))
        assertEquals(ServiceItem.Status.DUE_SOON, chain.status(1_450.0, now))
        assertEquals(ServiceItem.Status.OVERDUE, chain.status(1_501.0, now))

        val tyre = items.first { it.kind == ServiceItem.Kind.TyrePressure }
        assertEquals(ServiceItem.Status.FINE, tyre.status(1_000.0, now + 6L * ServiceItem.DAY_MS))
        assertEquals(ServiceItem.Status.DUE_SOON, tyre.status(1_000.0, now + 7L * ServiceItem.DAY_MS))
        assertEquals(ServiceItem.Status.OVERDUE, tyre.status(1_000.0, now + 15L * ServiceItem.DAY_MS))
    }

    @Test
    fun fuelMonotonicEditingRemovalAndWeightedAverage() {
        val t0 = 1_700_000_000_000L
        var bike = GarageBike(name = "N250", odometerKm = 1_000.0, odometerSetAtMs = t0)
        val e1 = FuelEntry("1", t0 + 1_000L, 1_000.0, 10.0, 1_000.0, isFull = true)
        val e2 = FuelEntry("2", t0 + 2_000L, 1_100.0, 3.0, 300.0, isFull = false)
        val e3 = FuelEntry("3", t0 + 3_000L, 1_300.0, 5.0, 500.0, isFull = true)

        bike = bike.addFuel(e1)!!.copy(odometerKm = e1.odometerKm, odometerSetAtMs = e1.dateMs)
        // Lower odometer rejected.
        assertNull(bike.addFuel(FuelEntry("bad", t0 + 1_500L, 999.0, 2.0, 200.0, true)))
        bike = bike.addFuel(e2)!!.copy(odometerKm = e2.odometerKm, odometerSetAtMs = e2.dateMs)
        bike = bike.addFuel(e3)!!.copy(odometerKm = e3.odometerKm, odometerSetAtMs = e3.dateMs)

        // Full-to-full tank sums partial + full fill.
        val avg = bike.recentFuelAverage
        assertNotNull(avg)
        assertEquals(300.0, avg!!.kilometres, 1e-6)
        assertEquals(8.0, avg.litres, 1e-6)
        assertEquals(37.5, avg.kilometresPerLitre, 1e-6)
        assertEquals(800.0 / 300.0, avg.costPerKilometre, 1e-6)

        // Editing latest entry carries odometer forward with delta.
        val edited = bike.updateFuel(e3.copy(odometerKm = 1_320.0, dateMs = t0 + 4_000L))!!
        assertEquals(1_320.0, edited.odometerKm, 1e-6)
        assertEquals(t0 + 4_000L, edited.odometerSetAtMs)

        // Removing fuel leaves odometer untouched.
        val removed = edited.removeFuel("3")!!
        assertEquals(1_320.0, removed.odometerKm, 1e-6)
    }
}
