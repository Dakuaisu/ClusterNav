package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RidePlanStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.ride.ActiveRideOverlay
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SavedRouteRef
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class SavedRoutesAndPlansTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleGpxXml(name: String = "Hill Loop", withElevation: Boolean = true, withWaypoint: Boolean = true): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><metadata><name>$name</name></metadata>""")
        if (withWaypoint) {
            sb.append("""<wpt lat="28.6100" lon="77.2000"><name>Chai Stop</name><sym>cafe</sym></wpt>""")
        }
        sb.append("<trk><trkseg>")
        for (i in 0..40) {
            val lat = 28.6000 + i * 0.0005 // ~55.5m per step -> ~2.22 km total
            val ele = if (withElevation) "<ele>${200 + i * 5}</ele>" else ""
            sb.append("""<trkpt lat="$lat" lon="77.2000">$ele</trkpt>""")
        }
        sb.append("</trkseg></trk></gpx>")
        return sb.toString()
    }

    private fun makeTempDir(): File = Files.createTempDirectory("clusternav-routes-").toFile()

    private fun makeEnv(storageDir: File): TestEnv {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        settings.update { it.copy(simulationMode = false) }
        val packs = OfflinePackStore(storageDir = File(storageDir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(
            packs = packs,
            engine = object : RawRouteEngine {
                override fun open(tileDirectory: File, cacheBytes: Long) {}
                override fun close() {}
                override fun route(requestJson: String): String = """{"error_code":171}"""
            },
            scope = scope
        )
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val recovery = RecoveryStore(File(storageDir, "recovery"), isEnabled = { true })
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val routes = RouteLibrary(storageDir)
        val plans = RidePlanStore(storageDir)
        val nav = OwnNavigationController(
            context = app,
            clock = clock,
            location = location,
            router = router,
            packs = packs,
            coordinator = coordinator,
            bikeLink = bike,
            settingsStore = settings,
            recoveryStore = recovery,
            voice = voice,
            scope = scope,
            routeLibrary = routes,
            ridePlanStore = plans
        )
        return TestEnv(app, lm, clock, scope, settings, packs, router, location, bike, voice, routes, plans, nav)
    }

    private data class TestEnv(
        val context: Application,
        val lm: org.robolectric.shadows.ShadowLocationManager,
        val clock: ManualClock,
        val scope: TestScope,
        val settings: RideSettingsStore,
        val packs: OfflinePackStore,
        val router: OnDeviceRouter,
        val location: AndroidLocationSource,
        val bike: ScriptedBikeTransport,
        val voice: AndroidVoiceGuide,
        val routes: RouteLibrary,
        val plans: RidePlanStore,
        val nav: OwnNavigationController
    )

    @Test
    fun splitStorageMigrationOrphanCleanupLimitAndBlockedDiscard() {
        val dir = makeTempDir()
        val legacyPts = (0..5).map { Coordinate.of(28.60 + it * 0.002, 77.20)!! }
        val legacyJson = """[{"id":"11111111-1111-1111-1111-111111111111","name":"Legacy Track","points":[${
            legacyPts.joinToString(",") { """{"latitude":${it.latitude},"longitude":${it.longitude}}""" }
        }],"gaps":[],"waypoints":[],"distanceMetres":1110.0,"createdAtMs":1000}]"""
        File(dir, "saved-routes.json").writeText(legacyJson)
        val routesDir = File(dir, "routes").apply { mkdirs() }
        val orphan = File(routesDir, "22222222-2222-2222-2222-222222222222.json").apply { writeText("[28.0,77.0]") }

        val lib = RouteLibrary(dir)
        assertEquals(1, lib.routes.value.size)
        assertEquals("Legacy Track", lib.routes.value.first().name)
        assertTrue(File(routesDir, "index.json").exists())
        assertTrue(File(routesDir, "11111111-1111-1111-1111-111111111111.json").exists())
        assertFalse(orphan.exists())

        val gpx = GPXFile.parse(sampleGpxXml("Ridge").toByteArray())
        assertNull(lib.add(gpx, fallbackName = "fallback", nowMs = 2000L))
        val added = lib.routes.value.first()
        assertEquals("Ridge", added.name)
        assertNotNull(added.elevation)
        assertEquals(1, added.waypoints.size)
        assertTrue(added.canShareWithoutEnds)

        lib.rename(added.id, "Morning Ridge")
        assertEquals("Morning Ridge", lib.routes.value.first().name)
        val revRef = SavedRouteRef(added.id, reversed = true)
        assertEquals("Morning Ridge, in reverse", lib.name(revRef))
        assertEquals(added.elevation!!.ascent, lib.elevation(revRef)!!.descent, 0.01)
        val revPins = lib.waypoints(revRef)
        assertEquals(1, revPins.size)
        assertEquals(added.distanceMetres - added.waypoints.first().alongMetres, revPins.first().alongMetres, 1.0)
        assertTrue(lib.leading(added.ends!!.last()).contains(SavedRouteRef(added.id, reversed = false)))
        assertTrue(lib.leading(added.ends!!.first()).contains(revRef))

        assertTrue(lib.gpx(added.id, withoutEnds = false)!!.contains("Chai Stop"))
        val trimmedGpx = lib.gpx(added.id, withoutEnds = true)
        assertNotNull(trimmedGpx)
        assertFalse("Trimmed GPX must not carry route name", trimmedGpx!!.contains("Morning Ridge"))
        assertFalse("Trimmed GPX must not carry waypoint name", trimmedGpx.contains("Chai Stop"))
        assertFalse("Trimmed GPX must not carry any <name> element", trimmedGpx.contains("<name>"))

        val plan = RidePlan(
            name = "Weekend Loop",
            destination = Favourite(label = "Hills", coordinate = Coordinate.of(28.7, 77.3)!!),
            preferences = RoutePreferences(avoidTolls = true, avoidHighways = false)
        )
        assertTrue(RouteLibrary.read(GPXExport.plan(plan).toByteArray()).getOrThrow() is RouteLibrary.Contents.Plan)
        assertTrue(RouteLibrary.read(sampleGpxXml().toByteArray()).getOrThrow() is RouteLibrary.Contents.Route)
        val bad = RouteLibrary.read("not xml".toByteArray()).exceptionOrNull()
        assertTrue(bad is GPXFile.Problem.Unreadable)
        assertEquals("That file couldn't be read as GPX.", RouteLibrary.problemMessage(bad as GPXFile.Problem))
        assertEquals("That file is too large to import.", RouteLibrary.problemMessage(GPXFile.Problem.TooLarge()))
        assertEquals("That file has no track or route to follow.", RouteLibrary.problemMessage(GPXFile.Problem.NoLine()))
        assertEquals(
            "That file only has points far apart, so it doesn't show which roads to take. Export it as a track instead.",
            RouteLibrary.problemMessage(GPXFile.Problem.TooSparse())
        )

        while (lib.routes.value.size < RouteLibrary.MAX_ROUTES) {
            assertNull(lib.add(gpx, fallbackName = "R", nowMs = 3000L))
        }
        assertEquals(
            "You already have 30 saved routes. Remove one first.",
            lib.add(gpx, fallbackName = "Extra", nowMs = 4000L)
        )

        File(routesDir, "index.json").writeText("{broken")
        val blocked = RouteLibrary(dir)
        assertTrue(blocked.isBlocked)
        assertTrue(blocked.isDiscardable)
        assertNotNull(blocked.add(gpx, fallbackName = "No", nowMs = 5000L))
        blocked.discardStored()
        assertFalse(blocked.isBlocked)
        assertTrue(blocked.routes.value.isEmpty())
    }

    @Test
    fun rideRouteOfflineApproachNearestJoinAndRideBack() {
        val dir = makeTempDir()
        val env = makeEnv(dir)
        try {
            val gpx = GPXFile.parse(sampleGpxXml("Valley Ride").toByteArray())
            assertNull(env.routes.add(gpx, fallbackName = "Valley Ride", nowMs = 1000L))
            val saved = env.routes.routes.value.first()
            val ref = SavedRouteRef(saved.id, reversed = false)

            assertEquals("north", RouteApproach(500.0, 0.0).compass(spanish = false))
            assertEquals("east", RouteApproach(500.0, 90.0).compass(spanish = false))
            assertEquals("noreste", RouteApproach(500.0, 45.0).compass(spanish = true))

            env.settings.update { it.copy(simulationMode = true) }
            env.nav.rideRoute(ref)
            assertEquals("Turn off Simulation mode to ride a saved route.", env.nav.ui.value.routeMessage)
            env.settings.update { it.copy(simulationMode = false) }

            val baseElapsed = SystemClock.elapsedRealtimeNanos()
            env.location.acquire(LocationOwner.RIDE_TAB)
            env.lm.simulateLocation(
                makeGpsLocation(28.6100, 77.2100, env.clock.wallNowMs, accuracyM = 5f, elapsedNanos = baseElapsed + 1_000_000_000L)
            )
            shadowOf(Looper.getMainLooper()).idle()

            env.nav.rideRoute(ref)
            val preview = env.nav.ui.value
            assertEquals(OwnRidePhase.PREVIEW, preview.phase)
            assertNotNull("Offline saved route should still preview with RouteApproach", preview.routeApproach)
            assertNotNull("Should offer Join at the nearest point when >= 500m in", preview.nearestSkips)
            assertEquals(1, preview.candidates.size)

            val fullLength = preview.candidates.first().option.distanceMetres
            env.nav.joinRouteAtNearest(true)
            assertTrue(env.nav.ui.value.joinsNearest)
            assertTrue(env.nav.ui.value.candidates.first().option.distanceMetres < fullLength - 400.0)

            env.nav.startSelectedRoute()
            assertEquals(OwnRidePhase.NAVIGATING, env.nav.ui.value.phase)
            assertNotNull(env.nav.ui.value.routeApproach)

            env.clock.advance(kotlin.time.Duration.parse("2s"))
            env.lm.simulateLocation(
                makeGpsLocation(28.6100, 77.2000, env.clock.wallNowMs, accuracyM = 5f, speedMps = 8f, elapsedNanos = baseElapsed + 3_000_000_000L)
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Reaching the line should clear RouteApproach", env.nav.ui.value.routeApproach)

            val steps = listOf(28.6135 to 77.2000, 28.6170 to 77.2000, gpx.points.last().latitude to gpx.points.last().longitude)
            var stepElapsed = baseElapsed + 3_000_000_000L
            for ((lat, lon) in steps) {
                env.clock.advance(kotlin.time.Duration.parse("15s"))
                stepElapsed += 15_000_000_000L
                env.lm.simulateLocation(
                    makeGpsLocation(lat, lon, env.clock.wallNowMs, accuracyM = 5f, speedMps = 25f, elapsedNanos = stepElapsed)
                )
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals(OwnRidePhase.ARRIVED, env.nav.ui.value.phase)
            assertEquals(SavedRouteRef(ref.id, reversed = true), env.nav.ui.value.routeBack)

            env.nav.rideBack()
            assertEquals(OwnRidePhase.PREVIEW, env.nav.ui.value.phase)
            assertEquals(SavedRouteRef(ref.id, reversed = true), env.nav.ui.value.activeContext?.savedRoute)
        } finally {
            env.nav.shutdown()
        }
    }

    @Test
    fun saveUseAndDeleteRidePlanRestoresPreferences() {
        val dir = makeTempDir()
        val env = makeEnv(dir)
        try {
            val dest = RideDestination(coordinate = Coordinate.of(28.65, 77.25)!!, label = "Lake", provenance = DestinationProvenance.MANUAL)
            val stop = RideDestination(coordinate = Coordinate.of(28.62, 77.22)!!, label = "Fuel", provenance = DestinationProvenance.MANUAL)
            env.settings.update { it.copy(avoidTolls = true, avoidHighways = true, simulationMode = true) }
            env.nav.planTo(dest, stops = listOf(stop))
            assertNull(env.nav.savePlan("Lake Run"))
            val saved = env.plans.plans.value.items.first()
            assertEquals("Lake Run", saved.name)
            assertTrue(saved.preferences.avoidTolls)
            assertTrue(saved.preferences.avoidHighways)
            assertEquals(1, saved.stops.size)

            env.settings.update { it.copy(avoidTolls = false, avoidHighways = false) }
            env.nav.cancelDestination()
            env.nav.usePlan(saved)
            assertTrue(env.settings.settings.value.avoidTolls)
            assertTrue(env.settings.settings.value.avoidHighways)
            assertEquals(OwnRidePhase.PREVIEW, env.nav.ui.value.phase)
            assertEquals("Lake", env.nav.ui.value.destination?.label)

            env.nav.deletePlan(saved.id)
            assertTrue(env.plans.plans.value.items.isEmpty())
        } finally {
            env.nav.shutdown()
        }
    }

    @Test
    fun rideScreenDisplaysPlansRoutesRenameRemoveAndPreviewDetails() {
        val dir = makeTempDir()
        val env = makeEnv(dir)
        val gpx = GPXFile.parse(sampleGpxXml("Coast Line").toByteArray())
        assertNull(env.routes.add(gpx, fallbackName = "Coast Line", nowMs = 1000L))
        env.plans.save(
            RidePlan(
                name = "Sunday Tea",
                destination = Favourite(label = "Tea House", coordinate = Coordinate.of(28.63, 77.23)!!)
            )
        )
        val placeLookup = AndroidPlaceLookup(env.context)

        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = env.settings,
                    ownNav = env.nav,
                    googleMapsBridge = GoogleMapsBridge(
                        context = env.context,
                        clock = env.clock,
                        coordinator = SessionCoordinator(env.clock),
                        drivingSideProvider = { DrivingSide.LEFT },
                        scope = env.scope
                    ),
                    packStore = env.packs,
                    placeLookup = placeLookup,
                    bikeLink = env.bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    routeLibrary = env.routes,
                    ridePlanStore = env.plans
                )
            }

            composeRule.onNodeWithText("Ride plans").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Sunday Tea").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("GPX routes").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Coast Line").performScrollTo().assertIsDisplayed()

            // Expand inline options and rename route
            composeRule.onNodeWithContentDescription("Options for Coast Line").performScrollTo().performClick()
            composeRule.onNodeWithText("Rename").performScrollTo().performClick()
            composeRule.onNodeWithText("Route name").performScrollTo().performTextReplacement("Ocean Ridge")
            composeRule.onNodeWithText("Save").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Ocean Ridge").performScrollTo().assertIsDisplayed()

            // Tap route to preview it (with elevation + waypoints)
            composeRule.onNodeWithText("Ocean Ridge").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Climb").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("1 place along the way").performScrollTo().assertIsDisplayed()
        } finally {
            env.nav.shutdown()
        }
    }

    @Test
    fun activeRideOverlayShowsRideBackWhenArrivedOnSavedRoute() {
        var rodeBack = false
        val ref = SavedRouteRef(UUID.randomUUID().toString(), reversed = true)
        composeRule.setContent {
            ActiveRideOverlay(
                state = OwnRideUiState(phase = OwnRidePhase.ARRIVED, routeBack = ref),
                onRepeatVoice = {},
                onZoomStep = {},
                onRecenter = {},
                onBlockRoad = {},
                onReopenRoads = {},
                onOpenCockpit = {},
                onSkipStop = {},
                onContinueFromStop = {},
                onEndRide = {},
                onOpenSettings = {},
                onAllowSpeaker = {},
                onOpenBike = {},
                onRideBack = { rodeBack = true }
            )
        }
        composeRule.onNodeWithText("Ride back the same way").assertIsDisplayed().performClick()
        assertTrue(rodeBack)
    }

    @Test
    fun gpxUriReaderStopsAtMaxBytesAndGpxFileRejectsDoctypeAndEntity() {
        var bytesRead = 0L
        val endless = object : java.io.InputStream() {
            override fun read(): Int {
                bytesRead += 1
                return 'x'.code
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill('x'.code.toByte(), off, off + len)
                bytesRead += len
                return len
            }
        }
        val res = com.clusternav.android.persistence.GpxUriReader.readBoundedStream(endless, maxBytes = 1024)
        assertTrue("Expected TooLarge for oversized GPX stream", res is com.clusternav.android.persistence.GpxReadResult.TooLarge)
        assertTrue("Must stop reading immediately past maxBytes + 1, read=$bytesRead", bytesRead <= 1025L)

        val small = java.io.ByteArrayInputStream("hello".toByteArray(Charsets.UTF_8))
        val ok = com.clusternav.android.persistence.GpxUriReader.readBoundedStream(small, maxBytes = 1024)
        assertTrue(ok is com.clusternav.android.persistence.GpxReadResult.Ok)
        assertEquals("hello", String((ok as com.clusternav.android.persistence.GpxReadResult.Ok).bytes, Charsets.UTF_8))

        val doctype = """<!doctype gpx><gpx version="1.1"></gpx>""".toByteArray(Charsets.UTF_8)
        assertTrue(
            kotlin.runCatching { GPXFile.parse(doctype) }.exceptionOrNull() is GPXFile.Problem.Unreadable
        )
        val entity = """<?xml version="1.0"?><!ENTITY x "y"><gpx version="1.1"></gpx>""".toByteArray(Charsets.UTF_8)
        assertTrue(
            kotlin.runCatching { GPXFile.parse(entity) }.exceptionOrNull() is GPXFile.Problem.Unreadable
        )
    }
}
