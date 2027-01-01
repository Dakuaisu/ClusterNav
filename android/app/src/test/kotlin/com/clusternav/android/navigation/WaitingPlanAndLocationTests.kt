package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.Location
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
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WaitingPlanAndLocationTests {

    @Test
    fun waitingPlanClearsOnCancelProposeFreeRideAndDemo() {
        val dir = createTempDirectory("waiting-plan-").toFile()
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
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L

        try {
            // 1. Cancel clears waitingPlan and releases PLANNING
            nav.planTo(dest)
            assertTrue(location.activeOwners.contains(LocationOwner.PLANNING))
            nav.cancelDestination()
            assertFalse("cancelDestination must release PLANNING", location.activeOwners.contains(LocationOwner.PLANNING))
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals("Cancelled waiting plan must NOT fire on later fix", OwnRidePhase.IDLE, nav.ui.value.phase)
            assertNull(raw.lastRequest)

            // 2. Propose clears waitingPlan so a new fix does not hijack confirmation
            clock.advance(40.seconds)
            nav.planTo(dest)
            nav.propose(Coordinate.of(28.6200, 77.2100)!!, "Park")
            assertFalse("propose must release PLANNING", location.activeOwners.contains(LocationOwner.PLANNING))
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 40_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(OwnRidePhase.CONFIRMING, nav.ui.value.phase)
            assertEquals("Park", nav.ui.value.pendingDestination?.label)

            // 3. Free ride clears waitingPlan
            clock.advance(40.seconds)
            nav.planTo(dest)
            nav.startFreeRide()
            assertEquals(OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            assertFalse(location.activeOwners.contains(LocationOwner.PLANNING))
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 80_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals("Waiting plan must NOT hijack FREE_RIDE", OwnRidePhase.FREE_RIDE, nav.ui.value.phase)
            nav.endRide()

            // 4. Simulation demo clears waitingPlan
            clock.advance(40.seconds)
            nav.planTo(dest)
            nav.startSimulationRide()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)
            assertTrue(nav.ui.value.isSimulating)
            assertFalse(location.activeOwners.contains(LocationOwner.PLANNING))
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleFixOlderThan30SecondsIsRejectedForPlanning() {
        val dir = createTempDirectory("stale-plan-").toFile()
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
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        try {
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            location.acquire(LocationOwner.RIDE_TAB)
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            // Advance 31 seconds so the cached fix is stale.
            clock.advance(31.seconds)
            nav.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL))
            scope.runCurrent()
            assertNull("Must NOT plan from a fix older than 30 s", raw.lastRequest)
            assertTrue(nav.ui.value.candidates.isEmpty())
            assertTrue(nav.ui.value.routeError?.contains("GPS") == true)
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun locationSourceRecoversWhenGpsTurnsOnSupportsNetworkFallbackAndDelivers75mSamples() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        lm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)

        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val samples = mutableListOf<Double>()
        val admitted = mutableListOf<Double>()
        location.addSampleListener { samples.add(it.horizontalAccuracy) }
        location.addAdmittedFixListener { admitted.add(it.sample.horizontalAccuracy) }

        // Acquire while GPS is off -> must NOT permanently lock out updates
        location.acquire(LocationOwner.PLANNING)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        app.sendBroadcast(Intent(LocationManager.PROVIDERS_CHANGED_ACTION))
        shadowOf(Looper.getMainLooper()).idle()

        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        // 10 s old 75 m fix is rejected by LocationAdmission (5 s max age) but MUST still reach sampleListeners (30 s / 150 m).
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs - 10_000L, accuracyM = 75f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("75 m 10 s fix must reach sampleListeners after GPS turns on", listOf(75.0), samples)
        assertTrue("10 s old fix must NOT be admitted for turn guidance", admitted.isEmpty())

        // Network fallback works when requested via start(includeNetworkFallback = true)
        location.stop()
        location.release(LocationOwner.PLANNING)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        lm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        location.start(includeNetworkFallback = true)
        clock.advance(2.seconds)
        val netLoc = Location(LocationManager.NETWORK_PROVIDER).apply {
            latitude = 28.6010
            longitude = 77.2010
            time = clock.wallNowMs
            elapsedRealtimeNanos = baseNanos + 2_000_000_000L
            accuracy = 60f
        }
        lm.simulateLocation(netLoc)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Expected network fallback sample", 2, samples.size)
        location.stop()
    }

    @Test
    fun hidingRideTabReleasesRideAndPlanningGpsAndPlanningReleasesOnceOriginFound() {
        val dir = createTempDirectory("tab-gps-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        try {
            nav.setRideTabVisible(true)
            assertTrue(location.activeOwners.contains(LocationOwner.RIDE_TAB))
            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
            nav.planTo(dest)
            assertTrue("Waiting for GPS should hold PLANNING while Ride tab is visible", location.activeOwners.contains(LocationOwner.PLANNING))

            // Hiding Ride tab (Settings overlay or another tab) releases both RIDE_TAB and PLANNING.
            nav.setRideTabVisible(false)
            assertFalse("Hidden Ride tab must release RIDE_TAB", location.activeOwners.contains(LocationOwner.RIDE_TAB))
            assertFalse("Hidden Ride tab must release PLANNING", location.activeOwners.contains(LocationOwner.PLANNING))

            // Returning to Ride tab re-acquires PLANNING because waitingPlan is still pending.
            nav.setRideTabVisible(true)
            assertTrue(location.activeOwners.contains(LocationOwner.RIDE_TAB))
            assertTrue(location.activeOwners.contains(LocationOwner.PLANNING))

            // Once an origin fix arrives and route planning runs, PLANNING must be released.
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertFalse("PLANNING must be released once origin fix is obtained", location.activeOwners.contains(LocationOwner.PLANNING))
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun waitingPlaceIsConsumedWhenRidingAfterChangingPreferencesOrStyleOrStopsInPreview() {
        val dir = createTempDirectory("inbox-pref-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), raw, scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val inbox = com.clusternav.android.persistence.IncomingInbox(File(dir, "inbox"))
        val nav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            incomingInbox = inbox
        )
        try {
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            location.acquire(LocationOwner.RIDE_TAB)
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.SHARED)
            val inboxItem = inbox.add(
                com.clusternav.android.persistence.IncomingItem(
                    text = "fort",
                    receivedAtMs = clock.wallNowMs,
                    coordinate = dest.coordinate,
                    label = dest.label,
                    provenance = dest.provenance
                ),
                nowMs = clock.wallNowMs
            )
            inbox.setStatus(inboxItem.id, com.clusternav.android.persistence.IncomingStatus.RESERVED)

            fun waitCandidates() {
                val deadline = System.currentTimeMillis() + 3_000L
                while (nav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                    scope.runCurrent()
                    Thread.sleep(15)
                }
            }

            nav.planTo(dest, inboxItemId = inboxItem.id)
            waitCandidates()
            assertEquals(OwnRidePhase.PREVIEW, nav.ui.value.phase)
            val originalRideId = nav.ui.value.activeContext?.id

            // Changing route preference, style, and stops in preview must keep the waiting place attached.
            clock.advance(3.seconds)
            nav.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            waitCandidates()
            assertEquals(originalRideId, nav.ui.value.activeContext?.id)
            assertEquals(
                "Changing route preferences must not revert inbox item to PENDING",
                com.clusternav.android.persistence.IncomingStatus.RESERVED,
                inbox.items.value.first { it.id == inboxItem.id }.status
            )

            clock.advance(3.seconds)
            nav.updateRouteStyle(com.clusternav.core.routing.RouteCurviness.TWISTY, prefersPaved = true)
            waitCandidates()
            assertEquals(originalRideId, nav.ui.value.activeContext?.id)

            clock.advance(3.seconds)
            val stop = RideDestination(coordinate = Coordinate.of(28.6050, 77.2025)!!, label = "Cafe", provenance = DestinationProvenance.MANUAL)
            nav.changeStops(listOf(stop))
            waitCandidates()
            assertEquals(originalRideId, nav.ui.value.activeContext?.id)
            assertTrue(nav.ui.value.candidates.isNotEmpty())

            nav.startSelectedRoute()
            scope.runCurrent()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)
            assertTrue(
                "Waiting place must be removed from inbox once ridden",
                inbox.items.value.none { it.id == inboxItem.id }
            )
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun changingRouteStyleBehindSettingsDoesNotTurnGpsBackOn() {
        val dir = createTempDirectory("settings-gps-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        try {
            nav.setRideTabVisible(true)
            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
            nav.planTo(dest)
            assertEquals(OwnRidePhase.PREVIEW, nav.ui.value.phase)
            assertTrue(location.activeOwners.contains(LocationOwner.PLANNING))

            // Open Settings (Ride tab hidden) -> GPS owners must drop to empty.
            nav.setRideTabVisible(false)
            assertTrue("Expected no GPS owners while Settings is open, got ${location.activeOwners}", location.activeOwners.isEmpty())

            nav.updateRouteStyle(com.clusternav.core.routing.RouteCurviness.TWISTY, prefersPaved = true)
            assertTrue("updateRouteStyle behind Settings must not turn GPS back on: ${location.activeOwners}", location.activeOwners.isEmpty())

            nav.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            assertTrue("updateRoutePreferences behind Settings must not turn GPS back on: ${location.activeOwners}", location.activeOwners.isEmpty())

            // Closing Settings re-acquires RIDE_TAB and PLANNING because waitingPlan is pending.
            nav.setRideTabVisible(true)
            assertTrue(location.activeOwners.contains(LocationOwner.RIDE_TAB))
            assertTrue(location.activeOwners.contains(LocationOwner.PLANNING))
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }
}
