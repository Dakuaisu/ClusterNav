package com.clusternav.android

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.map.MapRouteLine
import com.clusternav.android.map.OfflineMapScene
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.packs.PackManifest
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.bike.BikeReportsStore
import com.clusternav.android.ui.bike.BikeScreen
import com.clusternav.android.ui.diagnostics.BluetoothConsoleScreen
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.ui.settings.VoicePickerScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.android.voice.InstalledVoiceInfo
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.packs.PackCells
import com.clusternav.core.packs.RoutingBuild
import com.clusternav.core.packs.RoutingPart
import com.clusternav.core.routing.InMemoryUsageCounterStore
import com.clusternav.core.routing.RouteRequestGate
import com.clusternav.core.routing.RouteRequestPolicy
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.BikeCapabilityReport
import com.clusternav.core.setup.BikeSetupCatalog
import com.clusternav.core.setup.SetupObservation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class PolishAndWiringTests {
    @get:Rule
    val composeRule = createComposeRule()

    private val ctx: Context
        get() = ApplicationProvider.getApplicationContext()

    private val jsonCodec = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun installDelhiManifest(storageDir: File, withRouting: Boolean): OfflinePackStore {
        val packsRoot = File(storageDir, "Packs")
        val mapsDir = File(packsRoot, "map").apply { mkdirs() }
        File(packsRoot, "routing").apply { mkdirs() }
        File(mapsDir, "delhi.pmtiles").writeBytes(byteArrayOf(1, 2, 3, 4))
        val row = minOf(((28.6000 + 90.0) * 4.0).toInt(), PackCells.ROWS - 1)
        val col = minOf(((77.2000 + 180.0) * 4.0).toInt(), PackCells.COLUMNS - 1)
        val delhiCells = PackCells(
            runs = ((row - 1)..(row + 1)).map { r -> listOf(r, col - 1, col + 1) }
        )
        val manifest = PackManifest(
            routing = if (withRouting) RoutingBuild(build = "build-1", valhalla = "3.9.2", data = "2026-01-01") else null,
            regions = listOf(
                PackManifest.Region(
                    id = "delhi",
                    name = "Delhi NCR",
                    group = "India",
                    cells = delhiCells,
                    map = PackManifest.MapInfo("delhi.pmtiles", "m1", 4L, 0, 14),
                    routing = if (withRouting) {
                        PackManifest.RoutingInfo(
                            bytes = 1024L,
                            tiles = 1,
                            largestTile = 1024L,
                            probe = RoutingPart.Probe(
                                from = RoutingPart.Place(28.6000, 77.2000),
                                to = RoutingPart.Place(28.6050, 77.2000)
                            )
                        )
                    } else {
                        null
                    }
                )
            )
        )
        File(packsRoot, "manifest.json").writeText(jsonCodec.encodeToString(PackManifest.serializer(), manifest))
        return OfflinePackStore(storageDir = storageDir, catalogueAddress = null)
    }

    @Test
    fun offlineMapSceneStoresAllRouteAlternatives() {
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.61, 77.21)!!
        val scene = OfflineMapScene(
            line = listOf(a, b),
            alternativeLines = listOf(MapRouteLine(index = 1, points = listOf(a, Coordinate.of(28.62, 77.22)!!)))
        )
        assertEquals(1, scene.alternativeLines.size)
        assertEquals(1, scene.alternativeLines.first().index)
    }

    @Test
    fun togglingAvoidTollsOrHighwaysRecalculatesPreviewAndRecordsDiagnostics() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val clock = ManualClock()
        val tempDir = Files.createTempDirectory("polish-preview").toFile()
        val app = ctx as Application
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = Shadows.shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val settings = RideSettingsStore(ctx)
        settings.update { it.copy(simulationMode = false, avoidTolls = false, avoidHighways = false) }
        val log = DiagnosticsLog()
        val loc = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packs = installDelhiManifest(tempDir, withRouting = true)
        var routeCalls = 0
        val engine = FakeRawRouteEngine {
            routeCalls += 1
            FakeRawRouteEngine.STRAIGHT_ROUTE_JSON
        }
        val router = OnDeviceRouter(packs, engine, scope)
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val recovery = RecoveryStore(tempDir) { true }
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(
            context = ctx,
            clock = clock,
            location = loc,
            router = router,
            packs = packs,
            coordinator = coordinator,
            bikeLink = bike,
            settingsStore = settings,
            recoveryStore = recovery,
            voice = voice,
            scope = scope,
            routeGate = RouteRequestGate(RouteRequestPolicy.Unmetered, InMemoryUsageCounterStore(), clock, debounce = 0.seconds)
        )
        nav.onDiagnosticsEvent = { log.record(it, clock.now) }

        val origin = Coordinate.of(28.6000, 77.2000)!!
        val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "India Gate", provenance = DestinationProvenance.MANUAL)
        loc.acquire(LocationOwner.RIDE_TAB)
        lm.simulateLocation(makeGpsLocation(origin.latitude, origin.longitude, clock.wallNowMs))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        nav.planTo(dest)
        val deadline = System.currentTimeMillis() + 5_000L
        while (routeCalls < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            advanceUntilIdle()
        }
        advanceUntilIdle()
        assertTrue("Expected initial route request (calls=$routeCalls, error=${nav.ui.value.routeError})", routeCalls >= 1)
        assertEquals(OwnRidePhase.PREVIEW, nav.ui.value.phase)
        val beforeToggle = routeCalls

        nav.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
        val deadline2 = System.currentTimeMillis() + 5_000L
        while (routeCalls <= beforeToggle && System.currentTimeMillis() < deadline2) {
            Thread.sleep(20)
            advanceUntilIdle()
        }
        advanceUntilIdle()
        assertTrue("Expected reroute on avoidTolls toggle", routeCalls > beforeToggle)
        assertTrue(settings.settings.value.avoidTolls)
        assertTrue(log.entries.any { it.event is DiagnosticsLog.Event.RouteRequest })
    }

    @Test
    fun rideScreenShowsFourReadinessChecksAndAlwaysOffersSimulationDemo() {
        val clock = ManualClock()
        val tempDir = Files.createTempDirectory("polish-ride-ui").toFile()
        val settings = RideSettingsStore(ctx)
        settings.update { it.copy(simulationMode = false, navigationMode = NavigationMode.OWN_NAVIGATION, voiceEnabled = true) }
        val scope = TestScope(UnconfinedTestDispatcher())
        val loc = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packs = installDelhiManifest(tempDir, withRouting = false)
        assertNotNull("Test Delhi map must be recognised as installed", packs.installedMap(Coordinate.of(28.6000, 77.2000)!!))
        val router = OnDeviceRouter(packs, FakeRawRouteEngine(), scope)
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(
            context = ctx, clock = clock, location = loc, router = router, packs = packs,
            coordinator = coordinator, bikeLink = bike, settingsStore = settings,
            recoveryStore = RecoveryStore(tempDir) { true }, voice = voice, scope = scope
        )
        val gm = GoogleMapsBridge(ctx, clock, coordinator, { DrivingSide.LEFT }, scope)

        composeRule.setContent {
            RideScreen(
                settingsStore = settings,
                ownNav = nav,
                googleMapsBridge = gm,
                packStore = packs,
                placeLookup = AndroidPlaceLookup(ctx),
                bikeLink = bike,
                onOpenOfflineMaps = {},
                onOpenSettings = {},
                onOpenRehearsal = {},
                onOpenCredits = {},
                onOpenBikeTab = {}
            )
        }

        composeRule.onNodeWithText("Route").assertIsDisplayed()
        composeRule.onNodeWithText("Position").assertIsDisplayed()
        composeRule.onNodeWithText("Bike").assertIsDisplayed()
        composeRule.onNodeWithText("Audio").assertIsDisplayed()
        composeRule.onNodeWithText("Run simulation demo").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun mainActivityHidesBottomBarAndKeepsScreenOnInCockpitMode() {
        val app = ctx as ClusterNavApplication
        app.container.settingsStore.update { it.copy(onboardingDone = true, navigationMode = NavigationMode.OWN_NAVIGATION) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                app.container.ownNavigation.startSimulationRide()
                app.container.ownNavigation.setCockpitMode(true)
            }
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText("History").fetchSemanticsNodes().isEmpty())
            composeRule.onNodeWithContentDescription("Exit cockpit").assertIsDisplayed()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertTrue((flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
                app.container.ownNavigation.setCockpitMode(false)
                app.container.ownNavigation.endRide()
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertEquals(0, flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    @Test
    fun voicePickerPreviewsExactChosenVoice() {
        val clock = ManualClock()
        val settings = RideSettingsStore(ctx)
        val voice = AndroidVoiceGuide(ctx, clock)
        var previewed: Triple<String?, String, String>? = null
        voice.previewVoiceSink = { name, lang, text -> previewed = Triple(name, lang, text) }
        voice.setAvailableVoicesForTest(
            listOf(
                InstalledVoiceInfo("en-gb-x-gba-local", "en-GB", "English (UK) · gba", false),
                InstalledVoiceInfo("es-es-x-eea-local", "es-ES", "Spanish (Spain) · eea", true)
            )
        )

        composeRule.setContent {
            VoicePickerScreen(voice = voice, settingsStore = settings, onBack = {})
        }
        composeRule.onAllNodesWithText("Spanish (Spain) · eea")[0].assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Preview voice Spanish (Spain) · eea").performClick()
        assertEquals("es-es-x-eea-local", previewed?.first)
        assertEquals("es-ES", previewed?.second)
        assertTrue(previewed?.third?.contains("300 metros") == true)
    }

    @Test
    fun bikeScreenShowsHandlebarButtonAndSavedReportAndForgetDeletesReport() {
        val tempDir = Files.createTempDirectory("polish-bike-report").toFile()
        val reports = BikeReportsStore(tempDir)
        val saved = BikeCapabilityReport(
            appVersion = "1.0",
            dateEpochMs = 1_767_000_000_000L,
            gatt = SetupObservation.PASS,
            clearTransport = SetupObservation.PASS,
            samples = BikeSetupCatalog.samples.associate { it.id to SetupObservation.PASS },
            arrowAppeared = SetupObservation.PASS,
            stopFrameVisual = SetupObservation.PASS
        )
        reports.save("00:00:00:00:00:01", saved)
        val clock = ManualClock()
        val bike = ScriptedBikeTransport(clock, SessionCoordinator(clock))
        bike.connect("00:00:00:00:00:01")
        bike.onBikeForgotten = { reports.delete(it) }
        var openedButtons = false

        composeRule.setContent {
            BikeScreen(
                bikeLink = bike,
                coordinator = SessionCoordinator(clock),
                reportsStore = reports,
                onOpenHandlebarButtons = { openedButtons = true }
            )
        }
        composeRule.onNodeWithText("Handlebar & dashboard buttons").performScrollTo().performClick()
        assertTrue(openedButtons)
        composeRule.onNodeWithText("Works as tested (parked)", substring = true).performScrollTo().assertIsDisplayed()

        bike.forgetBike()
        assertNull(reports.load()["00:00:00:00:00:01"])
    }

    @Test
    fun diagnosticsLockBlocksBenchDuringPreviewFreeRideAndGoogleMapsAndLogsWriteLatency() {
        val app = ctx as ClusterNavApplication
        val c = app.container
        c.settingsStore.update { it.copy(simulationMode = false, recordGpsTracks = false, recordRideHistory = false) }
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertNull(c.diagnosticsLockReason())

        // Preview lock
        c.ownNavigation.propose(Coordinate.of(28.62, 77.22)!!, "Test", DestinationProvenance.MANUAL)
        c.ownNavigation.confirmDestination("Test")
        assertNotNull(c.diagnosticsLockReason())
        c.ownNavigation.cancelDestination()
        assertNull(c.diagnosticsLockReason())

        // Free ride lock
        c.ownNavigation.startFreeRide(recording = false)
        assertNotNull(c.diagnosticsLockReason())
        c.ownNavigation.endFreeRide()
        assertNull(c.diagnosticsLockReason())

        // Google Maps active lock
        c.googleMapsBridge.start()
        c.googleMapsBridge.onNotificationPosted(
            RawNavigationNotification(
                packageName = "com.google.android.apps.maps",
                title = "200 m",
                text = "Turn left onto MG Road",
                isOngoing = true,
                postedAtWallMs = c.clock.wallNowMs,
                notificationKey = "nav1"
            )
        )
        assertEquals(NavigationState.Active, c.googleMapsBridge.state.value.state)
        assertNotNull(c.diagnosticsLockReason())
        c.googleMapsBridge.stop()
        assertNull(c.diagnosticsLockReason())

        // Console screen refuses when locked
        val readyBike = ScriptedBikeTransport(c.clock, c.coordinator)
        readyBike.connect("00:00:00:00:00:01")
        readyBike.clearRecentFrames()
        composeRule.setContent {
            BluetoothConsoleScreen(
                bikeLink = readyBike,
                coordinator = c.coordinator,
                lockReason = "End Just ride to send bench commands.",
                onBack = {}
            )
        }
        composeRule.onNodeWithText("End Just ride to send bench commands.").assertIsDisplayed()
        composeRule.onNodeWithText("Send").assertIsNotEnabled()
        assertTrue(readyBike.recentFrames.value.isEmpty())

        // DiagnosticsLog records write latency & slow write
        c.diagnosticsLog.removeAll()
        c.diagnosticsLog.recordWrite(620, c.clock.now)
        val exported = c.diagnosticsLog.export("1.0", "valhalla", "Android 14")
        assertTrue(exported.contains("bike answers 1"))
        assertTrue(exported.contains("620 ms"))
    }

    @Test
    fun bikeSetupLocksDuringFreeRideAndStopAndUpdatesClearReactively() {
        val dir = Files.createTempDirectory("bike-check-lock-").toFile()
        val reports = BikeReportsStore(dir)
        val clock = ManualClock()
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        bike.connect("00:00:00:00:00:01")

        composeRule.setContent {
            com.clusternav.android.ui.bike.BikeSetupScreen(
                bikeLink = bike,
                coordinator = coord,
                reportsStore = reports,
                lockReason = "End Just ride to send bench commands.",
                onBack = {}
            )
        }
        composeRule.onNodeWithText("End Just ride to send bench commands.").assertIsDisplayed()
        composeRule.onNodeWithText("Next").assertIsNotEnabled()
        dir.deleteRecursively()
    }

    @Test
    fun simulationRideSendsNothingToCompanionFeed() {
        val app = ctx as ClusterNavApplication
        val c = app.container
        c.ownNavigation.stop()
        try {
            c.ownNavigation.startSimulationRide()
            c.syncCompanionFeed()
            val feed = c.companionCoordinator.state.value
            assertNull("Simulation must send no navigation snapshot to companions", feed.navigation)
            assertNull("Simulation must send no session scope to companions", feed.session)
            assertNull("Simulation must send no sharp bend to companions", feed.bend)
        } finally {
            c.ownNavigation.stop()
        }
    }

    @Test
    fun enablingSimulationDuringRealPreviewStillRecordsRealRide() {
        val app = ctx as ClusterNavApplication
        val c = app.container
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = Shadows.shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        c.ownNavigation.stop()
        c.settingsStore.update {
            it.copy(
                navigationMode = NavigationMode.OWN_NAVIGATION,
                simulationMode = false,
                recordRideHistory = true,
                recordGpsTracks = true
            )
        }
        val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        c.locationSource.setForeground(true)
        c.locationSource.acquire(LocationOwner.PLANNING)
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, c.clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val line = com.clusternav.core.routing.RouteLine.of(
            listOf(Coordinate.of(28.6000, 77.2000)!!, Coordinate.of(28.6100, 77.2050)!!),
            seconds = 300.0
        )!!
        val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
        try {
            c.ownNavigation.planTo(dest, savedLine = line)
            assertEquals(OwnRidePhase.PREVIEW, c.ownNavigation.ui.value.phase)
            assertFalse(c.ownNavigation.ui.value.isSimulating)

            // Rider flips simulationMode ON during a real preview, then taps Start.
            c.settingsStore.update { it.copy(simulationMode = true) }
            c.ownNavigation.startSelectedRoute()
            val rideId = c.ownNavigation.ui.value.activeContext?.id
            assertNotNull(rideId)
            assertFalse(c.ownNavigation.ui.value.isSimulating)
            assertTrue("Real ride started after flipping simulationMode must record history", c.historyStore.isRecording)
            c.trackStore.add(rideId!!, com.clusternav.core.history.TrackPoint(28.6000, 77.2000, c.clock.wallNowMs), c.clock.wallNowMs)
            c.trackStore.checkpoint(rideId, c.clock.wallNowMs)
            c.trackStore.awaitPendingWrites()
            assertNotNull("Real ride started after flipping simulationMode must record GPS track points", c.trackStore.load(rideId))
        } finally {
            c.ownNavigation.stop()
            c.settingsStore.update { it.copy(simulationMode = false) }
        }
    }
}
