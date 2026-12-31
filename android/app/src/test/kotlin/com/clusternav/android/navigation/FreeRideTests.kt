package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.service.RideForegroundService
import com.clusternav.android.ui.ride.FreeRideOverlay
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class FreeRideTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun makeEnv(): Triple<OwnNavigationController, AndroidLocationSource, Pair<RideSettingsStore, ManualClock>> {
        val dir = Files.createTempDirectory("freeride-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        settings.update { it.copy(simulationMode = false, recordRideHistory = false, recordGpsTracks = false) }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(packs, object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) {}
            override fun close() {}
            override fun route(requestJson: String): String = """{"error_code":171}"""
        }, scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec"), isEnabled = { true })
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        return Triple(nav, location, settings to clock)
    }

    @Test
    fun freeRideBlockerChecksSimulationAndPermissionAndStartsAccumulating() {
        val (nav, location, pair) = makeEnv()
        val (settings, clock) = pair
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        try {
            // Simulation blocks free ride
            settings.update { it.copy(simulationMode = true) }
            nav.askAboutFreeRide()
            assertEquals("Turn off Simulation mode first.", nav.ui.value.freeRideMessage)
            assertFalse(nav.ui.value.asksAboutFreeRide)
            settings.update { it.copy(simulationMode = false) }

            // Denied permission blocks free ride
            shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            location.refreshPermission()
            nav.askAboutFreeRide()
            assertNotNull(nav.ui.value.freeRideMessage)
            assertFalse(nav.ui.value.asksAboutFreeRide)

            // Grant permission -> asks about recording because both toggles are off
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            location.refreshPermission()
            nav.askAboutFreeRide()
            assertNull(nav.ui.value.freeRideMessage)
            assertTrue(nav.ui.value.asksAboutFreeRide)

            // Record GPS track turns recordGpsTracks on and enters FREE_RIDE owning FREE_RIDE location owner
            var savedCalled = false
            nav.onFreeRideEnded = { _, _, _, _, recording ->
                savedCalled = recording
                recording
            }
            var switchToHistory = false
            nav.onFreeRideSaved = { switchToHistory = true }

            nav.startFreeRide(recording = true)
            assertEquals(OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            assertTrue(settings.settings.value.recordGpsTracks)
            assertTrue(location.activeOwners.contains(LocationOwner.FREE_RIDE))
            assertTrue(nav.ui.value.freeRide!!.recording)

            // Feed two GPS fixes ~222m apart -> distance accumulates
            val baseElapsed = SystemClock.elapsedRealtimeNanos()
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 5f, speedMps = 10f, elapsedNanos = baseElapsed + 1_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()
            clock.advance(22.seconds)
            lm.simulateLocation(makeGpsLocation(28.6020, 77.2000, clock.wallNowMs, accuracyM = 5f, speedMps = 10f, elapsedNanos = baseElapsed + 23_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Distance should accumulate during free ride", nav.ui.value.freeRide!!.distanceMetres > 150.0)

            // Leaving Ride tab does NOT stop FREE_RIDE
            nav.setRideTabVisible(false)
            assertEquals(OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            assertTrue(location.activeOwners.contains(LocationOwner.FREE_RIDE))

            // End free ride releases owner and triggers History navigation when saved
            nav.endFreeRide()
            assertEquals(OwnRidePhase.IDLE, nav.ui.value.phase)
            assertFalse(location.activeOwners.contains(LocationOwner.FREE_RIDE))
            assertTrue(savedCalled)
            assertTrue(switchToHistory)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun foregroundServiceBuildsChronometerNotificationForFreeRide() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val startedAt = 1_700_000_000_000L
        val intent = Intent(app, RideForegroundService::class.java).apply {
            action = RideForegroundService.ACTION_START_FREE_RIDE
            putExtra(RideForegroundService.EXTRA_STARTED_AT_MS, startedAt)
            putExtra(RideForegroundService.EXTRA_RECORDING, true)
        }
        val controller = Robolectric.buildService(RideForegroundService::class.java, intent).create()
        controller.startCommand(0, 1)
        val notification = shadowOf(controller.get()).lastForegroundNotification
        assertNotNull(notification)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertEquals(startedAt, notification.`when`)
        assertEquals("Just ride", notification.extras.getString(Notification.EXTRA_TITLE))
        controller.destroy()
    }

    @Test
    fun freeRideOverlayShowsNoGpsRecordingBadgeGroupAndConfirmsEnd() {
        var ended = false
        var groupOpened = false
        composeRule.setContent {
            FreeRideOverlay(
                state = OwnRideUiState(
                    phase = OwnRidePhase.FREE_RIDE,
                    freeRide = FreeRideState(
                        rideId = com.clusternav.core.session.RideId(),
                        startedAtMs = 1000L,
                        elapsedSeconds = 125.0,
                        distanceMetres = 2400.0,
                        speedMps = null,
                        altitudeMetres = null,
                        recording = true
                    )
                ),
                showGroupButton = true,
                onOpenGroup = { groupOpened = true },
                onOpenSettings = {},
                onEndRide = { ended = true }
            )
        }

        composeRule.onNodeWithText("No GPS").assertIsDisplayed()
        composeRule.onNodeWithText("Recording").assertIsDisplayed()
        composeRule.onNodeWithText("Group").assertIsDisplayed().performClick()
        assertTrue(groupOpened)

        // End requires confirmation dialog
        composeRule.onNodeWithText("End").performClick()
        assertFalse(ended)
        composeRule.onNodeWithText("End this ride?").assertIsDisplayed()
        composeRule.onNodeWithText("End ride").performClick()
        assertTrue(ended)
    }

    @Test
    fun stoppingOrSwitchingModeDuringFreeRideEndsGroupAndDraftAndPreservesVoiceSetting() {
        val (nav, location, pair) = makeEnv()
        val (settings, _) = pair
        try {
            settings.update { it.copy(voiceEnabled = false) }
            nav.syncVoiceConfig()
            var freeRideEndedCalls = 0
            var switchToHistory = false
            nav.onFreeRideEnded = { _, _, _, _, _ ->
                freeRideEndedCalls++
                true
            }
            nav.onFreeRideSaved = { switchToHistory = true }

            nav.startFreeRide(recording = true)
            assertEquals(OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            // OwnNavigationController.stop() is called by AppContainer.setNavigationMode(GOOGLE_MAPS).
            nav.stop()

            assertEquals(OwnRidePhase.IDLE, nav.ui.value.phase)
            assertEquals("stop() must run onFreeRideEnded to close drafts and leave group", 1, freeRideEndedCalls)
            assertFalse("Non-user stop() must not switch to History tab", switchToHistory)
            assertFalse("voiceEnabled must be preserved from settings", nav.ui.value.voiceEnabled)
            assertFalse(location.activeOwners.contains(LocationOwner.FREE_RIDE))

            // Starting simulation ride during a free ride also tears down the free ride cleanly.
            nav.startFreeRide(recording = true)
            nav.startSimulationRide()
            assertEquals(2, freeRideEndedCalls)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun endingJustRideCancelsQueuedGroupSpeechOnEndStopAndSimulation() {
        val dir = Files.createTempDirectory("freeride-voice-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        settings.update { it.copy(simulationMode = false, recordRideHistory = false, recordGpsTracks = false) }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(packs, object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) {}
            override fun close() {}
            override fun route(requestJson: String): String = """{"error_code":171}"""
        }, scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec"), isEnabled = { true })
        var stopCount = 0
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = { stopCount += 1 })
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        try {
            // 1. User endRide() during Just ride cancels queued group speech.
            nav.startFreeRide(recording = false)
            val beforeEnd = stopCount
            nav.endRide(userEnded = true)
            assertTrue("Ending Just ride via endRide must stop queued group speech", stopCount > beforeEnd)

            // 2. stop() (switching to Google Maps mode) cancels queued group speech.
            nav.startFreeRide(recording = false)
            val beforeStop = stopCount
            nav.stop()
            assertTrue("Stopping Just ride via stop() must stop queued group speech", stopCount > beforeStop)

            // 3. startSimulationRide() cancels queued group speech.
            nav.startFreeRide(recording = false)
            val beforeSim = stopCount
            nav.startSimulationRide()
            assertTrue("Starting simulation during Just ride must stop queued group speech", stopCount > beforeSim)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun proposePlanToAndRideRouteAreRefusedDuringFreeRideAndActivePhasesAndRestoreInboxItem() {
        val dir = Files.createTempDirectory("freeride-refuse-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        settings.update { it.copy(simulationMode = false, recordRideHistory = false, recordGpsTracks = false) }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec"), isEnabled = { false })
        val inbox = com.clusternav.android.persistence.IncomingInbox(File(dir, "inbox"))
        val routeLibrary = com.clusternav.android.persistence.RouteLibrary(File(dir, "routes").apply { mkdirs() })
        val gpxPts = (0..5).map { i -> Coordinate.of(28.6000 + i * 0.001, 77.2000)!! }
        val gpx = com.clusternav.core.routing.GPXFile.parse(
            com.clusternav.core.routing.GPXExport.route("Loop", gpxPts, emptyList(), emptyList()).toByteArray(Charsets.UTF_8)
        )
        routeLibrary.add(gpx, "Loop", clock.wallNowMs)
        val savedRef = com.clusternav.core.session.SavedRouteRef(routeLibrary.routes.value.first().id, reversed = false)
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            routeLibrary = routeLibrary,
            incomingInbox = inbox
        )
        var freeRideEnded = 0
        nav.onFreeRideEnded = { _, _, _, _, _ -> freeRideEnded += 1; false }
        try {
            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Meet", provenance = DestinationProvenance.SHARED)
            val inboxId = inbox.add(
                com.clusternav.android.persistence.IncomingItem(
                    text = "meet",
                    receivedAtMs = clock.wallNowMs,
                    coordinate = dest.coordinate,
                    label = "Meet",
                    provenance = DestinationProvenance.SHARED
                ),
                nowMs = clock.wallNowMs
            ).id
            inbox.setStatus(inboxId, com.clusternav.android.persistence.IncomingStatus.RESERVED)

            nav.startFreeRide(recording = false)
            assertEquals(OwnRidePhase.FREE_RIDE, nav.ui.value.phase)

            nav.propose(dest.coordinate, "Meet", DestinationProvenance.SHARED, inboxItemId = inboxId)
            assertEquals("propose during FREE_RIDE must be refused", OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            assertEquals(
                "Refused propose must restore inbox item to PENDING",
                com.clusternav.android.persistence.IncomingStatus.PENDING,
                inbox.items.value.first { it.id == inboxId }.status
            )

            nav.planTo(dest)
            assertEquals("planTo during FREE_RIDE must be refused", OwnRidePhase.FREE_RIDE, nav.ui.value.phase)

            nav.rideRoute(savedRef)
            assertEquals("rideRoute during FREE_RIDE must be refused", OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            assertEquals("FREE_RIDE must not have been torn down", 0, freeRideEnded)

            nav.endRide(userEnded = true)
            assertEquals(OwnRidePhase.IDLE, nav.ui.value.phase)
            assertEquals(1, freeRideEnded)
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }
}
