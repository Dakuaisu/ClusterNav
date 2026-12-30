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
        val location = AndroidLocationSource(ctx, clock)
        val packsDir = File(ctx.noBackupFilesDir, "test-blk-${System.nanoTime()}").apply { mkdirs() }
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
}
