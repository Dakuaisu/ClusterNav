package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.OnDeviceEngineFailure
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class SavedRouteRejoinTests {

    @Test
    fun offRouteSavedGpxRerouteRoutesToJoinLineSplicesAndKeepsApproachOnFailure() {
        val dir = createTempDirectory("gpx-rejoin-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), raw, scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val library = RouteLibrary(File(dir, "routes"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            routeLibrary = library
        )

        try {
            // Saved GPX route starts at (28.6000, 77.2000) and heads north to (28.6200, 77.2000).
            val gpxPts = (0..20).map { i -> Coordinate.of(28.6000 + i * 0.0010, 77.2000)!! }
            val gpxXml = GPXExport.route("North Ridge", gpxPts, emptyList(), emptyList())
            val gpxFile = GPXFile.parse(gpxXml.toByteArray(Charsets.UTF_8))
            assertNull(library.add(gpxFile, "North Ridge", clock.wallNowMs))
            val ref = SavedRouteRef(library.routes.value.first().id, reversed = false)

            location.acquire(LocationOwner.PLANNING)
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            // Rider starts ON the line at (28.6000, 77.2000).
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            nav.rideRoute(ref, joinsNearest = false)
            assertEquals(OwnRidePhase.PREVIEW, nav.ui.value.phase)
            nav.startSelectedRoute()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)

            // Rider drifts ~550 m east of the line (near 28.6000, 77.2055) — join.coordinate is on the GPX line (~77.2000),
            // NOT the final destination (28.6200, 77.2000).
            val leadInPts = listOf(
                28.6000 to 77.2055,
                28.6000 to 77.2035,
                28.6000 to 77.2018,
                28.6000 to 77.2000
            )
            raw.lastRequest = null
            raw.handler = { FakeRawRouteEngine.valhallaRouteJson(leadInPts, street = "Link Rd") }
            clock.advance(4.seconds)
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2055, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 4_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()

            // Trigger reroute with blockedRoads empty via reopenBlockedRoads()
            nav.reopenBlockedRoads()
            val deadline1 = System.currentTimeMillis() + 3_000L
            while (raw.lastRequest == null && System.currentTimeMillis() < deadline1) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            val req = raw.lastRequest
            assertNotNull("Expected reroute request to Valhalla", req)
            assertTrue(
                "Off-route saved GPX reroute MUST target the join point near lat 28.600, NOT final destination 28.620; got $req",
                !req!!.contains("28.62")
            )
            // Wait for splice to apply
            val deadline2 = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.activeRouteLine.none { it.longitude > 77.204 } && System.currentTimeMillis() < deadline2) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertTrue(
                "Spliced route must include the final GPX endpoint (28.6200, 77.2000)",
                nav.ui.value.activeRouteLine.any { it.latitude >= 28.619 }
            )

            // Failure to route back to the line must keep the GPX line and set routeApproach
            clock.advance(4.seconds)
            raw.handler = { throw OnDeviceEngineFailure.Engine(442, "no path") }
            nav.reopenBlockedRoads()
            val deadline3 = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.routeError == null && System.currentTimeMillis() < deadline3) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertNotNull("Failed lead-in reroute must set routeApproach back to the GPX line", nav.ui.value.routeApproach)

            // Replacing destination with a non-saved destination clears saved-route metadata
            clock.advance(4.seconds)
            raw.handler = { FakeRawRouteEngine.STRAIGHT_ROUTE_JSON }
            nav.replaceDestinationWhileRiding(
                RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "New Place", provenance = DestinationProvenance.MANUAL)
            )
            val deadline4 = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.destination?.label != "New Place" && System.currentTimeMillis() < deadline4) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertNull("Replacing with non-saved destination must clear routeApproach", nav.ui.value.routeApproach)
            assertNull("Replacing with non-saved destination must clear activeElevation", nav.ui.value.activeElevation)
            assertTrue("Replacing with non-saved destination must clear activeWaypoints", nav.ui.value.activeWaypoints.isEmpty())
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }
}
