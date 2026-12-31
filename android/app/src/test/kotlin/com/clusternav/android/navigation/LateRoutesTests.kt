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
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class LateRoutesTests {

    private class Harness(val engine: FakeRawRouteEngine) {
        val ctx: Application = ApplicationProvider.getApplicationContext()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-late-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        init {
            shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
            bike.startScan()
            bike.connect(bike.discovered.value.first().id)
        }

        fun sendFix(lat: Double, lon: Double, acc: Float = 8f, speed: Float? = 0f) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = acc, speedMps = speed, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }

        fun close() = controller.shutdown()
    }

    @Test
    fun latePreviewResultNeverOverwritesNewerDestinationCandidates() {
        val holdFirst = CountDownLatch(1)
        val firstEntered = CountDownLatch(1)
        var callCount = 0
        val engine = FakeRawRouteEngine { req ->
            callCount++
            if (callCount == 1) {
                firstEntered.countDown()
                holdFirst.await(5, TimeUnit.SECONDS)
                FakeRawRouteEngine.valhallaRouteJson(street = "Stale Street A")
            } else {
                FakeRawRouteEngine.valhallaRouteJson(street = "Current Street B")
            }
        }
        val h = Harness(engine)
        h.sendFix(28.6000, 77.2000)
        h.controller.start()
        val destA = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "A", provenance = DestinationProvenance.MANUAL)
        val destB = RideDestination(coordinate = Coordinate.of(28.6120, 77.2060)!!, label = "B", provenance = DestinationProvenance.MANUAL)

        h.controller.planTo(destA)
        assertTrue(firstEntered.await(2, TimeUnit.SECONDS))

        // While destA is still running on executor, rider plans to destB (and bypasses debounce via clock advance).
        h.clock.advanceSeconds(3)
        h.controller.planTo(destB)
        holdFirst.countDown()

        // Wait for both executor tasks to post callbacks back to TestScope.
        val waitUntil = System.currentTimeMillis() + 1_500L
        while (h.controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < waitUntil) {
            h.scope.runCurrent()
            Thread.sleep(20)
        }
        Thread.sleep(100)
        h.scope.runCurrent()

        assertEquals("B", h.controller.ui.value.destination?.label)
        val cand = h.controller.ui.value.candidates.firstOrNull()
        assertTrue(
            "Expected Current Street B in candidate (got option=${cand?.option?.name}, steps=${cand?.route?.steps?.map { it.road }})",
            cand != null && (cand.option.name == "Current Street B" || cand.route.steps.any { it.road == "Current Street B" })
        )
        assertTrue(
            cand?.route?.steps?.none { it.road == "Stale Street A" } == true && cand.option.name != "Stale Street A"
        )
        h.close()
    }

    @Test
    fun lateRerouteResultNeverResurrectsEndedRide() {
        val holdReroute = CountDownLatch(1)
        val rerouteEntered = CountDownLatch(1)
        var callCount = 0
        val engine = FakeRawRouteEngine {
            callCount++
            if (callCount == 2) {
                rerouteEntered.countDown()
                holdReroute.await(5, TimeUnit.SECONDS)
                FakeRawRouteEngine.valhallaRouteJson(street = "Zombie Route")
            } else {
                FakeRawRouteEngine.valhallaRouteJson(street = "Initial Street")
            }
        }
        val h = Harness(engine)
        h.sendFix(28.6000, 77.2000)
        h.controller.start()
        h.controller.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL))
        val deadline = System.currentTimeMillis() + 3_000L
        while (h.controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
            h.scope.runCurrent()
            Thread.sleep(15)
        }
        h.controller.startSelectedRoute()
        h.sendFix(28.6001, 77.2000)
        h.clock.advanceSeconds(3)
        h.controller.blockRoadAhead(500.0)
        assertTrue(rerouteEntered.await(2, TimeUnit.SECONDS))

        // Rider ends the ride BEFORE the reroute finishes.
        h.controller.endRide()
        holdReroute.countDown()
        Thread.sleep(250)
        h.scope.runCurrent()

        assertEquals(OwnRidePhase.IDLE, h.controller.ui.value.phase)
        assertEquals(null, h.coordinator.session)
        assertNotEquals("Zombie Route", h.controller.ui.value.candidates.firstOrNull()?.route?.steps?.firstOrNull()?.road)
        h.close()
    }
}
