package com.clusternav.android.history

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.ui.history.HistoryScreen
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideHistoryEntry
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.session.RideId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class HistoryAndTracksTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun trackStoreBreaksSegmentsAfterFiveSecondsCheckpointsAtTwentySecondsAndClosesAbandonedDrafts() {
        val dir = Files.createTempDirectory("tracks-").toFile()
        val store = RideTrackStore(dir)
        val rideId = RideId()
        store.begin(rideId, startedAtMs = 1_000L, consentEpoch = "c1", about = RideAbout(title = "Hilltop", isFree = false, inGroup = true))

        store.add(rideId, TrackPoint(28.6000, 77.2000, timestampMs = 1_000L, speedMps = 10.0, altitudeMetres = 220.0), nowMs = 1_000L)
        store.add(rideId, TrackPoint(28.6005, 77.2000, timestampMs = 4_000L, speedMps = 12.0, altitudeMetres = 250.0), nowMs = 4_000L)
        // > 5 s gap forces newSegment = true
        store.add(rideId, TrackPoint(28.6010, 77.2000, timestampMs = 12_000L, speedMps = 11.0, altitudeMetres = 310.0), nowMs = 12_000L)
        store.add(rideId, TrackPoint(28.6012, 77.2000, timestampMs = 16_000L, speedMps = 12.0, altitudeMetres = 295.0), nowMs = 16_000L)
        // >= 20 s since start triggers periodic checkpoint to disk (still <= 5 s gap)
        store.add(rideId, TrackPoint(28.6015, 77.2000, timestampMs = 21_000L, speedMps = 14.0, altitudeMetres = 280.0), nowMs = 21_000L)

        // Simulate crash -> fresh RideTrackStore sees endedAtMs == null and closes abandoned draft as incomplete
        val reopened = RideTrackStore(dir)
        reopened.closeAbandonedDrafts()
        val meta = reopened.tracks.value.firstOrNull { it.rideId == rideId }
        assertNotNull(meta)
        assertFalse(meta!!.complete)
        assertNotNull(meta.endedAtMs)
        assertEquals(2, meta.segmentCount)
        assertEquals(310.0, meta.highestMetres!!, 0.5)

        val loaded = reopened.load(rideId)!!
        assertEquals(2, loaded.segments.size)
        assertTrue(loaded.points[2].newSegment)
        assertEquals(listOf(2), loaded.gapIndices)

        // Forgetting destination names scrubs track metadata too
        reopened.forgetDestinationNames()
        assertNull(reopened.tracks.value.first { it.rideId == rideId }.about?.title)
    }

    @Test
    fun historyStoreAccumulatesDuringRideFlushesDraftsExportsJsonAndTracksOutcomes() {
        val dir = Files.createTempDirectory("history-").toFile()
        val store = RideHistoryStore(dir)
        val rideId = RideId()
        val startMs = 1_700_000_000_000L
        store.begin(rideId, startedAtMs = startMs, nowMs = startMs, consentEpoch = "c1", title = "Lake", about = RideAbout(title = "Lake"))

        val t0 = MonotonicInstant(1.seconds)
        store.add(rideId, LocationFix(Coordinate.of(28.6000, 77.2000)!!, 5.0, t0, speed = 10.0), nowMs = startMs + 1_000L)
        store.add(rideId, LocationFix(Coordinate.of(28.6020, 77.2000)!!, 5.0, t0 + 20.seconds, speed = 10.0), nowMs = startMs + 21_000L)
        // 65 s elapsed triggers draft flush
        store.add(rideId, LocationFix(Coordinate.of(28.6060, 77.2000)!!, 5.0, t0 + 65.seconds, speed = 10.0), nowMs = startMs + 65_000L)

        // Finish as ENDED_BY_RIDER -> kept with exact accumulator distance & outcome
        store.finish(rideId, RideSummary.Outcome.ENDED_BY_RIDER, nowMs = startMs + 65_000L)
        val saved = store.rides.value.first { it.id == rideId }
        assertEquals(RideSummary.Outcome.ENDED_BY_RIDER, saved.outcome)
        assertTrue(saved.estimatedMetres > 500.0)
        assertTrue(saved.activeSeconds >= 60.0)

        // Export JSON contains ride summary
        val exported = store.exportJson()
        assertTrue(exported.contains("Lake"))
        assertTrue(exported.contains("ENDED_BY_RIDER"))

        // Track-only merge & filters
        val trackOnlyId = RideId()
        val trackOnly = RideTrack(
            rideId = trackOnlyId,
            points = listOf(
                TrackPoint(28.60, 77.20, startMs + 100_000L, altitudeMetres = 200.0),
                TrackPoint(28.61, 77.20, startMs + 160_000L, altitudeMetres = 260.0)
            ),
            startedAtMs = startMs + 100_000L,
            endedAtMs = startMs + 160_000L,
            complete = true,
            about = RideAbout(isFree = true, inGroup = true)
        )
        val trackStore = RideTrackStore(dir)
        trackStore.save(trackOnly)
        val merged = RideHistoryEntry.merged(store.rides.value, trackStore.tracks.value)
        assertEquals(2, merged.size)
        assertEquals(1, merged.count { it.matches(RideHistoryEntry.Filter.ROUTES) })
        assertEquals(1, merged.count { it.matches(RideHistoryEntry.Filter.FREE) })
        assertEquals(1, merged.count { it.matches(RideHistoryEntry.Filter.GROUP) })
    }

    @Test
    fun historyScreenShowsTrackOnlyRideFiltersHighestPointSeparateDeletesAndSettings() {
        val dir = Files.createTempDirectory("history-ui-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val settings = RideSettingsStore(app)
        val historyStore = RideHistoryStore(dir)
        val trackStore = RideTrackStore(dir)
        val routes = RouteLibrary(dir)
        val nowMs = 1_700_000_000_000L
        val trackOnlyId = RideId()
        trackStore.save(
            RideTrack(
                rideId = trackOnlyId,
                points = listOf(
                    TrackPoint(28.6000, 77.2000, nowMs, speedMps = 8.0, altitudeMetres = 210.0),
                    TrackPoint(28.6200, 77.2000, nowMs + 120_000L, speedMps = 10.0, altitudeMetres = 420.0)
                ),
                startedAtMs = nowMs,
                endedAtMs = nowMs + 120_000L,
                complete = true,
                about = RideAbout(isFree = true)
            )
        )

        composeRule.setContent {
            HistoryScreen(
                historyStore = historyStore,
                trackStore = trackStore,
                routeLibrary = routes,
                settingsStore = settings
            )
        }

        // Filter chips present and track-only ride appears
        composeRule.onNodeWithText("Routes").assertIsDisplayed()
        composeRule.onNodeWithText("Group").assertIsDisplayed()
        composeRule.onNodeWithText("Free").assertIsDisplayed()
        composeRule.onNodeWithText("Free ride").assertIsDisplayed().performClick()

        // Detail shows Highest point and separate Delete GPS track action
        composeRule.onNodeWithText("Highest").assertIsDisplayed()
        composeRule.onNodeWithText("420 m").assertIsDisplayed()
        composeRule.onNodeWithText("Delete GPS track").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // History settings sheet opens
        composeRule.onNodeWithContentDescription("History settings").performClick()
        composeRule.onNodeWithText("Record ride history").assertIsDisplayed()
        composeRule.onNodeWithText("Record GPS tracks").assertIsDisplayed()
    }

    @Test
    fun deletingTrackAndSummaryInsideOpenRecapUpdatesAndClosesRecapImmediately() {
        val dir = Files.createTempDirectory("history-del-").toFile()
        val historyStore = RideHistoryStore(dir)
        val trackStore = RideTrackStore(dir)
        val routes = RouteLibrary(dir)
        val nowMs = 1_700_000_000_000L
        val id = RideId()
        historyStore.begin(id, startedAtMs = nowMs, nowMs = nowMs, title = "Morning Ride", about = RideAbout(title = "Morning Ride"))
        historyStore.finish(id, RideSummary.Outcome.COMPLETED, nowMs + 120_000L)
        trackStore.save(
            RideTrack(
                rideId = id,
                points = listOf(
                    TrackPoint(28.6000, 77.2000, nowMs, speedMps = 8.0, altitudeMetres = 210.0),
                    TrackPoint(28.6200, 77.2000, nowMs + 120_000L, speedMps = 10.0, altitudeMetres = 310.0)
                ),
                startedAtMs = nowMs,
                endedAtMs = nowMs + 120_000L,
                complete = true,
                about = RideAbout(title = "Morning Ride")
            )
        )

        composeRule.setContent {
            HistoryScreen(
                historyStore = historyStore,
                trackStore = trackStore,
                routeLibrary = routes
            )
        }

        composeRule.onNodeWithText("Morning Ride").performClick()
        composeRule.onNodeWithText("Export GPX").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Delete GPS track").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Track-only UI must vanish immediately while summary recap stays open.
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("Export GPX")).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("Route shape")).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Delete ride summary").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Deleting the last remaining summary closes the recap back to the History list.
        composeRule.onNodeWithText("History").assertIsDisplayed()
        composeRule.onNodeWithText("No recorded rides yet. Turn on ride summaries or GPS recording in History settings.").assertIsDisplayed()
    }
}
