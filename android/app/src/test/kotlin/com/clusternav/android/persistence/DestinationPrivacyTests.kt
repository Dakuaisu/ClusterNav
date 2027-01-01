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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun forgettingDestinationsDeletesUnrewritableCorruptAndActiveDraftTracksAndScrubsUnindexedFiles() {
        val dir = Files.createTempDirectory("track-forget-").toFile()
        try {
            val store = RideTrackStore(dir)
            val tracksDir = File(dir, "tracks")
            val coord = Coordinate.of(28.6100, 77.2100)!!
            val nowMs = 1_767_000_000_000L

            val unrewritableId = RideId()
            store.save(
                RideTrack(
                    rideId = unrewritableId,
                    points = listOf(TrackPoint(coord.latitude, coord.longitude, nowMs)),
                    startedAtMs = nowMs,
                    endedAtMs = nowMs + 60_000L,
                    complete = true,
                    about = RideAbout(title = "Secret Unrewritable", isFree = false, inGroup = false)
                )
            )
            val unrewritableFile = File(tracksDir, "${unrewritableId.raw}.json")
            assertTrue(unrewritableFile.exists())
            val blocker1 = File(tracksDir, "${unrewritableId.raw}.json.new")
            assertTrue(blocker1.mkdirs())
            File(blocker1, "keep").writeText("block")

            val unindexedId = RideId()
            val unindexedFile = File(tracksDir, "${unindexedId.raw}.json")
            unindexedFile.writeText(
                AtomicJsonStore.json.encodeToString(
                    RideTrack.serializer(),
                    RideTrack(
                        rideId = unindexedId,
                        points = listOf(TrackPoint(coord.latitude, coord.longitude, nowMs)),
                        startedAtMs = nowMs,
                        endedAtMs = nowMs + 60_000L,
                        complete = true,
                        about = RideAbout(title = "Secret Unindexed", isFree = false, inGroup = false)
                    )
                )
            )

            val corruptId = RideId()
            val corruptFile = File(tracksDir, "${corruptId.raw}.json")
            corruptFile.writeText("{not-valid-json")

            val activeId = RideId()
            store.begin(activeId, nowMs, about = RideAbout(title = "Secret Draft", isFree = false, inGroup = false))
            store.add(activeId, TrackPoint(coord.latitude, coord.longitude, nowMs), nowMs)
            store.checkpoint(activeId, nowMs)
            store.awaitPendingWrites()
            val activeFile = File(tracksDir, "${activeId.raw}.json")
            assertTrue(activeFile.exists())
            val blocker2 = File(tracksDir, "${activeId.raw}.json.new")
            assertTrue(blocker2.mkdirs())
            File(blocker2, "keep").writeText("block")

            store.forgetDestinationNames()

            assertFalse("Unrewritable track file must be deleted", unrewritableFile.exists())
            assertTrue(store.tracks.value.none { it.rideId == unrewritableId })
            assertNotNull(store.problem.value)
            assertTrue("Unindexed track file should remain scrubbed", unindexedFile.exists())
            assertFalse("Unindexed track name must be scrubbed", unindexedFile.readText().contains("Secret Unindexed"))
            assertFalse("Corrupt track file must be deleted", corruptFile.exists())
            assertFalse("Unrewritable active draft file must be deleted", activeFile.exists())
            assertNull("Active draft title in memory must be scrubbed", store.load(activeId)?.about?.title)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun forgettingDestinationsCleansReadableHistoryWhenOtherFileIsDamaged() {
        val dir1 = Files.createTempDirectory("hist-arch-dmg-").toFile()
        val dir2 = Files.createTempDirectory("hist-act-dmg-").toFile()
        try {
            val nowMs = 1_767_000_000_000L
            // Case 1: archive damaged, active readable -> active must still be scrubbed and saved.
            val seed1 = RideHistoryStore(dir1)
            val id1 = RideId()
            seed1.begin(id1, nowMs, nowMs, title = "Secret Active", about = RideAbout(title = "Secret Active", isFree = false, inGroup = false))
            seed1.finish(id1, RideSummary.Outcome.COMPLETED, nowMs + 60_000L)
            File(dir1, "ride-archive.json").writeText("{corrupt")

            val store1 = RideHistoryStore(dir1)
            assertTrue(store1.isBlocked)
            store1.forgetDestinationNames()
            val reloaded1 = AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(RideSummary.serializer()),
                File(dir1, "ride-history.json").readText()
            )
            assertFalse("Readable active history must be scrubbed on disk", File(dir1, "ride-history.json").readText().contains("Secret Active"))
            assertEquals("Ride", reloaded1.single().title)

            // Case 2: active damaged, archive readable -> archive must still be scrubbed and saved.
            val seed2 = RideHistoryStore(dir2)
            val id2 = RideId()
            seed2.begin(id2, nowMs, nowMs, title = "Secret Archive", about = RideAbout(title = "Secret Archive", isFree = false, inGroup = false))
            seed2.finish(id2, RideSummary.Outcome.COMPLETED, nowMs + 60_000L)
            seed2.archive(id2)
            File(dir2, "ride-history.json").writeText("{corrupt")

            val store2 = RideHistoryStore(dir2)
            assertTrue(store2.isBlocked)
            store2.forgetDestinationNames()
            val reloaded2 = AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(RideSummary.serializer()),
                File(dir2, "ride-archive.json").readText()
            )
            assertFalse("Readable archive history must be scrubbed on disk", File(dir2, "ride-archive.json").readText().contains("Secret Archive"))
            assertEquals("Ride", reloaded2.single().title)
        } finally {
            dir1.deleteRecursively()
            dir2.deleteRecursively()
        }
    }
}
