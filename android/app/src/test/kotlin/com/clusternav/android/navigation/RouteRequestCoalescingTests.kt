package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.ui.settings.RideSettingsScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.LegPhase
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class RouteRequestCoalescingTests {

    @get:Rule
    val composeRule = createComposeRule()

    private class Harness(engine: FakeRawRouteEngine) {
        val ctx: Application = ApplicationProvider.getApplicationContext()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {})
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-gate-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val routeGate = com.clusternav.core.routing.RouteRequestGate(
            policy = com.clusternav.core.routing.RouteRequestPolicy.Unmetered,
            store = com.clusternav.core.routing.InMemoryUsageCounterStore(),
            clock = clock
        )
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope, routeGate = routeGate)
        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)

        init {
            shadowOf(ctx).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            settings.update { it.copy(avoidTolls = false, avoidHighways = false, simulationMode = false) }
            bike.startScan()
            bike.connect(bike.discovered.value.first().id)
        }

        fun sendFix(lat: Double, lon: Double) {
            val elapsedNanos = 10_000_000_000L + clock.now.offset.inWholeNanoseconds
            lm.simulateLocation(makeGpsLocation(lat, lon, clock.wallNowMs, accuracyM = 8f, speedMps = 0f, elapsedNanos = elapsedNanos))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
        }

        fun waitFor(predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (!predicate() && System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(15)
            }
        }

        fun startPreview(stops: List<RideDestination> = emptyList()) {
            sendFix(28.6000, 77.2000)
            controller.start()
            controller.planTo(
                RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL),
                stops = stops
            )
            waitFor { controller.ui.value.candidates.isNotEmpty() }
        }

        fun close() = controller.shutdown()
    }

    @Test
    fun blockRoadAheadDuringCooldownExecutesWhenCooldownElapses() {
        val detourPoints = listOf(
            28.6000 to 77.2000,
            28.6000 to 77.2060,
            28.6100 to 77.2060,
            28.6100 to 77.2050
        )
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            if (calls == 1) {
                FakeRawRouteEngine.valhallaRouteJson(street = "Blocked Janpath")
            } else {
                val blockedJson = FakeRawRouteEngine.valhallaRouteJson(street = "Blocked Janpath")
                val detourJson = FakeRawRouteEngine.valhallaRouteJson(points = detourPoints, street = "Detour East")
                blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
            }
        }
        val h = Harness(engine)
        try {
            h.startPreview()
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)

            // Do NOT advance clock past the 2 s debounce before blocking!
            val before = calls
            h.controller.blockRoadAhead(500.0)
            // Advance past default 2 s cooldown so the queued request runs.
            h.clock.advance(2.seconds)
            h.scope.advanceTimeBy(2_000L)
            h.scope.runCurrent()
            h.waitFor { calls > before }
            h.waitFor { h.controller.ui.value.activeRouteLine.any { it.longitude > 77.2055 } }

            assertTrue("Queued blockRoadAhead request must run once cooldown elapses", calls > before)
            assertTrue(
                "Detour route must be active after cooldown",
                h.controller.ui.value.activeRouteLine.any { it.longitude > 77.2055 }
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun skipStopDuringCooldownRunsAfterCooldownAndPreservesCurrentRouteUntilThen() {
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            FakeRawRouteEngine.valhallaRouteJson(street = "Leg $calls")
        }
        val h = Harness(engine)
        try {
            val stop1 = RideDestination(coordinate = Coordinate.of(28.6050, 77.2020)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
            h.startPreview(stops = listOf(stop1))
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)
            assertEquals(LegPhase.TO_STOP, h.controller.ui.value.activeContext?.phase)

            val callsBefore = calls
            // Call skipStop immediately within the 2 s cooldown.
            assertTrue("skipStop with an active stop must return true", h.controller.skipStop())
            h.clock.advance(2.seconds)
            h.scope.advanceTimeBy(2_000L)
            h.scope.runCurrent()
            h.waitFor { h.controller.ui.value.activeContext?.phase == LegPhase.TO_FINAL }

            assertTrue("Queued skipStop must send route request after cooldown", calls > callsBefore)
            assertEquals(LegPhase.TO_FINAL, h.controller.ui.value.activeContext?.phase)
            assertTrue(h.controller.ui.value.stops.isEmpty())
            assertTrue("skipStop with no stops remaining must return false", !h.controller.skipStop())
        } finally {
            h.close()
        }
    }

    @Test
    fun rapidSettingsPreferenceTogglesCoalesceIntoSinglePreviewRecalculation() {
        val requests = mutableListOf<String>()
        val engine = FakeRawRouteEngine { req ->
            requests.add(req)
            FakeRawRouteEngine.valhallaRouteJson(street = "Pref Route")
        }
        val h = Harness(engine)
        try {
            h.startPreview()
            val afterInitial = requests.size

            composeRule.setContent {
                RideSettingsScreen(
                    settingsStore = h.settings,
                    diagnosticsLog = DiagnosticsLog(),
                    onSettingsChanged = { h.controller.syncVoiceConfig() },
                    onOpenOfflineMaps = {},
                    onOpenVoicePicker = {},
                    onOpenCredits = {},
                    onOpenLicences = {},
                    onRoutePreferencesChanged = { tolls, highways ->
                        h.controller.updateRoutePreferences(tolls, highways)
                    },
                    onBack = {}
                )
            }

            // Rapidly toggle Avoid tolls and Avoid highways within the 2 s cooldown.
            composeRule.onNodeWithText("Avoid tolls").performScrollTo().performClick()
            composeRule.onNodeWithText("Avoid highways").performScrollTo().performClick()
            composeRule.waitForIdle()

            h.clock.advance(2.seconds)
            h.scope.advanceTimeBy(2_000L)
            h.scope.runCurrent()
            h.waitFor { requests.size > afterInitial }

            assertEquals("Expected one coalesced preview recalculation", afterInitial + 1, requests.size)
            val last = requests.last()
            assertTrue("Expected use_tolls:0.0 in $last", last.contains("\"use_tolls\":0.0"))
            assertTrue("Expected use_highways:0.0 in $last", last.contains("\"use_highways\":0.0"))
        } finally {
            h.close()
        }
    }

    @Test
    fun automaticOffRouteRerouteDuringCooldownDoesNotOverwriteQueuedExplicitBlock() {
        val detourPoints = listOf(
            28.6000 to 77.2000,
            28.6000 to 77.2060,
            28.6100 to 77.2060,
            28.6100 to 77.2050
        )
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            if (calls == 1) {
                FakeRawRouteEngine.valhallaRouteJson(street = "Original Janpath")
            } else {
                val blockedJson = FakeRawRouteEngine.valhallaRouteJson(street = "Original Janpath")
                val detourJson = FakeRawRouteEngine.valhallaRouteJson(points = detourPoints, street = "Detour East")
                blockedJson.dropLast(1) + """, "alternates": [$detourJson] }"""
            }
        }
        val h = Harness(engine)
        try {
            h.startPreview()
            h.controller.startSelectedRoute()
            h.sendFix(28.6001, 77.2000)
            val before = calls

            // Explicit block queued during 2 s cooldown, then trigger off-route fixes far from the road.
            h.controller.blockRoadAhead(500.0)
            h.clock.advance(1.seconds)
            h.sendFix(28.6030, 77.2030)
            h.sendFix(28.6035, 77.2035)
            h.sendFix(28.6040, 77.2040)

            h.clock.advance(1.seconds)
            h.scope.advanceTimeBy(2_000L)
            h.scope.runCurrent()
            h.waitFor { calls > before }
            h.waitFor { h.controller.ui.value.activeRouteLine.any { it.longitude > 77.2055 } }

            assertTrue("Explicit block detour must still run after off-route fixes during cooldown", calls > before)
            assertTrue(h.controller.ui.value.activeRouteLine.any { it.longitude > 77.2055 })
        } finally {
            h.close()
        }
    }

    @Test
    fun queuedPreviewRequestIsCancelledByStartFreeRideCancelAndPropose() {
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            FakeRawRouteEngine.valhallaRouteJson(street = "Route $calls")
        }

        // 1. Interrupted by startSelectedRoute()
        val h1 = Harness(engine)
        try {
            h1.startPreview()
            val before = calls
            h1.controller.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            h1.controller.startSelectedRoute()
            h1.clock.advance(3.seconds)
            h1.scope.advanceTimeBy(3_000L)
            h1.scope.runCurrent()
            Thread.sleep(50)
            h1.scope.runCurrent()
            assertEquals("Queued preview request must NOT send ride back to PREVIEW after Start", OwnRidePhase.NAVIGATING, h1.controller.ui.value.phase)
            assertEquals("Queued preview request must be cancelled when starting ride", before, calls)
        } finally {
            h1.close()
        }

        // 2. Interrupted by startFreeRide()
        val h2 = Harness(engine)
        try {
            h2.startPreview()
            val before = calls
            h2.controller.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            h2.controller.startFreeRide(recording = false)
            h2.clock.advance(3.seconds)
            h2.scope.advanceTimeBy(3_000L)
            h2.scope.runCurrent()
            Thread.sleep(50)
            h2.scope.runCurrent()
            assertEquals("Queued preview request must NOT replace FREE_RIDE", OwnRidePhase.FREE_RIDE, h2.controller.ui.value.phase)
            assertEquals(before, calls)
        } finally {
            h2.close()
        }

        // 3. Interrupted by cancelDestination()
        val h3 = Harness(engine)
        try {
            h3.startPreview()
            val before = calls
            h3.controller.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            h3.controller.cancelDestination()
            h3.clock.advance(3.seconds)
            h3.scope.advanceTimeBy(3_000L)
            h3.scope.runCurrent()
            Thread.sleep(50)
            h3.scope.runCurrent()
            assertEquals(OwnRidePhase.IDLE, h3.controller.ui.value.phase)
            assertEquals(before, calls)
        } finally {
            h3.close()
        }

        // 4. Interrupted by propose()
        val h4 = Harness(engine)
        try {
            h4.startPreview()
            val before = calls
            h4.controller.updateRoutePreferences(avoidTolls = true, avoidHighways = false)
            h4.controller.propose(Coordinate.of(28.6200, 77.2100)!!, "New Spot")
            h4.clock.advance(3.seconds)
            h4.scope.advanceTimeBy(3_000L)
            h4.scope.runCurrent()
            Thread.sleep(50)
            h4.scope.runCurrent()
            assertEquals("Queued preview request must NOT overwrite CONFIRMING", OwnRidePhase.CONFIRMING, h4.controller.ui.value.phase)
            assertEquals(before, calls)
        } finally {
            h4.close()
        }
    }

    @Test
    fun queuedSkipStopAndContinueAreCancelledByStopArrivalAndEndRide() {
        var calls = 0
        val engine = FakeRawRouteEngine {
            calls++
            FakeRawRouteEngine.valhallaRouteJson(
                points = listOf(28.6000 to 77.2000, 28.6020 to 77.2000, 28.6035 to 77.2000, 28.6050 to 77.2000),
                street = "Stop Leg $calls"
            )
        }

        // 1. skipStop during cooldown interrupted by reaching the stop (AT_STOP)
        val h1 = Harness(engine)
        try {
            val stop1 = RideDestination(coordinate = Coordinate.of(28.6050, 77.2000)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
            h1.startPreview(stops = listOf(stop1))
            h1.controller.startSelectedRoute()
            h1.sendFix(28.6001, 77.2000)
            assertEquals(OwnRidePhase.NAVIGATING, h1.controller.ui.value.phase)
            val before = calls
            assertTrue(h1.controller.skipStop())
            // Reach stop 1 before cooldown finishes.
            h1.clock.advance(1.seconds)
            h1.sendFix(28.6020, 77.2000)
            h1.clock.advance(1.seconds)
            h1.sendFix(28.6040, 77.2000)
            h1.clock.advance(1.seconds)
            h1.sendFix(28.6050, 77.2000)
            assertEquals(OwnRidePhase.AT_STOP, h1.controller.ui.value.phase)
            h1.clock.advance(3.seconds)
            h1.scope.advanceTimeBy(3_000L)
            h1.scope.runCurrent()
            Thread.sleep(50)
            h1.scope.runCurrent()
            assertEquals(OwnRidePhase.AT_STOP, h1.controller.ui.value.phase)
            assertEquals("Queued skipStop must NOT fire after reaching stop", before, calls)

            // 2. continueFromStop when cooldown is 0 dispatches immediately (and endRide clears it cleanly)
            h1.controller.continueFromStop()
            h1.waitFor { h1.controller.ui.value.phase == OwnRidePhase.NAVIGATING }
            val afterContinue = calls
            h1.controller.endRide(userEnded = true)
            assertEquals(OwnRidePhase.IDLE, h1.controller.ui.value.phase)
            assertTrue("Expected first continueFromStop to dispatch", afterContinue > before)
        } finally {
            h1.close()
        }

        // 2b. continueFromStop genuinely queued inside cooldown, then interrupted by endRide()
        val h1b = Harness(engine)
        try {
            val stop1 = RideDestination(coordinate = Coordinate.of(28.6050, 77.2000)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
            h1b.startPreview(stops = listOf(stop1))
            h1b.controller.startSelectedRoute()
            h1b.sendFix(28.6001, 77.2000)
            h1b.clock.advance(10.seconds)
            h1b.sendFix(28.6020, 77.2000)
            h1b.clock.advance(10.seconds)
            h1b.sendFix(28.6040, 77.2000)
            h1b.clock.advance(10.seconds)
            h1b.sendFix(28.6050, 77.2000)
            assertEquals(OwnRidePhase.AT_STOP, h1b.controller.ui.value.phase)
            // Start the real 2 s routeGate cooldown right before calling continueFromStop().
            val auth = h1b.routeGate.authorize(destinationCount = 1) as com.clusternav.core.routing.RouteAuthorization.Authorized
            h1b.routeGate.finish(auth.ticket)
            assertTrue("Expected active cooldown", h1b.routeGate.cooldown > kotlin.time.Duration.ZERO)
            val beforeQueuedContinue = calls
            h1b.controller.continueFromStop()
            h1b.controller.endRide(userEnded = true)
            h1b.clock.advance(3.seconds)
            h1b.scope.advanceTimeBy(3_000L)
            h1b.scope.runCurrent()
            Thread.sleep(50)
            h1b.scope.runCurrent()
            assertEquals(OwnRidePhase.IDLE, h1b.controller.ui.value.phase)
            assertEquals("Queued continueFromStop must NOT fire after endRide", beforeQueuedContinue, calls)
        } finally {
            h1b.close()
        }

        // 3. skipStop during cooldown interrupted by endRide()
        val h2 = Harness(engine)
        try {
            val stop1 = RideDestination(coordinate = Coordinate.of(28.6050, 77.2000)!!, label = "Stop 1", provenance = DestinationProvenance.MANUAL)
            h2.startPreview(stops = listOf(stop1))
            h2.controller.startSelectedRoute()
            h2.sendFix(28.6001, 77.2000)
            val before = calls
            assertTrue(h2.controller.skipStop())
            h2.controller.endRide(userEnded = true)
            h2.clock.advance(3.seconds)
            h2.scope.advanceTimeBy(3_000L)
            h2.scope.runCurrent()
            Thread.sleep(50)
            h2.scope.runCurrent()
            assertEquals(OwnRidePhase.IDLE, h2.controller.ui.value.phase)
            assertEquals(before, calls)
        } finally {
            h2.close()
        }
    }

    @Test
    fun backProposeFreeRideStopAndDeniedClearSpinnerContextAndUnlockBenchTools() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        val engine = FakeRawRouteEngine {
            started.countDown()
            gate.await(2, java.util.concurrent.TimeUnit.SECONDS)
            FakeRawRouteEngine.valhallaRouteJson(street = "Late Route")
        }
        val h = Harness(engine)
        try {
            h.sendFix(28.6000, 77.2000)
            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL)

            // 1. cancelDestination() while calculating clears spinner & context and ignores late response
            h.controller.planTo(dest)
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(h.controller.ui.value.isCalculating)
            h.controller.cancelDestination()
            val afterCancel = h.controller.ui.value
            assertTrue("isCalculating must be false after cancelDestination", !afterCancel.isCalculating)
            assertEquals("activeContext must be null after cancelDestination", null, afterCancel.activeContext)
            assertTrue(!afterCancel.waitingForLocationPermission)
            assertTrue(!afterCancel.outsideOfflineMap)
            assertTrue(!afterCancel.isSimulating)
            gate.countDown()
            Thread.sleep(50)
            h.scope.runCurrent()
            assertEquals(OwnRidePhase.IDLE, h.controller.ui.value.phase)
            assertTrue(h.controller.ui.value.candidates.isEmpty())

            // 2. propose() while calculating clears spinner & flags
            h.clock.advance(3.seconds)
            val g2 = java.util.concurrent.CountDownLatch(1)
            val s2 = java.util.concurrent.CountDownLatch(1)
            val h2 = Harness(FakeRawRouteEngine {
                s2.countDown()
                g2.await(2, java.util.concurrent.TimeUnit.SECONDS)
                FakeRawRouteEngine.valhallaRouteJson(street = "Late 2")
            })
            try {
                h2.sendFix(28.6000, 77.2000)
                h2.controller.planTo(dest)
                assertTrue(s2.await(2, java.util.concurrent.TimeUnit.SECONDS))
                h2.controller.propose(dest.coordinate, "Other")
                val u = h2.controller.ui.value
                assertTrue("isCalculating must be false after propose", !u.isCalculating)
                assertEquals(null, u.activeContext)
                assertTrue(!u.waitingForLocationPermission && !u.outsideOfflineMap && !u.isSimulating)
                g2.countDown()
            } finally {
                h2.close()
            }

            // 3. startFreeRide() while calculating clears spinner & flags
            val g3 = java.util.concurrent.CountDownLatch(1)
            val s3 = java.util.concurrent.CountDownLatch(1)
            val h3 = Harness(FakeRawRouteEngine {
                s3.countDown()
                g3.await(2, java.util.concurrent.TimeUnit.SECONDS)
                FakeRawRouteEngine.valhallaRouteJson(street = "Late 3")
            })
            try {
                h3.sendFix(28.6000, 77.2000)
                h3.controller.planTo(dest)
                assertTrue(s3.await(2, java.util.concurrent.TimeUnit.SECONDS))
                h3.controller.startFreeRide(recording = false)
                val u = h3.controller.ui.value
                assertTrue("isCalculating must be false after startFreeRide", !u.isCalculating)
                assertEquals(null, u.activeContext)
                assertTrue(!u.waitingForLocationPermission && !u.outsideOfflineMap && !u.isSimulating)
                g3.countDown()
                h3.controller.endRide()
            } finally {
                h3.close()
            }

            // 4. stop() while calculating clears spinner & flags
            val g4 = java.util.concurrent.CountDownLatch(1)
            val s4 = java.util.concurrent.CountDownLatch(1)
            val h4 = Harness(FakeRawRouteEngine {
                s4.countDown()
                g4.await(2, java.util.concurrent.TimeUnit.SECONDS)
                FakeRawRouteEngine.valhallaRouteJson(street = "Late 4")
            })
            try {
                h4.sendFix(28.6000, 77.2000)
                h4.controller.planTo(dest)
                assertTrue(s4.await(2, java.util.concurrent.TimeUnit.SECONDS))
                h4.controller.stop()
                val u = h4.controller.ui.value
                assertTrue("isCalculating must be false after stop", !u.isCalculating)
                assertEquals(null, u.activeContext)
                g4.countDown()
            } finally {
                h4.close()
            }
        } finally {
            h.close()
        }
    }
}
