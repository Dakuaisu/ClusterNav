package com.clusternav.android.navigation

import android.app.Application
import android.app.Notification
import android.content.Context
import android.location.LocationManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.service.RideNotificationBuilder
import com.clusternav.android.ui.ride.ActiveRideOverlay
import com.clusternav.android.ui.ride.CockpitView
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import org.junit.Assert.assertNull
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.GuidanceEstimate
import com.clusternav.core.session.RideHealth
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.RideHealthInput
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
@Config(sdk = [34])
class ActiveRideEligibilityTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun activeRideScreenHidesStaleTurnAndDisablesRepeatWhenNotDirectionEligible() {
        val staleStep = GuidanceStep(
            sequence = 1,
            maneuver = Maneuver.TURN_RIGHT,
            distanceMetres = 250,
            roadText = "Old Stale Road"
        )
        val followingStep = GuidanceStep(
            sequence = 2,
            maneuver = Maneuver.TURN_LEFT,
            distanceMetres = 80,
            roadText = "Next Lane"
        )
        val snap = NavigationSnapshot(
            session = SessionId(),
            generation = RouteGeneration(0),
            observedAt = MonotonicInstant.ZERO,
            state = NavigationState.Active,
            step = staleStep,
            followingStep = followingStep,
            remainingMetres = 1200,
            remainingSeconds = 180
        )
        val health = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                position = RideHealthInput.Position.Measured(age = 6.seconds, accuracy = 8.0),
                navigationState = NavigationState.Active,
                intent = com.clusternav.core.session.DashboardIntent.Clear(com.clusternav.core.session.ClearReason.Stale),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED,
                voice = RideHealthInput.Voice.Ok
            )
        )
        assertFalse(health.directionEligible)

        composeRule.setContent {
            ActiveRideOverlay(
                state = OwnRideUiState(
                    phase = OwnRidePhase.NAVIGATING,
                    snapshot = snap,
                    estimate = null,
                    health = health,
                    speedMps = 12.0
                ),
                onRepeatVoice = {},
                onZoomStep = {},
                onRecenter = {},
                onBlockRoad = {},
                onReopenRoads = {},
                onOpenCockpit = {},
                onSkipStop = {},
                onContinueFromStop = {},
                onEndRide = {},
                onOpenSettings = {},
                onAllowSpeaker = {},
                onOpenBike = {}
            )
        }

        // Old turn, road name, and following turn must NOT be displayed when GPS is stale.
        composeRule.onNodeWithText("Old Stale Road").assertDoesNotExist()
        composeRule.onNodeWithText("250 m").assertDoesNotExist()
        composeRule.onNodeWithText("Then").assertDoesNotExist()
        composeRule.onNodeWithText("Guidance paused").assertIsDisplayed()
        // Stale notification must not show the old turn either.
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val notification = RideNotificationBuilder.build(ctx, snap, health, bikeConnected = true, hasStop = false)
        assertFalse(notification.extras.getString(Notification.EXTRA_TITLE).orEmpty().contains("250 m"))
    }

    @Test
    fun cockpitViewHidesStaleTurnWhenNotDirectionEligibleAndLabelsEstimateSeparately() {
        val staleStep = GuidanceStep(
            sequence = 1,
            maneuver = Maneuver.TURN_LEFT,
            distanceMetres = 400,
            roadText = "Stale Cockpit Ave"
        )
        val snap = NavigationSnapshot(
            session = SessionId(),
            generation = RouteGeneration(0),
            observedAt = MonotonicInstant.ZERO,
            state = NavigationState.Active,
            step = staleStep,
            remainingMetres = 900,
            remainingSeconds = 120
        )
        val health = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                position = RideHealthInput.Position.Measured(age = 7.seconds, accuracy = 10.0),
                navigationState = NavigationState.Active,
                intent = com.clusternav.core.session.DashboardIntent.Clear(com.clusternav.core.session.ClearReason.Stale),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED,
                voice = RideHealthInput.Voice.Ok
            )
        )

        composeRule.setContent {
            CockpitView(
                state = OwnRideUiState(
                    phase = OwnRidePhase.NAVIGATING,
                    snapshot = snap,
                    estimate = null,
                    health = health,
                    speedMps = 10.0
                ),
                onExit = {},
                onEndRide = {}
            )
        }

        composeRule.onNodeWithText("Stale Cockpit Ave").assertDoesNotExist()
        composeRule.onNodeWithText("400 m").assertDoesNotExist()
        composeRule.onNodeWithText("Paused").assertIsDisplayed()
    }

    @Test
    fun estimateStaysSeparateAndLabelledWithTildeAndComingUp() {
        val estStep = GuidanceStep(
            sequence = 2,
            maneuver = Maneuver.TURN_RIGHT,
            distanceMetres = 300,
            roadText = "Tunnel Exit Rd"
        )
        val health = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                position = RideHealthInput.Position.Measured(age = 8.seconds, accuracy = 10.0),
                navigationState = NavigationState.Active,
                intent = com.clusternav.core.session.DashboardIntent.Clear(com.clusternav.core.session.ClearReason.Stale),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED,
                voice = RideHealthInput.Voice.Ok,
                estimating = true
            )
        )
        val est = GuidanceEstimate(step = estStep, isNear = false)

        composeRule.setContent {
            ActiveRideOverlay(
                state = OwnRideUiState(
                    phase = OwnRidePhase.NAVIGATING,
                    snapshot = null,
                    estimate = est,
                    health = health
                ),
                onRepeatVoice = {},
                onZoomStep = {},
                onRecenter = {},
                onBlockRoad = {},
                onReopenRoads = {},
                onOpenCockpit = {},
                onSkipStop = {},
                onContinueFromStop = {},
                onEndRide = {},
                onOpenSettings = {},
                onAllowSpeaker = {},
                onOpenBike = {}
            )
        }

        composeRule.onNodeWithText("Estimated, no GPS").assertIsDisplayed()
        composeRule.onNodeWithText("~300 m").assertIsDisplayed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun controllerGatesVoiceRepeatNotificationAndDashboardOnDirectionEligible() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)

        val spoken = mutableListOf<String>()
        val voice = AndroidVoiceGuide(ctx, clock, speechSink = { text, _ -> spoken.add(text) }, stopSink = {})
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val location = AndroidLocationSource(ctx, clock).apply { setForeground(true) }
        val packsDir = File(ctx.noBackupFilesDir, "test-packs-1").apply { mkdirs() }
        val packStore = OfflinePackStore(storageDir = packsDir, catalogueAddress = null, scope = scope)
        val fakeEngine = FakeRawRouteEngine()
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(packsDir, "tiles"))), fakeEngine, scope)
        val settings = RideSettingsStore(ctx)
        val recovery = RecoveryStore(File(ctx.noBackupFilesDir, "test-rec-1"), isEnabled = { false })
        val controller = OwnNavigationController(ctx, clock, location, router, packStore, coordinator, bike, settings, recovery, voice, scope)

        val lm = shadowOf(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, speedMps = 0f))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        controller.start()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        controller.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Dest", provenance = DestinationProvenance.MANUAL))
        val deadline = System.currentTimeMillis() + 3_000L
        while (controller.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
            scope.runCurrent()
            Thread.sleep(20)
        }
        assertFalse(controller.ui.value.candidates.isEmpty())
        controller.startSelectedRoute()
        lm.simulateLocation(makeGpsLocation(28.6001, 77.2000, clock.wallNowMs, accuracyM = 8f, speedMps = 0f))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        scope.runCurrent()
        assertTrue(controller.ui.value.directionEligible)
        assertNotNull(controller.ui.value.eligibleStep)
        assertTrue(controller.repeatInstruction())
        assertTrue(spoken.isNotEmpty())
        spoken.clear()

        clock.advanceSeconds(6)
        scope.advanceTimeBy(6_000L)
        scope.runCurrent()

        assertFalse(controller.ui.value.directionEligible)
        assertNull(controller.ui.value.eligibleStep)
        assertNull(controller.ui.value.labelledEstimate)
        assertFalse(controller.repeatInstruction())
        assertTrue("Stale tick must not speak", spoken.isEmpty())
        val notif = RideNotificationBuilder.build(ctx, controller.ui.value.snapshot, controller.ui.value.health, bikeConnected = true, hasStop = false)
        assertTrue(notif.extras.getString(Notification.EXTRA_TITLE).orEmpty().contains("No GPS"))
        assertTrue(bike.writtenPackets.last { it.first == ClusterChannel.NAVIGATION }.second.contentEquals(TbtFrame.stop()))
        controller.shutdown()
    }
}
