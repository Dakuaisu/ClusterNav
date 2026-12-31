package com.clusternav.android.history

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
        store.awaitPendingWrites()

        // Simulate crash -> fresh RideTrackStore sees endedAtMs == null and closes abandoned draft as incomplete
        val reopened = RideTrackStore(dir)
        reopened.closeAbandonedDrafts()
        reopened.awaitPendingWrites()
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

        // Resuming a cut/incomplete track and finishing with complete=true must preserve complete=false
        reopened.resume(rideId)
        reopened.add(rideId, TrackPoint(28.6020, 77.2000, timestampMs = 30_000L, speedMps = 10.0), nowMs = 30_000L)
        reopened.finish(rideId, endedAtMs = 35_000L, complete = true)
        assertFalse("Resumed incomplete track must stay marked incomplete", reopened.load(rideId)!!.complete)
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
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Export GPX")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Export GPX").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Delete GPS track").performScrollTo().performClick()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.waitForIdle()

        // Track-only UI must vanish immediately while summary recap stays open.
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("Export GPX")).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("Route shape")).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Delete ride summary").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.waitForIdle()

        // Deleting the last remaining summary closes the recap back to the History list.
        composeRule.onNodeWithText("History").assertIsDisplayed()
        composeRule.onNodeWithText("No recorded rides yet. Turn on ride summaries or GPS recording in History settings.").assertIsDisplayed()
    }

    @Test
    fun shortDistanceRideOverOneMinuteCappedTrackArchiveDeleteAndTrimmedDistanceWorkCorrectly() {
        val dir = Files.createTempDirectory("hist-29-").toFile()
        val nowMs = 1_700_000_000_000L

        // 1. Track hitting MAX_POINTS_PER_TRACK finishes with complete == false
        val tracks = RideTrackStore(dir)
        val capId = RideId()
        tracks.begin(capId, startedAtMs = nowMs)
        repeat(RideTrack.MAX_POINTS_PER_TRACK + 1) { i ->
            tracks.add(
                capId,
                TrackPoint(28.6000 + i * 0.00001, 77.2000, timestampMs = nowMs + i * 1_000L),
                nowMs = nowMs + i * 1_000L
            )
        }
        tracks.finish(capId, endedAtMs = nowMs + 30_000_000L, complete = true)
        assertFalse("Track cut at MAX_POINTS_PER_TRACK must NOT be marked complete", tracks.load(capId)!!.complete)

        // 2. Deleting an archived ride decrements archiveTotals
        val history = RideHistoryStore(dir)
        val archId = RideId()
        history.begin(archId, startedAtMs = nowMs, nowMs = nowMs, title = "Old Ride")
        val f0 = MonotonicInstant(1.seconds)
        history.add(archId, LocationFix(Coordinate.of(28.6000, 77.2000)!!, 5.0, f0, speed = 10.0), nowMs)
        history.add(archId, LocationFix(Coordinate.of(28.6100, 77.2000)!!, 5.0, f0 + 90.seconds, speed = 10.0), nowMs + 90_000L)
        history.finish(archId, RideSummary.Outcome.COMPLETED, nowMs + 90_000L)
        history.archive(archId)
        assertEquals(1, history.archiveTotals.value.rides)
        history.delete(archId)
        assertEquals("Deleting an archived ride must update archiveTotals.rides", 0, history.archiveTotals.value.rides)
        assertEquals(0.0, history.archiveTotals.value.metres, 0.01)

        // 3. Ride over 1 min and under 100 m still fires onRideCompleted
        val app = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = org.robolectric.Shadows.shadowOf(app.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        val clock = com.clusternav.core.domain.ManualClock(initialWallMs = nowMs)
        val scope = kotlinx.coroutines.test.TestScope(kotlinx.coroutines.test.StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = com.clusternav.android.navigation.FakeRawRouteEngine.sampleTiles(java.io.File(dir, "tiles"))
        val router = com.clusternav.android.navigation.OnDeviceRouter(
            com.clusternav.android.navigation.FakeRoutingPackSource(tiles),
            com.clusternav.android.navigation.FakeRawRouteEngine(),
            scope
        )
        val location = com.clusternav.android.location.AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = com.clusternav.core.session.SessionCoordinator(clock)
        val bike = com.clusternav.android.ble.ScriptedBikeTransport(clock, coord)
        val recovery = com.clusternav.android.persistence.RecoveryStore(java.io.File(dir, "rec")) { false }
        val voice = com.clusternav.android.voice.AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = com.clusternav.android.navigation.OwnNavigationController(
            app, clock, location, router,
            com.clusternav.android.packs.OfflinePackStore(java.io.File(dir, "packs"), null, scope = scope),
            coord, bike, settings, recovery, voice, scope
        )
        var completedCalled = false
        nav.onRideCompleted = { _, _, _ -> completedCalled = true }
        try {
            location.acquire(com.clusternav.android.location.LocationOwner.PLANNING)
            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            nav.planTo(com.clusternav.core.session.RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Nearby", provenance = com.clusternav.core.session.DestinationProvenance.MANUAL))
            val deadline = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                scope.testScheduler.runCurrent()
                Thread.sleep(20)
            }
            nav.startSelectedRoute()
            clock.advance(75.seconds)
            nav.endRide(userEnded = true)
            assertTrue("Ride > 60 s under 100 m must invoke onRideCompleted", completedCalled)
        } finally {
            nav.shutdown()
        }

        // 4. Route library full error surfaced in HistoryScreen when saving a ride as route
        val library = RouteLibrary(java.io.File(dir, "lib"))
        val p0 = Coordinate.of(28.6000, 77.2000)!!
        val p1 = Coordinate.of(28.6300, 77.2000)!!
        repeat(RouteLibrary.MAX_ROUTES) { i ->
            library.add(
                com.clusternav.android.persistence.SavedRoute(
                    name = "R$i",
                    points = listOf(p0, p1),
                    distanceMetres = 3_300.0,
                    createdAtMs = nowMs + i
                )
            )
        }
        val fullRideId = RideId()
        val pts = (0..40).map { i ->
            TrackPoint(28.6000 + i * 0.0010, 77.2000, nowMs + i * 3_000L, speedMps = 10.0)
        }
        tracks.save(RideTrack(fullRideId, pts, startedAtMs = nowMs, endedAtMs = nowMs + 120_000L, complete = true, about = RideAbout(title = "Full Check")))
        composeRule.setContent {
            HistoryScreen(historyStore = history, trackStore = tracks, routeLibrary = library)
        }
        composeRule.onNodeWithText("Full Check").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save as a route to ride again")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save as a route to ride again").performScrollTo().performClick()
        composeRule.onNodeWithText("Save the whole ride").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("You already have 30 saved routes. Remove one first.").performScrollTo().assertIsDisplayed()
        // 5. GPXExport.withoutEnds returns trimmed distanceMetres
        val fullCoords = pts.mapNotNull { it.coordinate }
        val trimmed = com.clusternav.core.routing.GPXExport.withoutEnds(fullCoords, emptyList(), emptyList(), java.util.UUID(1L, 2L))
        assertNotNull(trimmed)
        assertTrue("Trimmed distance (${trimmed!!.distanceMetres}) must be shorter than full (~4447 m)", trimmed.distanceMetres in 2_000.0..3_500.0)
        dir.deleteRecursively()
    }

    @Test
    fun simulationFlagLatchesAtRideStartAndResetsOnEveryPreviewExit() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        val dir = Files.createTempDirectory("sim-latch-").toFile()
        try {
            val clock = com.clusternav.core.domain.ManualClock(initialWallMs = 1_767_000_000_000L)
            val container = com.clusternav.android.AppContainer(ctx, clock)
            container.historyStore.clearAll()
            container.trackStore.clearAll()
            container.locationSource.setForeground(true)
            container.settingsStore.update {
                it.copy(
                    simulationMode = false,
                    recordRideHistory = true,
                    recordGpsTracks = true,
                    recoveryEnabled = true
                )
            }
            val tiles = com.clusternav.android.navigation.FakeRawRouteEngine.sampleTiles(java.io.File(dir, "tiles"))
            val scope = kotlinx.coroutines.test.TestScope(kotlinx.coroutines.test.UnconfinedTestDispatcher())
            val nav = com.clusternav.android.navigation.OwnNavigationController(
                ctx, clock, container.locationSource,
                com.clusternav.android.navigation.OnDeviceRouter(
                    com.clusternav.android.navigation.FakeRoutingPackSource(tiles),
                    com.clusternav.android.navigation.FakeRawRouteEngine(),
                    scope
                ),
                com.clusternav.android.packs.OfflinePackStore(java.io.File(dir, "packs"), null, scope = scope),
                container.coordinator, container.bikeLink, container.settingsStore, container.recoveryStore,
                container.ownNavigation.voice, scope
            )
            nav.onRideStarted = container.ownNavigation.onRideStarted
            nav.onRideAdmittedFix = container.ownNavigation.onRideAdmittedFix
            nav.onRideLocationSample = container.ownNavigation.onRideLocationSample
            nav.onRideResumed = container.ownNavigation.onRideResumed
            nav.onRideCompleted = container.ownNavigation.onRideCompleted
            nav.onRideEnded = container.ownNavigation.onRideEnded
            nav.onFreeRideStarted = container.ownNavigation.onFreeRideStarted
            nav.onFreeRideEnded = container.ownNavigation.onFreeRideEnded

            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            container.locationSource.acquire(com.clusternav.android.location.LocationOwner.PLANNING)
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // 1. Turning simulationMode ON during Just ride must NOT discard recording at end.
            nav.startFreeRide(recording = true)
            val freeId = nav.ui.value.freeRide!!.rideId
            container.settingsStore.update { it.copy(simulationMode = true) }
            clock.advance(75.seconds)
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6010, 77.2010, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 75_000_000_000L))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            nav.endFreeRide()
            assertTrue("Just ride recording must survive mid-ride simulationMode toggle", container.historyStore.rides.value.any { it.id == freeId })
            assertTrue("Just ride track must survive mid-ride simulationMode toggle", container.trackStore.tracks.value.any { it.rideId == freeId })

            // 2. Turning simulationMode ON during guided ride must NOT discard recording at end.
            container.settingsStore.update { it.copy(simulationMode = false) }
            nav.planTo(com.clusternav.core.session.RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Cafe", provenance = com.clusternav.core.session.DestinationProvenance.MANUAL))
            val deadline = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15)
            }
            assertTrue(nav.ui.value.candidates.isNotEmpty())
            nav.startSelectedRoute()
            val guidedId = nav.ui.value.activeContext!!.id
            container.settingsStore.update { it.copy(simulationMode = true) }
            clock.advance(75.seconds)
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6020, 77.2020, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 150_000_000_000L))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            nav.endRide(userEnded = true)
            assertTrue("Guided ride recording must survive mid-ride simulationMode toggle", container.historyStore.rides.value.any { it.id == guidedId })
            assertTrue("Guided track must survive mid-ride simulationMode toggle", container.trackStore.tracks.value.any { it.rideId == guidedId })

            // 3. Exiting simulation preview via cancelDestination, propose, stop, startFreeRide clears isSimulating.
            val dest = com.clusternav.core.session.RideDestination(coordinate = Coordinate.of(28.6200, 77.2100)!!, label = "Demo", provenance = com.clusternav.core.session.DestinationProvenance.MANUAL)
            nav.planTo(dest)
            assertTrue(nav.ui.value.isSimulating)
            nav.cancelDestination()
            assertFalse("cancelDestination must clear isSimulating", nav.ui.value.isSimulating)

            nav.planTo(dest)
            assertTrue(nav.ui.value.isSimulating)
            nav.propose(dest.coordinate, "New place")
            assertFalse("propose must clear isSimulating", nav.ui.value.isSimulating)

            nav.planTo(dest)
            assertTrue(nav.ui.value.isSimulating)
            nav.stop()
            assertFalse("stop() must clear isSimulating", nav.ui.value.isSimulating)

            nav.planTo(dest)
            assertTrue(nav.ui.value.isSimulating)
            container.settingsStore.update { it.copy(simulationMode = false) }
            nav.startFreeRide(recording = true)
            assertFalse("startFreeRide must clear isSimulating", nav.ui.value.isSimulating)
            val realFreeId = nav.ui.value.freeRide!!.rideId
            clock.advance(75.seconds)
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6030, 77.2030, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 225_000_000_000L))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            nav.endFreeRide()
            assertTrue("Real free ride after cancelled demo must be recorded", container.historyStore.rides.value.any { it.id == realFreeId })
            nav.shutdown()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun elevationChartDragUpdatesScrubbedElevationLabel() {
        val dir = Files.createTempDirectory("elev-scrub-").toFile()
        try {
            val historyStore = RideHistoryStore(dir)
            val trackStore = RideTrackStore(dir)
            val routes = RouteLibrary(dir)
            val nowMs = 1_700_000_000_000L
            val id = RideId()
            historyStore.begin(id, startedAtMs = nowMs, nowMs = nowMs, title = "Climb", about = RideAbout(title = "Climb"))
            historyStore.finish(id, RideSummary.Outcome.COMPLETED, nowMs + 120_000L)
            trackStore.save(
                RideTrack(
                    rideId = id,
                    points = listOf(
                        TrackPoint(28.6000, 77.2000, nowMs, speedMps = 8.0, altitudeMetres = 200.0),
                        TrackPoint(28.6100, 77.2000, nowMs + 60_000L, speedMps = 8.0, altitudeMetres = 350.0),
                        TrackPoint(28.6200, 77.2000, nowMs + 120_000L, speedMps = 8.0, altitudeMetres = 500.0)
                    ),
                    startedAtMs = nowMs,
                    endedAtMs = nowMs + 120_000L,
                    complete = true,
                    about = RideAbout(title = "Climb")
                )
            )
            composeRule.setContent {
                HistoryScreen(historyStore = historyStore, trackStore = trackStore, routeLibrary = routes)
            }
            composeRule.onNodeWithText("Climb").performClick()
            composeRule.waitUntil(5_000L) {
                composeRule.onAllNodes(androidx.compose.ui.test.hasText("Elevation (drag to inspect)")).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Elevation (drag to inspect)").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Elevation chart").performScrollTo().performTouchInput {
                down(centerLeft)
                moveTo(centerRight)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Elevation: 500 m").assertIsDisplayed()
        } finally {
            dir.deleteRecursively()
        }
    }
}
