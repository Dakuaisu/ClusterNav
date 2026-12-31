package com.clusternav.android.navigation

import android.app.Application
import android.content.Context
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SavedRouteRef
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class BlockedRoadRerouteTests {

    private val detourPoints = listOf(
        28.6000 to 77.2000,
        28.6000 to 77.2060,
        28.6100 to 77.2060,
        28.6100 to 77.2050
    )

    private class Harness(val engine: FakeRawRouteEngine) {
        val ctx: Application = ApplicationProvider.getApplicationContext()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val spoken = mutableListOf<String>()
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { text, _ -> spoken.add(text) }, stopSink = {})
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-blk-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val routeLibrary = RouteLibrary(File(packsDir, "routes").apply { mkdirs() })
        val controller = OwnNavigationController(
            ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope,
            routeLibrary = routeLibrary
        )
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        init {
            shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
            bike.startScan()
            bike.connect(bike.discovered.value.first().id)
        }

        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 0f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }

        fun startRide() {
            sendFix(28.6000, 77.2000)
            controller.start()
            controller.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL))
            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(15)
            }
            controller.startSelectedRoute()
            sendFix(28.6001, 77.2000)
        }

        fun waitReroute() {
            val deadline = System.currentTimeMillis() + 1_500L
            while (System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(20)
            }
        }

        fun close() = controller.shutdown()
    }

    @Test
    fun picksAlternateRouteThatAvoidsBlockedRoad() {
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            if (calls == 1) {
                FakeRawRouteEngine.valhallaRouteJson(street = "Blocked Janpath")
            } else {
                val blockedJson = FakeRawRouteEngine.valhallaRouteJson(street = "Blocked Janpath")
                val detourJson = FakeRawRouteEngine.valhallaRouteJson(points = detourPoints, street = "Detour East")
                // Wrap as Valhalla response with alternates array.
                blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
            }
        }
        val h = Harness(engine)
        h.startRide()
        h.clock.advanceSeconds(3)
        h.controller.blockRoadAhead(500.0)
        h.waitReroute()
        h.sendFix(28.6001, 77.2000)

        assertEquals("Detour East", h.controller.ui.value.snapshot?.step?.roadText ?: h.controller.ui.value.snapshot?.followingStep?.roadText)
        h.close()
    }

    @Test
    fun reportsErrorAndSpeaksWhenNoRouteAvoidsBlockedRoad() {
        val engine = FakeRawRouteEngine {
            FakeRawRouteEngine.valhallaRouteJson(street = "Always Blocked")
        }
        val h = Harness(engine)
        h.startRide()
        h.spoken.clear()
        h.clock.advanceSeconds(3)
        h.controller.blockRoadAhead(500.0)
        h.waitReroute()

        assertNotNull("Route error must be surfaced when no route avoids the block", h.controller.ui.value.routeError)
        assertTrue(h.controller.ui.value.routeError!!.contains("blocked road", ignoreCase = true))
        assertTrue(h.spoken.any { it.contains("No way round", ignoreCase = true) })
        h.close()
    }

    private fun savedLineGpx(): ByteArray {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><metadata><name>North Track</name></metadata>""")
        sb.append("""<wpt lat="28.6100" lon="77.2000"><name>Fuel</name></wpt>""")
        sb.append("<trk><trkseg>")
        for (i in 0..40) {
            val lat = 28.6000 + i * 0.0005
            sb.append("""<trkpt lat="$lat" lon="77.2000"><ele>${200 + i * 3}</ele></trkpt>""")
        }
        sb.append("</trkseg></trk></gpx>")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    @Test
    fun blockedRoadOnSavedGpxLineRoutesAroundBlockAndSplicesBack() {
        var capturedRequest = ""
        val engine = FakeRawRouteEngine { reqJson ->
            capturedRequest = reqJson
            val blockedJson = FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(
                    28.6000 to 77.2000,
                    28.6020 to 77.2000,
                    28.6040 to 77.2000,
                    28.6060 to 77.2000
                ),
                street = "Blocked North"
            )
            val detourJson = FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(28.6000 to 77.2000, 28.6000 to 77.2060, 28.6060 to 77.2060, 28.6060 to 77.2000),
                street = "Detour East"
            )
            blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
        }
        val h = Harness(engine)
        try {
            val gpx = GPXFile.parse(savedLineGpx())
            assertTrue(h.routeLibrary.add(gpx, "North Track", h.clock.wallNowMs) == null)
            val ref = SavedRouteRef(h.routeLibrary.routes.value.first().id, reversed = false)
            h.controller.start()
            h.sendFix(28.6000, 77.2000)
            h.controller.rideRoute(ref)
            assertEquals(OwnRidePhase.PREVIEW, h.controller.ui.value.phase)
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)
            assertEquals(OwnRidePhase.NAVIGATING, h.controller.ui.value.phase)

            h.clock.advanceSeconds(3)
            h.controller.blockRoadAhead(500.0)
            h.waitReroute()

            assertTrue("Expected router call past block on saved line, got: $capturedRequest", capturedRequest.contains("locations"))
            assertTrue(
                "Detour around blocked road must be spliced onto saved line",
                h.controller.ui.value.activeRouteLine.any { it.longitude > 77.2040 }
            )
            assertTrue(
                "Spliced route must still end at saved line's final point",
                h.controller.ui.value.activeRouteLine.last().latitude > 28.6190
            )
            assertTrue("Saved route must remain attached after detour splice", h.controller.ui.value.activeContext?.savedRoute == ref)
        } finally {
            h.close()
        }
    }

    @Test
    fun replacingDestinationWhileOnSavedGpxLineClearsSavedLineStateAndBlocks() {
        val requests = mutableListOf<String>()
        val engine = FakeRawRouteEngine { reqJson ->
            requests.add(reqJson)
            FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(
                    28.6000 to 77.2000,
                    28.6000 to 77.2060,
                    28.6000 to 77.2130,
                    28.6000 to 77.2200
                ),
                street = "New East Rd"
            )
        }
        val h = Harness(engine)
        try {
            val gpx = GPXFile.parse(savedLineGpx())
            assertTrue(h.routeLibrary.add(gpx, "North Track", h.clock.wallNowMs) == null)
            val ref = SavedRouteRef(h.routeLibrary.routes.value.first().id, reversed = false)
            h.controller.start()
            h.sendFix(28.6000, 77.2000)
            h.controller.rideRoute(ref)
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)
            assertNotNull(h.controller.ui.value.activeElevation)
            assertTrue(h.controller.ui.value.activeWaypoints.isNotEmpty())

            // Block a road while on the saved line, then replace destination.
            h.clock.advanceSeconds(3)
            h.controller.blockRoadAhead(500.0)
            h.waitReroute()
            assertEquals(1, h.controller.ui.value.blockedRoadsCount)

            val newDest = RideDestination(
                coordinate = Coordinate.of(28.6000, 77.2200)!!,
                label = "East Cafe",
                provenance = DestinationProvenance.MANUAL
            )
            h.clock.advanceSeconds(3)
            assertTrue(h.controller.replaceDestinationWhileRiding(newDest) == null)
            h.waitReroute()

            val ui = h.controller.ui.value
            assertEquals("East Cafe", ui.destination?.label)
            assertTrue("savedRoute must be cleared", ui.activeContext?.savedRoute == null)
            assertEquals("blockedRoads must be cleared on new final destination", 0, ui.blockedRoadsCount)
            assertTrue("routeApproach must be cleared", ui.routeApproach == null)
            assertTrue("activeElevation must be cleared", ui.activeElevation == null)
            assertTrue("activeWaypoints must be cleared", ui.activeWaypoints.isEmpty())
            assertTrue("routeBack must be cleared", ui.routeBack == null)
            assertTrue(
                "New destination line must not end at old saved line",
                ui.activeRouteLine.last().longitude > 77.2150
            )
            assertTrue(
                "Replacement request for a new destination must not inherit old blocked roads",
                requests.lastOrNull()?.contains("exclude_locations") != true
            )
            // Sending a fix near the old saved line must NOT snap back onto the saved GPX route.
            h.clock.advanceSeconds(1)
            h.sendFix(28.6020, 77.2000)
            assertTrue("savedRoute must stay cleared after fix near old line", h.controller.ui.value.activeContext?.savedRoute == null)
            assertTrue(
                "Active route must still target new destination, not old saved line",
                h.controller.ui.value.activeRouteLine.last().longitude > 77.2150
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun recoveredSavedGpxRideAvoidsBlockedRoadAndReportsErrorWhenNoDetour() {
        val requests = mutableListOf<String>()
        var provideDetour = true
        val engine = FakeRawRouteEngine { reqJson ->
            requests.add(reqJson)
            val blockedJson = FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(28.6000 to 77.2000, 28.6020 to 77.2000, 28.6040 to 77.2000, 28.6060 to 77.2000),
                street = "Blocked North"
            )
            if (provideDetour) {
                val detourJson = FakeRawRouteEngine.valhallaRouteJson(
                    points = listOf(28.6000 to 77.2000, 28.6000 to 77.2060, 28.6060 to 77.2060, 28.6060 to 77.2000),
                    street = "Detour East"
                )
                blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
            } else {
                blockedJson
            }
        }
        val h = Harness(engine)
        try {
            val gpx = GPXFile.parse(savedLineGpx())
            assertTrue(h.routeLibrary.add(gpx, "North Track", h.clock.wallNowMs) == null)
            val ref = SavedRouteRef(h.routeLibrary.routes.value.first().id, reversed = false)
            h.controller.start()
            h.sendFix(28.6000, 77.2000)
            h.controller.rideRoute(ref)
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)

            val ctx = h.controller.ui.value.activeContext!!
            h.clock.advanceSeconds(3)
            h.controller.blockRoadAhead(400.0)
            h.waitReroute()
            assertTrue(h.controller.ui.value.blockedRoadsCount >= 1)

            // Simulate process death & restart: recover via real RecoveryStore + HeldRoutes -> resumeRecoveryOffer().
            val recStore = RecoveryStore(File(h.packsDir, "rec-gpx"), isEnabled = { true })
            val held = com.clusternav.android.persistence.HeldRoutes(File(h.packsDir, "held-gpx"), isEnabled = { true })
            val block = com.clusternav.core.routing.BlockedRoad.of(
                listOf(
                    Coordinate.of(28.6010, 77.2000)!!,
                    Coordinate.of(28.6030, 77.2000)!!,
                    Coordinate.of(28.6050, 77.2000)!!
                )
            )!!
            recStore.recordCommitted(ctx, startedAtMs = h.clock.wallNowMs - 60_000L, nowMs = h.clock.wallNowMs)
            held.holdActive(ctx.id, h.controller.ui.value.activeRouteLine, listOf(block), h.clock.wallNowMs)
            val recovered = OwnNavigationController(
                h.ctx, h.clock, h.location, h.router, h.packStore, h.coordinator, h.bike, h.settings, recStore, h.voice, h.scope,
                routeLibrary = h.routeLibrary,
                heldRoutes = held
            )
            try {
                val reqsBefore = requests.size
                h.clock.advanceSeconds(3)
                recovered.resumeRecoveryOffer()
                h.waitReroute()
                assertTrue("Recovered GPX ride must route around preserved block", requests.size > reqsBefore)
                assertTrue(
                    "Recovered GPX preview must avoid the blocked road (detour east), got ${recovered.ui.value.selectedCandidate?.line?.take(5)}",
                    recovered.ui.value.selectedCandidate?.line?.any { it.longitude > 77.2040 } == true
                )

                // When no detour avoids the block, recovery must surface Blocked error instead of silent approach through block.
                provideDetour = false
                h.clock.advanceSeconds(3)
                recovered.rideRoute(ref, joinsNearest = true, overrideContext = ctx, preserveBlockedRoads = true)
                h.waitReroute()
                assertNotNull("Expected routeError when recovered GPX has no detour around block", recovered.ui.value.routeError)
                assertTrue(
                    "Expected blocked road message, got: ${recovered.ui.value.routeError}",
                    recovered.ui.value.routeError!!.contains("blocked", ignoreCase = true)
                )
            } finally {
                recovered.shutdown()
            }
        } finally {
            h.close()
        }
    }

    @Test
    fun rerouteAfterPassingBlockRejoinsSavedGpxLineInsteadOfDroppingIt() {
        val requests = mutableListOf<String>()
        val engine = FakeRawRouteEngine { reqJson ->
            requests.add(reqJson)
            val call = requests.size
            if (call == 1) {
                val blockedJson = FakeRawRouteEngine.valhallaRouteJson(
                    points = listOf(28.6000 to 77.2000, 28.6020 to 77.2000, 28.6040 to 77.2000, 28.6060 to 77.2000),
                    street = "Blocked North"
                )
                val detourJson = FakeRawRouteEngine.valhallaRouteJson(
                    points = listOf(28.6000 to 77.2000, 28.6000 to 77.2060, 28.6060 to 77.2060, 28.6060 to 77.2000),
                    street = "Detour East"
                )
                blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
            } else {
                FakeRawRouteEngine.valhallaRouteJson(
                    points = listOf(28.6120 to 77.2055, 28.6120 to 77.2035, 28.6120 to 77.2018, 28.6120 to 77.2000),
                    street = "Link Back Rd"
                )
            }
        }
        val h = Harness(engine)
        try {
            val gpx = GPXFile.parse(savedLineGpx())
            assertTrue(h.routeLibrary.add(gpx, "North Track", h.clock.wallNowMs) == null)
            val ref = SavedRouteRef(h.routeLibrary.routes.value.first().id, reversed = false)
            h.controller.start()
            h.sendFix(28.6000, 77.2000)
            h.controller.rideRoute(ref)
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)

            h.clock.advanceSeconds(3)
            h.controller.blockRoadAhead(400.0)
            h.waitReroute()
            assertEquals(1, h.controller.ui.value.blockedRoadsCount)

            // Move well past the block (off-line to the east at 28.6120, 77.2055) in realistic steps.
            h.clock.advanceSeconds(30)
            h.sendFix(28.6060, 77.2060)
            h.clock.advanceSeconds(30)
            h.sendFix(28.6060, 77.2000)
            h.clock.advanceSeconds(30)
            h.sendFix(28.6100, 77.2000)
            h.clock.advanceSeconds(30)
            h.sendFix(28.6120, 77.2055)
            val beforeRejoin = requests.size
            h.clock.advanceSeconds(4)
            h.sendFix(28.6121, 77.2055)
            h.clock.advanceSeconds(4)
            h.sendFix(28.6122, 77.2055)
            h.clock.advanceSeconds(4)
            h.sendFix(28.6123, 77.2055)
            h.waitReroute()

            assertTrue("Expected off-route reroute after passing block", requests.size > beforeRejoin)
            val rejoinReq = requests.last()
            assertTrue(
                "Post-block reroute must target the saved GPX line near 28.612, NOT final 28.620; got $rejoinReq",
                !rejoinReq.contains("28.62")
            )
            assertEquals("Saved route must NOT be dropped after passing a block", ref, h.controller.ui.value.activeContext?.savedRoute)
            assertTrue(
                "Spliced route must still end at the saved line endpoint (28.6200)",
                h.controller.ui.value.activeRouteLine.last().latitude > 28.6190
            )
        } finally {
            h.close()
        }
    }
}
