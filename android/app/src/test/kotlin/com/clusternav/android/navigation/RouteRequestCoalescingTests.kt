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
        val location = AndroidLocationSource(ctx, clock)
        val packsDir = File(ctx.noBackupFilesDir, "test-gate-${System.nanoTime()}").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), engine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(packsDir, "rec"), isEnabled = { false })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)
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
}
