package com.clusternav.android.persistence

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.session.RideId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DestinationPrivacyTests {

    @Test
    fun forgettingDestinationsScrubsRecentsActiveAndArchivedSummariesTracksAndOngoingRecording() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val container = AppContainer(app, clock)
        val coord = Coordinate.of(28.6100, 77.2100)!!

        container.savedPlacesStore.recordRecent("Secret Cafe", coord, enabled = true)
        val pastId = RideId()
        container.historyStore.begin(
            id = pastId,
            startedAtMs = clock.wallNowMs,
            nowMs = clock.wallNowMs,
            title = "Secret Home",
            about = RideAbout(title = "Secret Home", isFree = false, inGroup = false)
        )
        container.historyStore.finish(pastId, RideSummary.Outcome.COMPLETED, clock.wallNowMs + 60_000L)
        container.historyStore.archive(pastId)

        container.trackStore.save(
            RideTrack(
                rideId = pastId,
                points = listOf(TrackPoint(coord.latitude, coord.longitude, clock.wallNowMs)),
                startedAtMs = clock.wallNowMs,
                endedAtMs = clock.wallNowMs + 60_000L,
                complete = true,
                about = RideAbout(title = "Secret Home", isFree = false, inGroup = false)
            )
        )

        val activeId = RideId()
        container.historyStore.begin(
            id = activeId,
            startedAtMs = clock.wallNowMs,
            nowMs = clock.wallNowMs,
            title = "Live Secret Destination",
            about = RideAbout(title = "Live Secret Destination", isFree = false, inGroup = false)
        )

        container.setRememberDestinations(false)
        val finished = container.historyStore.finish(activeId, RideSummary.Outcome.COMPLETED, clock.wallNowMs + 90_000L)!!

        assertTrue("Recents must be cleared", container.savedPlacesStore.places.value.recents.isEmpty())
        assertEquals("Active ongoing recording title must be scrubbed", "Ride", finished.title)
        assertNull("Active ongoing recording about.title must be scrubbed", finished.about?.title)
        assertEquals("Archived summary title must be scrubbed", "Ride", container.historyStore.archived.value.first { it.id == pastId }.title)
        assertNull("Archived summary about.title must be scrubbed", container.historyStore.archived.value.first { it.id == pastId }.about?.title)
        assertNull("Track about.title must be scrubbed", container.trackStore.tracks.value.first { it.rideId == pastId }.about?.title)
    }

    @Test
    fun heldRoutesDoesNotWriteWhenRecoveryIsDisabled() {
        val dir = Files.createTempDirectory("held-off-").toFile()
        try {
            val held = HeldRoutes(dir, isEnabled = { false })
            val coord = Coordinate.of(28.60, 77.20)!!
            held.hold(SavedRoute(name = "Secret", points = listOf(coord), distanceMetres = 100.0))
            held.holdActive(RideId(), listOf(coord), emptyList(), 1_000L)
            assertTrue(held.items.value.isEmpty())
            assertTrue(!File(dir, "held-routes.json").exists())
            assertTrue(!File(dir, "held-active.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
