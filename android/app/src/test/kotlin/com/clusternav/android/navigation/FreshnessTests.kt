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
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class FreshnessTests {

    private class Harness {
        val ctx: Application = ApplicationProvider.getApplicationContext()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-fresh-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val fakeEngine = FakeRawRouteEngine()
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), fakeEngine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        init {
            shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
            bike.startScan()
            bike.connect(bike.discovered.value.first().id)
        }

        fun sendFix(lat: Double, lon: Double, wallMs: Long = clock.wallNowMs, acc: Float = 8f, speed: Float? = null) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, wallMs, accuracyM = acc, speedMps = speed, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }

        fun startSampleRide() {
            sendFix(28.6000, 77.2000, speed = 0f)
            controller.start()
            controller.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL))
            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(15)
            }
            controller.startSelectedRoute()
        }

        fun close() = controller.shutdown()
    }

    @Test
    fun monotonicAgeExpiresEvenWhenWallClockMovesBackward() {
        val h = Harness()
        h.startSampleRide()
        h.sendFix(28.6001, 77.2000, speed = 0f)
        assertTrue(h.controller.ui.value.directionEligible)

        // Advance monotonic clock by 6 s while rolling wall clock backward by 60 s.
        h.clock.advanceSeconds(6)
        h.clock.correctWall((-60).seconds)
        h.scope.advanceTimeBy(6_000L)
        h.scope.runCurrent()

        assertFalse("Monotonic age 6s must expire even if wall clock stepped backward", h.controller.ui.value.directionEligible)
        h.close()
    }

    @Test
    fun rejectedPreAdmissionSampleDoesNotMakeHealthEligible() {
        val h = Harness()
        h.startSampleRide()
        // Wait 6 s so any initial fix expires; then send a rejected sample (10 s old timestamp).
        h.clock.advanceSeconds(6)
        h.scope.advanceTimeBy(6_000L)
        h.scope.runCurrent()
        assertFalse(h.controller.ui.value.directionEligible)

        // Send a future-timestamped sample (rejected by LocationAdmission as fromTheFuture);
        // wall-clock clamp would have treated it as 0s old (fresh).
        h.sendFix(28.6002, 77.2000, wallMs = h.clock.wallNowMs + 5_000L, acc = 8f, speed = 5f)
        // Wait 1 s and tick.
        h.clock.advanceSeconds(1)
        h.scope.advanceTimeBy(1_000L)
        h.scope.runCurrent()
        assertNull("Rejected sample must not update latestFix", h.location.latestFix.value)
        assertFalse("Rejected sample must not make health eligible", h.controller.ui.value.directionEligible)
        h.close()
    }

    @Test
    fun heldStrayFixUsesMeasurementAtAgeNotNewerReceiptTime() {
        val h = Harness()
        h.startSampleRide()
        // Good on-route fix at t = 0.
        h.sendFix(28.6001, 77.2000, speed = 0f)
        assertTrue(h.controller.ui.value.directionEligible)

        // 4 s later, send ONE stray off-route fix (~150 m east): GuidanceEngine holds the snapshot from t = 0.
        h.clock.advanceSeconds(4)
        h.scope.advanceTimeBy(4_000L)
        h.sendFix(28.6001, 77.2020, speed = 0f)

        // 1.5 s later (total 5.5 s since t=0, only 1.5 s since stray fix!).
        h.clock.advanceMillis(1_500L)
        h.scope.advanceTimeBy(2_000L)
        h.scope.runCurrent()

        assertFalse("Held snapshot measurementAt is 5.5s old so directionEligible must be false", h.controller.ui.value.directionEligible)
        h.close()
    }

    @Test
    fun speedIsForgottenAfterTenSecondsWithoutSpeedReport() {
        val h = Harness()
        h.startSampleRide()
        // On-route fix with speed = 15 m/s at t = 0.
        h.sendFix(28.6001, 77.2000, speed = 15f)
        assertTrue(h.controller.ui.value.directionEligible)
        org.junit.Assert.assertEquals(15.0, h.controller.ui.value.speedMps ?: -1.0, 0.01)

        // Advance in 3 s steps with on-route fixes that have NO speed (null) past 10 s.
        for (i in 1..4) {
            h.clock.advanceSeconds(3)
            h.scope.advanceTimeBy(3_000L)
            h.sendFix(28.6001 + i * 0.0002, 77.2000, speed = null)
            org.junit.Assert.assertEquals("Fix $i measuredAt", (i * 3).seconds, h.location.latestFix.value?.measuredAt?.offset)
            assertNull("Fix $i speed must be null", h.location.latestFix.value?.sample?.cleanSpeed)
            assertTrue("Fix $i must stay eligible", h.controller.ui.value.directionEligible)
        }

        // Now lose GPS for 6 s so estimator runs.
        h.clock.advanceSeconds(6)
        h.scope.advanceTimeBy(6_000L)
        h.scope.runCurrent()

        assertNull("Speed older than 10 s must be forgotten so no estimate is produced", h.controller.ui.value.estimate)
        h.close()
    }

    @Test
    fun stalePositionsOverThirtySecondsAreRejectedForSavedRoutesReplacementsReroutesAndShorterOrder() {
        val ctx: Application = ApplicationProvider.getApplicationContext()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val dir = File(ctx.noBackupFilesDir, "test-stale30-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = dir, catalogueAddress = null, scope = scope)
        var routeCalls = 0
        val engine = FakeRawRouteEngine {
            routeCalls++
            FakeRawRouteEngine.valhallaRouteJson(street = "Main Rd")
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx).apply { update { it.copy(simulationMode = false) } }
        val recovery = RecoveryStore(File(dir, "rec"), isEnabled = { false })
        val routeLibrary = com.clusternav.android.persistence.RouteLibrary(File(dir, "routes"))
        val inbox = com.clusternav.android.persistence.IncomingInbox(File(dir, "inbox"))
        val controller = OwnNavigationController(
            ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope,
            routeLibrary = routeLibrary, incomingInbox = inbox
        )
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 0f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }
        try {
            // Prepare saved route starting ~1.5 km away so a fresh origin triggers lead-in routing & nearestSkips.
            val gpxPts = (0..10).map { i -> Coordinate.of(28.6200 + i * 0.0020, 77.2200)!! }
            routeLibrary.add(com.clusternav.android.persistence.SavedRoute(name = "Far Loop", points = gpxPts, distanceMetres = 2_200.0, createdAtMs = clock.wallNowMs))
            val savedRef = com.clusternav.core.session.SavedRouteRef(routeLibrary.routes.value.first().id, reversed = false)

            // Start an active ride with a fresh fix first.
            sendFix(28.6000, 77.2000)
            controller.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL))
            val d1 = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d1) {
                scope.runCurrent(); Thread.sleep(15)
            }
            controller.startSelectedRoute()

            // Advance 31 s with NO new fix -> position is stale (> 30 s).
            clock.advanceSeconds(31)
            scope.advanceTimeBy(31_000L)
            scope.runCurrent()

            val callsBefore = routeCalls
            // 1. shorterOrder rejects stale default location
            val s1 = RideDestination(coordinate = Coordinate.of(28.6300, 77.2300)!!, label = "S1", provenance = DestinationProvenance.MANUAL)
            val s2 = RideDestination(coordinate = Coordinate.of(28.6010, 77.2010)!!, label = "S2", provenance = DestinationProvenance.MANUAL)
            assertNull("shorterOrder must reject stale (>30s) origin", controller.shorterOrder(listOf(s1, s2), Coordinate.of(28.6400, 77.2400)!!))

            // 2. addStopWhileRiding / replaceDestinationWhileRiding refuse & restore inbox item with 0 router calls
            val item = inbox.add(
                com.clusternav.android.persistence.IncomingItem(text = "x", receivedAtMs = clock.wallNowMs, coordinate = s1.coordinate, label = "S1"),
                clock.wallNowMs
            )
            controller.addStopWhileRiding(s1, inboxItemId = item.id)
            org.junit.Assert.assertEquals(com.clusternav.android.persistence.IncomingStatus.PENDING, inbox.items.value.first { it.id == item.id }.status)
            controller.replaceDestinationWhileRiding(s1, inboxItemId = item.id)
            org.junit.Assert.assertEquals(com.clusternav.android.persistence.IncomingStatus.PENDING, inbox.items.value.first { it.id == item.id }.status)
            controller.blockRoadAhead(500.0)
            controller.reopenBlockedRoads()
            Thread.sleep(50)
            scope.runCurrent()
            org.junit.Assert.assertEquals("Stale (>30s) position must not trigger replacement or block reroute calls", callsBefore, routeCalls)

            // 3. rideRoute rejects stale origin (0 router calls, no nearestSkips, no routeApproach)
            controller.endRide()
            controller.rideRoute(savedRef)
            Thread.sleep(50)
            scope.runCurrent()
            org.junit.Assert.assertEquals("rideRoute must not route from stale (>30s) origin", callsBefore, routeCalls)
            assertNull(controller.ui.value.nearestSkips)
            assertNull(controller.ui.value.routeApproach)

            // 4. Fresh fix allows rideRoute to plan lead-in again.
            location.acquire(com.clusternav.android.location.LocationOwner.RIDE_TAB)
            sendFix(28.6000, 77.2000)
            clock.advanceSeconds(3)
            controller.rideRoute(savedRef)
            val d2 = System.currentTimeMillis() + 3_000L
            while (routeCalls == callsBefore && System.currentTimeMillis() < d2) {
                scope.runCurrent(); Thread.sleep(15)
            }
            assertTrue("Fresh fix must allow rideRoute lead-in routing", routeCalls > callsBefore)
        } finally {
            controller.shutdown()
            dir.deleteRecursively()
        }
    }
}
