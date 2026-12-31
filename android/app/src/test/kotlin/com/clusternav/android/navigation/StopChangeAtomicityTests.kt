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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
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

    @Test
    fun continueAfterStopsBeginsFreshSessionKeepsRideIdAndRecordingAndFinishesOneSummary() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        location.start()
        val packsDir = kotlin.io.path.createTempDirectory("cont-stops-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)

        val stop1Coord = Coordinate.of(28.6050, 77.2000)!!
        val stop2Coord = Coordinate.of(28.6050, 77.2050)!!
        val finalCoord = Coordinate.of(28.6100, 77.2050)!!
        val engine = FakeRawRouteEngine { reqJson ->
            val latMatch = Regex(""""lat":([0-9.]+)""").findAll(reqJson).toList()
            val lonMatch = Regex(""""lon":([0-9.]+)""").findAll(reqJson).toList()
            val from = latMatch.first().groupValues[1].toDouble() to lonMatch.first().groupValues[1].toDouble()
            val to = latMatch.last().groupValues[1].toDouble() to lonMatch.last().groupValues[1].toDouble()
            val mid = ((from.first + to.first) / 2.0) to ((from.second + to.second) / 2.0)
            val near = ((from.first * 0.2) + (to.first * 0.8)) to ((from.second * 0.2) + (to.second * 0.8))
            FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(from, mid, near, to),
                street = "Leg Road"
            )
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { true })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        var startedCount = 0
        var startedId: com.clusternav.core.session.RideId? = null
        var completedId: com.clusternav.core.session.RideId? = null
        var completedCount = 0
        controller.onRideStarted = { rc -> startedCount += 1; startedId = rc.id }
        controller.onRideCompleted = { rc, _, _ -> completedCount += 1; completedId = rc.id }

        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 5f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }
        fun waitCandidates() {
            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                scope.runCurrent(); Thread.sleep(15)
            }
        }
        fun waitPhase(target: OwnRidePhase) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.phase != target && System.currentTimeMillis() < deadline) {
                scope.runCurrent(); Thread.sleep(15)
            }
        }

        val stop1 = RideDestination(coordinate = stop1Coord, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
        val stop2 = RideDestination(coordinate = stop2Coord, label = "Stop 2", provenance = DestinationProvenance.MANUAL)
        val finalDest = RideDestination(coordinate = finalCoord, label = "Final", provenance = DestinationProvenance.MANUAL)
        sendFix(28.6000, 77.2000)
        controller.start()
        controller.planTo(finalDest, stops = listOf(stop1, stop2))
        waitCandidates()
        controller.startSelectedRoute()
        val rideId = controller.ui.value.activeContext!!.id
        assertEquals(1, startedCount)
        assertEquals(rideId, startedId)

        // Arrive at Stop 1 (ride along segment within searchAheadMetres = 400 m)
        clock.advanceSeconds(10)
        sendFix(28.6025, 77.2000)
        clock.advanceSeconds(10)
        sendFix(stop1Coord.latitude, stop1Coord.longitude)
        assertEquals(OwnRidePhase.AT_STOP, controller.ui.value.phase)
        assertNull(coordinator.session)

        // Continue to Stop 2 -> MUST begin a new coordinator session and emit Guidance!
        val rejBeforeLeg2 = coordinator.rejectedSnapshots
        clock.advanceSeconds(3)
        controller.continueFromStop()
        waitPhase(OwnRidePhase.NAVIGATING)
        assertNotNull("Continue from Stop 1 must begin a coordinator session", coordinator.session)
        assertEquals(rideId, controller.ui.value.activeContext!!.id)
        assertEquals(1, startedCount)
        clock.advanceSeconds(10)
        sendFix(28.6050, 77.2020)
        assertTrue("Dashboard must receive Guidance on leg 2, got ${coordinator.intent}", coordinator.intent is DashboardIntent.Guidance)
        assertEquals("No snapshots should be rejected on leg 2", rejBeforeLeg2, coordinator.rejectedSnapshots)

        // Arrive at Stop 2
        clock.advanceSeconds(10)
        sendFix(stop2Coord.latitude, stop2Coord.longitude)
        assertEquals(OwnRidePhase.AT_STOP, controller.ui.value.phase)
        val rejBeforeLeg3 = coordinator.rejectedSnapshots

        // Continue to Final -> MUST begin a new coordinator session and finish one summary!
        clock.advanceSeconds(3)
        controller.continueFromStop()
        waitPhase(OwnRidePhase.NAVIGATING)
        assertNotNull("Continue from Stop 2 must begin a coordinator session", coordinator.session)
        clock.advanceSeconds(10)
        sendFix(28.6070, 77.2050)
        assertTrue("Dashboard must receive Guidance on leg 3, got ${coordinator.intent}", coordinator.intent is DashboardIntent.Guidance)
        assertEquals("No snapshots should be rejected on leg 3", rejBeforeLeg3, coordinator.rejectedSnapshots)

        clock.advanceSeconds(10)
        sendFix(finalCoord.latitude, finalCoord.longitude)
        assertEquals(OwnRidePhase.ARRIVED, controller.ui.value.phase)
        assertEquals(1, completedCount)
        assertEquals(rideId, completedId)
        assertEquals(1, startedCount)
        controller.endRide()
        controller.shutdown()
    }

    @Test
    fun recoveredAtStopContinueBeginsSessionStartsForegroundServiceAndKeepsRideId() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        location.start()
        val packsDir = kotlin.io.path.createTempDirectory("rec-stop-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)

        val stopCoord = Coordinate.of(28.6050, 77.2000)!!
        val finalCoord = Coordinate.of(28.6100, 77.2050)!!
        val engine = FakeRawRouteEngine {
            FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(28.6050 to 77.2000, 28.6070 to 77.2020, 28.6090 to 77.2040, 28.6100 to 77.2050),
                street = "Final Leg Rd"
            )
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { true })
        val origId = com.clusternav.core.session.RideId()
        val origStartMs = clock.wallNowMs - 120_000L
        val atStopCtx = com.clusternav.core.session.RideContext.of(
            id = origId,
            itinerary = com.clusternav.core.session.Itinerary(
                final = RideDestination(coordinate = finalCoord, label = "Final", provenance = DestinationProvenance.MANUAL),
                stops = listOf(RideDestination(coordinate = stopCoord, label = "Stop 1", provenance = DestinationProvenance.MANUAL))
            ),
            phase = LegPhase.AT_STOP
        )!!
        recovery.recordCommitted(atStopCtx, origStartMs, clock.wallNowMs - 5_000L)

        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        var resumed: Pair<com.clusternav.core.session.RideId, Long>? = null
        controller.onRideResumed = { rc, started -> resumed = rc.id to started }
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        (ctx as? com.clusternav.android.ClusterNavApplication)?.container?.isAppInForeground = true
        lm.simulateLocation(makeGpsLocation(stopCoord.latitude, stopCoord.longitude, clock.wallNowMs, accuracyM = 8f, speedMps = 0f))
        shadowOf(android.os.Looper.getMainLooper()).idle()

        controller.resumeRecoveryOffer()
        assertEquals(OwnRidePhase.AT_STOP, controller.ui.value.phase)
        assertEquals(origId to origStartMs, resumed)
        shadowOf(ctx).clearStartedServices()

        clock.advanceSeconds(3)
        controller.continueFromStop()
        val deadline = System.currentTimeMillis() + 3_000L
        while (controller.ui.value.phase != OwnRidePhase.NAVIGATING && System.currentTimeMillis() < deadline) {
            scope.runCurrent(); Thread.sleep(15)
        }
        assertEquals(OwnRidePhase.NAVIGATING, controller.ui.value.phase)
        assertEquals(origId, controller.ui.value.activeContext!!.id)
        assertNotNull("Recovered AT_STOP continue must begin a coordinator session", coordinator.session)
        val startedSvc = shadowOf(ctx).nextStartedService
        assertNotNull("Recovered AT_STOP continue must start RideForegroundService", startedSvc)
        assertEquals(com.clusternav.android.service.RideForegroundService.ACTION_START, startedSvc.action)

        clock.advanceSeconds(2)
        val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
        lm.simulateLocation(makeGpsLocation(28.6060, 77.2010, clock.wallNowMs, accuracyM = 8f, speedMps = 5f, elapsedNanos = elapsedNanos))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Dashboard must receive Guidance after recovered AT_STOP continue, got ${coordinator.intent}", coordinator.intent is DashboardIntent.Guidance)
        controller.endRide()
        controller.shutdown()
    }

    @Test
    fun replacementsAndSimulationContinueKeepGuidanceActive() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        location.start()
        val packsDir = kotlin.io.path.createTempDirectory("rep-sess-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val engine = FakeRawRouteEngine()
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { true })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 5f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }
        sendFix(28.6000, 77.2000)
        controller.start()
        controller.planTo(
            RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Final", provenance = DestinationProvenance.MANUAL),
            stops = listOf(RideDestination(coordinate = Coordinate.of(28.6050, 77.2000)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL))
        )
        val d1 = System.currentTimeMillis() + 3_000L
        while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d1) { scope.runCurrent(); Thread.sleep(15) }
        controller.startSelectedRoute()
        val s1 = coordinator.session
        val rej = coordinator.rejectedSnapshots

        // skipStop starts a fresh session and still guides cleanly
        clock.advanceSeconds(3)
        controller.skipStop()
        Thread.sleep(200); scope.runCurrent()
        assertNotNull(coordinator.session)
        assertNotEquals(s1, coordinator.session)
        clock.advanceSeconds(2)
        sendFix(28.6010, 77.2000)
        assertTrue(coordinator.intent is DashboardIntent.Guidance)
        assertEquals(rej, coordinator.rejectedSnapshots)

        // addStopWhileRiding starts a fresh session and still guides cleanly
        clock.advanceSeconds(3)
        controller.addStopWhileRiding(RideDestination(coordinate = Coordinate.of(28.6050, 77.2020)!!, label = "Added", provenance = DestinationProvenance.MANUAL))
        Thread.sleep(200); scope.runCurrent()
        clock.advanceSeconds(2)
        sendFix(28.6015, 77.2000)
        assertTrue(coordinator.intent is DashboardIntent.Guidance)
        assertEquals(rej, coordinator.rejectedSnapshots)

        // replaceDestinationWhileRiding starts a fresh session and still guides cleanly
        clock.advanceSeconds(3)
        controller.replaceDestinationWhileRiding(RideDestination(coordinate = Coordinate.of(28.6120, 77.2060)!!, label = "New Final", provenance = DestinationProvenance.MANUAL))
        Thread.sleep(200); scope.runCurrent()
        clock.advanceSeconds(2)
        sendFix(28.6020, 77.2000)
        assertTrue(coordinator.intent is DashboardIntent.Guidance)
        assertEquals(rej, coordinator.rejectedSnapshots)
        controller.endRide()
        controller.shutdown()
    }

    @Test
    fun replacementClearsStaleRouteErrorBeforeEvaluatingHealth() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-health-err-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        var failNext = false
        val engine = FakeRawRouteEngine {
            if (failNext) throw OnDeviceEngineFailure.Engine(442, "no path")
            FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(28.6000 to 77.2000, 28.6030 to 77.2000, 28.6060 to 77.2000, 28.6100 to 77.2000)
            )
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx).apply { update { it.copy(simulationMode = false) } }
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 0f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }
        try {
            sendFix(28.6000, 77.2000)
            controller.start()
            controller.planTo(
                RideDestination(coordinate = Coordinate.of(28.6100, 77.2000)!!, label = "Final", provenance = DestinationProvenance.MANUAL),
                stops = listOf(RideDestination(coordinate = Coordinate.of(28.6050, 77.2000)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL))
            )
            val d1 = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d1) { scope.runCurrent(); Thread.sleep(15) }
            controller.startSelectedRoute()
            sendFix(28.6001, 77.2000)

            // Trigger a failed reroute so routeError is non-null.
            failNext = true
            clock.advanceSeconds(3)
            controller.skipStop()
            val d2 = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.routeError == null && System.currentTimeMillis() < d2) { scope.runCurrent(); Thread.sleep(15) }
            assertNotNull(controller.ui.value.routeError)

            // Now replacement succeeds: health immediately after beginNavigationWithRoute must NOT carry the old routeError!
            failNext = false
            clock.advanceSeconds(3)
            controller.skipStop()
            val d3 = System.currentTimeMillis() + 3_000L
            while (controller.ui.value.routeError != null && System.currentTimeMillis() < d3) { scope.runCurrent(); Thread.sleep(15) }
            assertNull(controller.ui.value.routeError)
            assertTrue(
                "Health after successful replacement must NOT carry stale routeError, got items=${controller.ui.value.health?.items}",
                controller.ui.value.health?.items?.none { it.kind == com.clusternav.core.session.RideHealth.Kind.ROUTE } == true
            )
        } finally {
            controller.endRide()
            controller.shutdown()
        }
    }
}
