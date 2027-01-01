package com.clusternav.android.garage

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.garage.GarageBike
import com.clusternav.core.garage.ServiceItem
import com.clusternav.core.guidance.LocationFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GarageStoreAndRemindersTests {
    private class FakeScheduler : ReminderScheduler {
        val scheduled = mutableMapOf<String, ReminderRequest>()
        override fun hasPermission(): Boolean = true
        override fun schedule(request: ReminderRequest) { scheduled[request.id] = request }
        override fun cancel(ids: Collection<String>) { ids.forEach { scheduled.remove(it) } }
        override fun pending(): List<String> = scheduled.keys.toList()
        override fun scheduledFireAt(id: String): Long? = scheduled[id]?.fireAtMs
    }

    @Test
    fun checkpointsRecoverLinkedDashboardTakesPrecedenceAndForgetWorksWhileBlocked() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("gr-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val dir = java.nio.file.Files.createTempDirectory("gr").toFile()
        try {
            val store = GarageStore(dir, prefs)
            val nowMs = 1_700_000_000_000L
            val b1 = GarageBike("b1", "Bike 1", null, 1_000.0, nowMs, ServiceItem.defaults(1_000.0, nowMs))
            val b2 = GarageBike("b2", "Bike 2", "dash-1", 500.0, nowMs, ServiceItem.defaults(500.0, nowMs))
            assertTrue(store.addBike(b1))
            assertTrue(store.addBike(b2))
            assertEquals("b1", store.selectedBikeId.value)

            // Connected linked dashboard (dash-1) takes precedence over selected bike (b1).
            val f1 = LocationFix(Coordinate.of(28.6000, 77.2000)!!, 5.0, observedAt = MonotonicInstant(0.seconds))
            val f2 = LocationFix(Coordinate.of(28.6090, 77.2000)!!, 5.0, observedAt = MonotonicInstant(65.seconds))
            store.add(f1, nowMs, connectedBikeId = "dash-1")
            store.add(f2, nowMs + 65_000L, connectedBikeId = "dash-1")
            assertTrue((store.estimatedOdometer("b2") ?: 0.0) > 500.8)

            // Reopen recovers checkpoint onto b2 without double-counting.
            val reopened = GarageStore(dir, prefs)
            assertTrue(reopened.bikes.value.first { it.id == "b2" }.odometerKm > 500.8)
            assertEquals(1_000.0, reopened.bikes.value.first { it.id == "b1" }.odometerKm, 1e-6)

            // Corrupt garage file -> forgetDashboard queues unlink and clears on discard/reopen.
            File(dir, "garage.json").writeText("{bad")
            val blocked = GarageStore(dir, prefs)
            assertTrue(blocked.isBlocked.value)
            blocked.forgetDashboard("dash-1")
            assertTrue(prefs.getStringSet(GarageStore.PENDING_UNLINKS_KEY, emptySet())!!.contains("dash-1"))
            blocked.discardStored()
            assertFalse(blocked.isBlocked.value)
            assertTrue(prefs.getStringSet(GarageStore.PENDING_UNLINKS_KEY, emptySet()).isNullOrEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remindersScheduleOnlyGarageIdsAndNeverCancelVaultIds() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("gm-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val dir = java.nio.file.Files.createTempDirectory("gm").toFile()
        try {
            val store = GarageStore(dir, prefs)
            val nowMs = 1_700_000_000_000L
            val bike = GarageBike("b1", "N250", null, 1_000.0, nowMs, ServiceItem.defaults(1_000.0, nowMs))
            store.addBike(bike)

            val scheduler = FakeScheduler()
            scheduler.schedule(ReminderRequest("vault.abc.expiry", "Insurance", "Expires today.", nowMs + 10_000L, true))
            val reminders = GarageReminders(store, scheduler, prefs)
            reminders.setEnabled(true, nowMs)
            assertTrue(scheduler.pending().contains("vault.abc.expiry"))
            assertTrue(scheduler.pending().any { it.startsWith("garage.b1.") })

            // Turning reminders off leaves vault.* intact.
            reminders.setEnabled(false, nowMs)
            assertTrue(scheduler.pending().contains("vault.abc.expiry"))
            assertTrue(scheduler.pending().none { it.startsWith("garage.") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun duePendingServiceReminderIsNotCancelledWhenAnotherBikeIsAdded() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("gm-due-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val dir = java.nio.file.Files.createTempDirectory("gm-due").toFile()
        try {
            val store = GarageStore(dir, prefs)
            val nowMs = 1_700_000_000_000L
            val serviceItem = ServiceItem(
                id = "oil",
                kind = ServiceItem.Kind.EngineOil,
                everyKm = null,
                everyDays = 10,
                lastDoneKm = 1_000.0,
                lastDoneAtMs = nowMs
            )
            val b1 = GarageBike("b1", "N250", null, 1_000.0, nowMs, listOf(serviceItem))
            store.addBike(b1)

            val scheduler = FakeScheduler()
            val reminders = GarageReminders(store, scheduler, prefs)
            reminders.setEnabled(true, nowMs)
            val id = GarageReminders.identifier("b1", "oil")
            val dueAt = scheduler.scheduled[id]!!.fireAtMs
            assertTrue(scheduler.pending().contains(id))

            // Time passes past dueAt before WorkManager delivers the notification; adding a bike refreshes dates.
            val b2 = GarageBike("b2", "Duke", null, 500.0, dueAt + 300_000L, emptyList())
            store.addBike(b2)
            reminders.refreshDates(dueAt + 300_000L)
            assertTrue("Due pending service reminder must not be cancelled on refresh", scheduler.pending().contains(id))

            // Completing/changing the service date cancels the old due reminder.
            store.completeService("oil", "b1", dueAt + 300_000L)
            reminders.refreshDates(dueAt + 300_000L)
            assertTrue(scheduler.scheduled[id]!!.fireAtMs > dueAt + 300_000L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
