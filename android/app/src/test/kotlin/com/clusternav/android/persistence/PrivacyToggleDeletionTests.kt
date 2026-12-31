package com.clusternav.android.persistence

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideSummary
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacyToggleDeletionTests {

    @Test
    fun disablingRecoveryDeletesJournalHeldRoutesAndOffer() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        container.setRecoveryEnabled(true)

        val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Secret Dest", provenance = DestinationProvenance.MANUAL)
        val rideCtx = RideContext.of(itinerary = Itinerary(final = dest))!!
        container.recoveryStore.recordCommitted(rideCtx, clock.wallNowMs, clock.wallNowMs)
        container.heldRoutes.hold(SavedRoute(name = "Held", points = listOf(dest.coordinate), distanceMetres = 500.0, createdAtMs = clock.wallNowMs))
        container.ownNavigation.refreshRecoveryOffer()

        val recFile = File(ctx.noBackupFilesDir, "recovery-journal.json")
        val heldFile = File(ctx.noBackupFilesDir, "held-routes.json")
        assertTrue(recFile.exists())
        assertTrue(heldFile.exists())
        assertTrue(container.ownNavigation.ui.value.recoveryOffer != null)

        container.setRecoveryEnabled(false)

        assertFalse("recovery-journal.json must be deleted", recFile.exists())
        assertFalse("held-routes.json must be deleted", heldFile.exists())
        assertNull(container.recoveryStore.pendingOffer(clock.wallNowMs))
        assertNull(container.ownNavigation.ui.value.recoveryOffer)
        assertTrue(container.heldRoutes.items.value.isEmpty())
    }

    @Test
    fun disablingRememberDestinationsClearsRecentsAndScrubsHistoryAndArchiveTitlesOnDisk() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        container.setRememberDestinations(true)

        val place = Coordinate.of(28.6200, 77.2100)!!
        container.savedPlacesStore.recordRecent("Secret Office", place, enabled = true)
        val activeId = RideId()
        val archivedId = RideId()
        container.historyStore.record(
            RideSummary(
                id = activeId,
                title = "Secret Office",
                startedAtMs = clock.wallNowMs - 120_000L,
                lastObservedAtMs = clock.wallNowMs,
                activeSeconds = 120.0,
                estimatedMetres = 2_000.0,
                outcome = RideSummary.Outcome.COMPLETED,
                revision = 1,
                consentEpoch = "local",
                about = RideAbout(title = "Secret Office", isFree = false, inGroup = false)
            ),
            nowMs = clock.wallNowMs
        )
        container.historyStore.record(
            RideSummary(
                id = archivedId,
                title = "Secret Office",
                startedAtMs = clock.wallNowMs - 240_000L,
                lastObservedAtMs = clock.wallNowMs - 120_000L,
                activeSeconds = 120.0,
                estimatedMetres = 2_000.0,
                outcome = RideSummary.Outcome.COMPLETED,
                revision = 1,
                consentEpoch = "local",
                about = RideAbout(title = "Secret Office", isFree = false, inGroup = false)
            ),
            nowMs = clock.wallNowMs
        )
        container.historyStore.archive(archivedId)

        container.setRememberDestinations(false)

        // Reload fresh stores from disk to verify persistence.
        val reloadedPlaces = SavedPlacesStore(ctx.filesDir)
        val reloadedHistory = RideHistoryStore(ctx.noBackupFilesDir)
        assertTrue(reloadedPlaces.places.value.recents.isEmpty())
        assertTrue(reloadedHistory.rides.value.none { it.title.contains("Secret Office") || it.about?.title != null })
        assertTrue(reloadedHistory.archived.value.none { it.title.contains("Secret Office") || it.about?.title != null })
        assertEquals("Ride", reloadedHistory.rides.value.first { it.id == activeId }.title)
    }

    @Test
    fun clearRideWithRecoveryDisabledDoesNotWriteOrKeepRecoveryFinishedFile() {
        val dir = java.nio.file.Files.createTempDirectory("rec-off-").toFile()
        try {
            var enabled = false
            val store = RecoveryStore(dir, isEnabled = { enabled })
            val finishedFile = File(dir, "recovery-finished.json")
            val journalFile = File(dir, "recovery-journal.json")
            val rideId = RideId()

            store.clearRide(rideId, nowMs = 1_767_000_000_000L)
            assertFalse("recovery-finished.json must not be created when recovery is off", finishedFile.exists())
            assertFalse("recovery-journal.json must not be created when recovery is off", journalFile.exists())

            finishedFile.writeText("""[{"rideId":"${rideId.raw}","atMs":1767000000000}]""")
            journalFile.writeText("{}")
            store.clearRide(rideId, nowMs = 1_767_000_000_000L)
            assertFalse("stale recovery-finished.json must be deleted when recovery is off", finishedFile.exists())
            assertFalse("stale recovery-journal.json must be deleted when recovery is off", journalFile.exists())

            enabled = true
            val secondId = RideId()
            store.clearRide(secondId, nowMs = 1_767_000_000_000L)
            assertTrue("recovery-finished.json should be written while recovery is on", finishedFile.exists())

            enabled = false
            store.clearRide(secondId, nowMs = 1_767_000_000_000L)
            assertFalse("turning recovery off must delete recovery-finished.json and not recreate it", finishedFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
