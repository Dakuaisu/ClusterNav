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
import com.clusternav.core.routing.OnDeviceEngineFailure
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.LegPhase
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.DashboardIntent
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
class StopChangeAtomicityTests {

    @Test
    fun failedStopChangesKeepActiveContextAndRecoveryStoreIntact() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)
        var voiceStopped = 0
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = { voiceStopped += 1 })
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock)
        val packsDir = File(ctx.noBackupFilesDir, "test-stop-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        var failNext = false
        val engine = FakeRawRouteEngine {
            if (failNext) throw OnDeviceEngineFailure.Engine(442, "no path")
            FakeRawRouteEngine.valhallaRouteJson()
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { true })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 0f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }

        val stop1 = RideDestination(coordinate = Coordinate.of(28.6050, 77.2020)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
        val finalDest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Final", provenance = DestinationProvenance.MANUAL)
        sendFix(28.6000, 77.2000)
        controller.start()
        controller.planTo(finalDest, stops = listOf(stop1))
        val deadline = System.currentTimeMillis() + 3_000L
        while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
            scope.runCurrent()
            Thread.sleep(15)
        }
        controller.startSelectedRoute()
        sendFix(28.6001, 77.2000)
        assertEquals(listOf("Stop 1"), controller.ui.value.stops.map { it.label })

        // Now router fails: skipStop and addStopWhileRiding must NOT mutate context OR recovery!
        failNext = true
        clock.advanceSeconds(3)
        controller.skipStop()
        Thread.sleep(200)
        scope.runCurrent()
        assertEquals("Failed skipStop must keep Stop 1 in UI", listOf("Stop 1"), controller.ui.value.stops.map { it.label })
        assertEquals("Failed skipStop must keep Stop 1 in recovery", listOf("Stop 1"), recovery.load().lastCommitted?.context?.itinerary?.stops?.map { it.label })
        assertEquals(LegPhase.TO_STOP, controller.ui.value.activeContext?.phase)
        assertNotNull(controller.ui.value.routeError)

        val extraStop = RideDestination(coordinate = Coordinate.of(28.6030, 77.2010)!!, label = "Extra", provenance = DestinationProvenance.MANUAL)
        clock.advanceSeconds(3)
        controller.addStopWhileRiding(extraStop)
        Thread.sleep(200)
        scope.runCurrent()
        assertEquals("Failed addStop must keep stops unchanged", listOf("Stop 1"), controller.ui.value.stops.map { it.label })
        assertEquals("Failed addStop must keep recovery unchanged", listOf("Stop 1"), recovery.load().lastCommitted?.context?.itinerary?.stops?.map { it.label })

        // Now router succeeds: skipStop commits route + UI + recovery together, clearing stale turn/health/voice without GPS!
        val stoppedBefore = voiceStopped
        failNext = false
        clock.advanceSeconds(3)
        controller.skipStop()
        Thread.sleep(250)
        scope.runCurrent()
        assertTrue(controller.ui.value.stops.isEmpty())
        assertTrue(recovery.load().lastCommitted?.context?.itinerary?.stops.orEmpty().isEmpty())
        assertEquals(LegPhase.TO_FINAL, controller.ui.value.activeContext?.phase)
        assertEquals("Old snapshot must be cleared until fresh GPS arrives on the new route", null, controller.ui.value.snapshot)
        assertEquals("Old eligibleStep must be cleared on route change", null, controller.ui.value.eligibleStep)
        assertEquals("Old estimate must be cleared on route change", null, controller.ui.value.estimate)
        assertEquals("Old sharpBend must be cleared on route change", null, controller.ui.value.sharpBend)
        assertEquals(false, controller.ui.value.health?.directionEligible)
        assertTrue("Dashboard intent must clear on route change", coordinator.intent is DashboardIntent.Clear)
        assertTrue("Voice must reset/stop old route speech on route change", voiceStopped > stoppedBefore)
        controller.shutdown()
    }
}
