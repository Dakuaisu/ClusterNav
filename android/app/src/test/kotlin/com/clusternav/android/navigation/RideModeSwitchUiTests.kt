package com.clusternav.android.navigation

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class RideModeSwitchUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun leavingActiveGoogleMapsModeShowsConfirmationDialogAndSwitchCallsCallback() {
        val dir = Files.createTempDirectory("mode-switch-gm-active-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply {
            update { it.copy(navigationMode = NavigationMode.GOOGLE_MAPS) }
        }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val gm = GoogleMapsBridge(
            app,
            clock,
            coord,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            accessCheckProvider = { true },
            activeNotificationsProvider = { emptyList() }
        )
        gm.start()
        gm.onNotificationPosted(
            RawNavigationNotification(
                packageName = "com.google.android.apps.maps",
                isOngoing = true,
                title = "300 m",
                text = "Turn right onto MG Road",
                subText = "5 min · 2 km · 10:00",
                bigText = null,
                infoText = null,
                postedAtWallMs = clock.wallNowMs
            )
        )
        scope.testScheduler.runCurrent()
        assertEquals(com.clusternav.core.domain.NavigationState.Active, gm.state.value.state)
        val selected = mutableListOf<NavigationMode>()

        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = nav,
                    googleMapsBridge = gm,
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    onSelectMode = { mode ->
                        selected.add(mode)
                        settings.update { it.copy(navigationMode = mode) }
                    }
                )
            }
            composeRule.onNodeWithText("ClusterNav").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Switch navigation mode?").assertIsDisplayed()
            assertTrue("Cancel must not switch modes", selected.isEmpty())

            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitForIdle()
            assertTrue(selected.isEmpty())
            assertEquals(NavigationMode.GOOGLE_MAPS, settings.settings.value.navigationMode)

            composeRule.onNodeWithText("ClusterNav").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Switch").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(NavigationMode.OWN_NAVIGATION), selected)
        } finally {
            gm.stop()
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun leavingIdleGoogleMapsModeSwitchesImmediatelyAndActiveOwnNavPrompts() {
        val dir = Files.createTempDirectory("mode-switch-idle-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply {
            update { it.copy(navigationMode = NavigationMode.GOOGLE_MAPS) }
        }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val gm = GoogleMapsBridge(
            app,
            clock,
            coord,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            accessCheckProvider = { true },
            activeNotificationsProvider = { emptyList() }
        )
        val selected = mutableListOf<NavigationMode>()

        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = nav,
                    googleMapsBridge = gm,
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    onSelectMode = { mode ->
                        selected.add(mode)
                        settings.update { it.copy(navigationMode = mode) }
                    }
                )
            }
            composeRule.onNodeWithText("ClusterNav").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(NavigationMode.OWN_NAVIGATION), selected)

            nav.startSimulationRide()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText("Google Maps")[0].performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Switch navigation mode?").assertIsDisplayed()
            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitForIdle()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)
            // Empty-pack card's "Google Maps" button also routes through requestModeSwitch.
            composeRule.onAllNodesWithText("Google Maps")[1].performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Switch navigation mode?").assertIsDisplayed()
            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitForIdle()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)
        } finally {
            gm.stop()
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun collapsedRidePlanningSheetKeepsPositiveHeightWithImeInsets() {
        val dir = Files.createTempDirectory("mode-switch-ime-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply {
            update { it.copy(navigationMode = NavigationMode.OWN_NAVIGATION) }
        }
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val gm = GoogleMapsBridge(
            app,
            clock,
            coord,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            accessCheckProvider = { true },
            activeNotificationsProvider = { emptyList() }
        )
        var hostView: android.view.View? = null
        try {
            composeRule.setContent {
                hostView = androidx.compose.ui.platform.LocalView.current
                RideScreen(
                    settingsStore = settings,
                    ownNav = nav,
                    googleMapsBridge = gm,
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {}
                )
            }
            composeRule.waitForIdle()
            val view = checkNotNull(hostView)
            val imeInsets = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(
                    androidx.core.view.WindowInsetsCompat.Type.ime(),
                    androidx.core.graphics.Insets.of(0, 0, 0, 900)
                )
                .build()
                .toWindowInsets()!!
            composeRule.runOnUiThread {
                view.rootView.dispatchApplyWindowInsets(imeInsets)
            }
            composeRule.waitForIdle()
            val fieldNode = composeRule.onNode(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNode()
            assertTrue(
                "Collapsed planning sheet search field must remain laid out with positive height under 900px IME inset, got ${fieldNode.boundsInRoot}",
                fieldNode.boundsInRoot.height > 20f
            )
        } finally {
            gm.stop()
            nav.shutdown()
            dir.deleteRecursively()
        }
    }
}
