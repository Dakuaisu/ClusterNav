package com.clusternav.android

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.navigation.PendingDestination
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.onboarding.OnboardingScreen
import com.clusternav.android.ui.ride.CockpitView
import com.clusternav.android.ui.ride.DestinationConfirmationSheet
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class ShortcutsAndIntentsTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun deepLinksHandleAllN250RideRoutesAndDynamicGroupShortcut() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val container = (app as ClusterNavApplication).container
        container.settingsStore.update { it.copy(onboardingDone = true, simulationMode = true) }
        container.savedPlacesStore.setHome("My Home", Coordinate.of(28.61, 77.21)!!)
        container.savedPlacesStore.setWork("My Office", Coordinate.of(28.65, 77.25)!!)

        var tab: MainTab? = null
        var openGroup = false
        val target = IntentHandlerTarget(
            onTab = { tab = it },
            onOpenGroup = { openGroup = true }
        )

        // n250ride://bike
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://bike"), container, target)
        assertEquals(MainTab.BIKE, tab)

        // n250ride://group
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://group"), container, target)
        assertEquals(container.groupRide.isAvailable, openGroup)

        // n250ride://home
        tab = null
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://home"), container, target)
        assertEquals(MainTab.RIDE, tab)
        assertEquals("My Home", container.ownNavigation.ui.value.destination?.label)

        // n250ride://open?ll=28.63,77.23&name=Cafe
        tab = null
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://open?ll=28.63,77.23&name=Cafe"), container, target)
        assertEquals(MainTab.RIDE, tab)
        assertEquals(OwnRidePhase.CONFIRMING, container.ownNavigation.ui.value.phase)
        assertEquals("Cafe", container.ownNavigation.ui.value.pendingDestination?.label)

        // n250ride://join#<secret>
        openGroup = false
        val inviteLink = GroupInvite.generate().link("relay.example.invalid")
        val fragment = inviteLink.substringAfter('#')
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://join#$fragment"), container, target)
        assertTrue(openGroup || !container.groupRide.isAvailable)

        // Dynamic group shortcut helper executes cleanly
        MainActivity.syncGroupDynamicShortcut(app, container.groupRide.isAvailable)
        val ids = ShortcutManagerCompat.getDynamicShortcuts(app).map { it.id }
        if (container.groupRide.isAvailable) {
            assertTrue(ids.contains("group"))
        } else {
            assertTrue(!ids.contains("group"))
        }
    }

    @Test
    fun pasteButtonParsesMapLinkDirectlyFromClipboardInRideScreen() {
        val dir = Files.createTempDirectory("paste-link-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("map", "https://maps.google.com/?q=28.6448,77.2167"))

        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = nav,
                    googleMapsBridge = GoogleMapsBridge(app, clock, coord, drivingSideProvider = { DrivingSide.LEFT }, scope = scope),
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    savedPlacesStore = SavedPlacesStore(dir)
                )
            }
            composeRule.onNodeWithText("Paste").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(OwnRidePhase.CONFIRMING, nav.ui.value.phase)
            assertNotNull(nav.ui.value.pendingDestination)
            assertEquals(28.6448, nav.ui.value.pendingDestination!!.coordinate.latitude, 0.001)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun openDeepLinkQueuesMidRideInsteadOfHijackingAndFormatHelpersHandleZeroAndEmptyPacksShowDemo() {
        assertEquals("0 min", com.clusternav.android.ui.ride.formatDurationSeconds(0))
        assertEquals("1 min", com.clusternav.android.ui.ride.formatDurationSeconds(20))
        assertEquals("0 MB", OfflinePackStore.formatBytes(0L))

        val app = ApplicationProvider.getApplicationContext<Application>() as ClusterNavApplication
        val c = app.container
        c.settingsStore.update { it.copy(onboardingDone = true, simulationMode = true) }
        c.ownNavigation.startSimulationRide()
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        val beforeCount = c.incomingInbox.items.value.size
        var switchedTab: MainTab? = null
        MainActivity.dispatchDeepLink(
            Uri.parse("n250ride://open?ll=30.3256,78.0437&name=Clock%20Tower"),
            c,
            IntentHandlerTarget(onTab = { switchedTab = it }, onOpenGroup = {})
        )
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        assertEquals(beforeCount + 1, c.incomingInbox.items.value.size)
        assertEquals("Clock Tower", c.incomingInbox.items.value.first().label)
        assertEquals(null, switchedTab)
        c.ownNavigation.endRide()

        val dir = Files.createTempDirectory("empty-pack-demo-").toFile()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))), FakeRawRouteEngine(), scope)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val nav = OwnNavigationController(
            app, clock, AndroidLocationSource(app, clock), router, packs, coord, bike,
            settings, RecoveryStore(File(dir, "rec")) { false },
            AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}), scope
        )
        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = nav,
                    googleMapsBridge = GoogleMapsBridge(app, clock, coord, drivingSideProvider = { DrivingSide.LEFT }, scope = scope),
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    savedPlacesStore = SavedPlacesStore(dir)
                )
            }
            composeRule.onNodeWithText("No offline map downloaded yet").assertIsDisplayed()
            composeRule.onNodeWithText("Run simulation demo").performScrollTo().assertIsDisplayed()
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun previousSubScreenMapsEverySubScreenAndPreservesReturnTargets() {
        for (sub in SubScreen.entries) {
            val expected = when (sub) {
                SubScreen.VOICE_PICKER, SubScreen.LICENCES, SubScreen.HAZARD_PACKS, SubScreen.CRASH_SAFETY -> SubScreen.SETTINGS
                SubScreen.VAULT -> SubScreen.GARAGE
                SubScreen.HANDLEBAR_BUTTONS -> SubScreen.SETTINGS
                SubScreen.OFFLINE_MAPS -> SubScreen.SETTINGS
                SubScreen.MAP_CREDITS -> SubScreen.SETTINGS
                else -> SubScreen.NONE
            }
            assertEquals(
                expected,
                previousSubScreen(
                    current = sub,
                    handlebarReturn = SubScreen.SETTINGS,
                    offlineMapsReturn = SubScreen.SETTINGS,
                    mapCreditsReturn = SubScreen.SETTINGS
                )
            )
        }
        assertEquals(
            SubScreen.NONE,
            previousSubScreen(SubScreen.HANDLEBAR_BUTTONS, handlebarReturn = SubScreen.NONE)
        )
        assertEquals(
            SubScreen.NONE,
            previousSubScreen(SubScreen.OFFLINE_MAPS, offlineMapsReturn = SubScreen.NONE)
        )
        assertEquals(
            SubScreen.NONE,
            previousSubScreen(SubScreen.MAP_CREDITS, mapCreditsReturn = SubScreen.NONE)
        )
        assertEquals(SubScreen.NONE, previousSubScreen(SubScreen.SETTINGS))
    }

    @Test
    fun onboardingSystemBackStepsBackward() {
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            OnboardingScreen(onFinished = {})
        }
        composeRule.onNodeWithText("Turn-by-turn on your bike").assertIsDisplayed()
        composeRule.onNodeWithText("Next").performClick()
        composeRule.onNodeWithText("Two ways to navigate").assertIsDisplayed()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.onNodeWithText("Turn-by-turn on your bike").assertIsDisplayed()
    }

    @Test
    fun cockpitSystemBackTriggersExit() {
        lateinit var dispatcher: OnBackPressedDispatcher
        var exited = false
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            CockpitView(
                state = OwnRideUiState(phase = OwnRidePhase.NAVIGATING),
                onExit = { exited = true },
                onEndRide = {}
            )
        }
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        assertTrue(exited)
    }

    @Test
    fun destinationConfirmationSystemBackTriggersCancel() {
        lateinit var dispatcher: OnBackPressedDispatcher
        var cancelled = false
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            DestinationConfirmationSheet(
                pending = PendingDestination(
                    coordinate = Coordinate.of(30.3256, 78.0437)!!,
                    label = "Clock Tower"
                ),
                start = null,
                savedPlacesStore = null,
                placeLookup = null,
                isSimulating = false,
                onConfirm = { _, _, _, _ -> },
                onCancel = { cancelled = true }
            )
        }
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        assertTrue(cancelled)
    }

    @Test
    fun shortcutsAndLinksDoNotReplaceActiveRideFreeRideOrStopAndCloseOverlays() {
        val app = ApplicationProvider.getApplicationContext<Application>() as ClusterNavApplication
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val c = app.container
        c.settingsStore.update { it.copy(onboardingDone = true, simulationMode = true, recordRideHistory = true) }
        c.savedPlacesStore.setHome("My Home", Coordinate.of(28.61, 77.21)!!)
        c.savedPlacesStore.setWork("My Office", Coordinate.of(28.65, 77.25)!!)

        var closedOverlay = 0
        var switchedTab: MainTab? = null
        val target = IntentHandlerTarget(
            onTab = { switchedTab = it },
            onOpenGroup = {},
            onCloseOverlay = { closedOverlay += 1 }
        )

        // 1. Navigating: home/work/ride must NOT replace the active ride, and overlay must close
        c.ownNavigation.startSimulationRide()
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        val origDest = c.ownNavigation.ui.value.destination?.label
        closedOverlay = 0
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://home"), c, target)
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        assertEquals(origDest, c.ownNavigation.ui.value.destination?.label)
        assertTrue("Expected home deep link to close covering overlay", closedOverlay >= 1)

        MainActivity.dispatchDeepLink(Uri.parse("n250ride://work"), c, target)
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        assertEquals(origDest, c.ownNavigation.ui.value.destination?.label)

        MainActivity.dispatchDeepLink(Uri.parse("n250ride://ride"), c, target)
        assertEquals(OwnRidePhase.NAVIGATING, c.ownNavigation.ui.value.phase)
        assertEquals(origDest, c.ownNavigation.ui.value.destination?.label)
        c.ownNavigation.endRide()

        // 2. Free ride: home/work/ride/open must NOT replace the active free ride
        c.settingsStore.update { it.copy(simulationMode = false) }
        c.ownNavigation.startFreeRide()
        assertEquals(OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
        val beforeInbox = c.incomingInbox.items.value.size
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://home"), c, target)
        assertEquals("home must not end or replace FREE_RIDE", OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://work"), c, target)
        assertEquals("work must not end or replace FREE_RIDE", OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://open?ll=28.64,77.24&name=Tea"), c, target)
        assertEquals("open must queue during FREE_RIDE instead of proposing", OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
        assertEquals(beforeInbox + 1, c.incomingInbox.items.value.size)
        c.ownNavigation.endRide()

        // 3. Bike deep link closes covering overlay too
        closedOverlay = 0
        switchedTab = null
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://bike"), c, target)
        assertEquals(MainTab.BIKE, switchedTab)
        assertTrue("Expected bike deep link to close covering overlay", closedOverlay >= 1)

        // 4. Before onboardingDone, shortcuts/deep links/shared text are ignored
        c.settingsStore.update { it.copy(onboardingDone = false, simulationMode = true) }
        c.ownNavigation.cancelDestination()
        val shortcutBeforeOnboarding = Intent("com.clusternav.android.SHORTCUT_HOME")
        val act1 = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, shortcutBeforeOnboarding).create().start().get()
        assertEquals(
            "SHORTCUT_HOME before onboardingDone must be ignored",
            OwnRidePhase.IDLE,
            c.ownNavigation.ui.value.phase
        )
        act1.finish()

        // 5. Recreating with savedInstanceState != null or FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY does NOT replay intent
        c.settingsStore.update { it.copy(onboardingDone = true, simulationMode = true) }
        c.ownNavigation.cancelDestination()
        val act2 = org.robolectric.Robolectric.buildActivity(
            MainActivity::class.java,
            Intent("com.clusternav.android.SHORTCUT_HOME")
        ).create(android.os.Bundle()).get()
        assertEquals(
            "Launch intent must NOT replay on configuration change (non-null savedInstanceState)",
            OwnRidePhase.IDLE,
            c.ownNavigation.ui.value.phase
        )
        act2.finish()

        val act3 = org.robolectric.Robolectric.buildActivity(
            MainActivity::class.java,
            Intent("com.clusternav.android.SHORTCUT_HOME").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ).create().get()
        assertEquals(
            "Launch intent must NOT replay when launched from recents history",
            OwnRidePhase.IDLE,
            c.ownNavigation.ui.value.phase
        )
        act3.finish()

        // 6. Fresh intent runs once and is cleared
        val act4 = org.robolectric.Robolectric.buildActivity(
            MainActivity::class.java,
            Intent("com.clusternav.android.SHORTCUT_HOME")
        ).create().start().get()
        assertEquals(OwnRidePhase.PREVIEW, c.ownNavigation.ui.value.phase)
        assertEquals(null, act4.intent.action)
        c.ownNavigation.cancelDestination()
        act4.finish()
    }

    @Test
    fun freeRideShortcutWithAppClosedStartsForegroundServiceAndOnStartRetriesRefusedService() {
        val app = ApplicationProvider.getApplicationContext<ClusterNavApplication>()
        val c = app.container
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        val lm = org.robolectric.Shadows.shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        c.ownNavigation.stop()
        c.googleMapsBridge.stop()
        c.settingsStore.update {
            it.copy(
                onboardingDone = true,
                navigationMode = com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION,
                simulationMode = false,
                recordGpsTracks = true
            )
        }
        c.isAppInForeground = false
        com.clusternav.android.service.RideForegroundService.stop(app)
        org.robolectric.Shadows.shadowOf(app).clearStartedServices()

        val shortcutAct = org.robolectric.Robolectric.buildActivity(
            MainActivity::class.java,
            Intent("com.clusternav.android.SHORTCUT_FREE_RIDE")
        ).create().start().get()
        try {
            assertEquals(OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
            org.junit.Assert.assertNull(
                "Shortcut launch must not refuse foreground service before onStart()",
                com.clusternav.android.service.RideForegroundService.refusalReason.value
            )
            org.junit.Assert.assertNull(c.ownNavigation.ui.value.freeRideMessage)
            val started = org.robolectric.Shadows.shadowOf(app).nextStartedService
            assertEquals(com.clusternav.android.service.RideForegroundService.ACTION_START_FREE_RIDE, started?.action)
        } finally {
            c.ownNavigation.endRide(userEnded = true)
            shortcutAct.finish()
        }

        // Now simulate a free ride whose FGS was refused while backgrounded, then brought to foreground.
        c.isAppInForeground = false
        org.robolectric.Shadows.shadowOf(app).clearStartedServices()
        c.ownNavigation.startFreeRide(recording = true)
        assertEquals(OwnRidePhase.FREE_RIDE, c.ownNavigation.ui.value.phase)
        assertEquals(
            "Open ClusterNav to start the background ride service.",
            com.clusternav.android.service.RideForegroundService.refusalReason.value
        )

        val reopenAct = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).create().start().get()
        try {
            org.junit.Assert.assertNull(
                "onStart must retry starting the refused foreground service",
                com.clusternav.android.service.RideForegroundService.refusalReason.value
            )
            org.junit.Assert.assertNull(c.ownNavigation.ui.value.freeRideMessage)
            assertEquals(
                com.clusternav.android.service.RideForegroundService.ACTION_START_FREE_RIDE,
                org.robolectric.Shadows.shadowOf(app).nextStartedService?.action
            )
        } finally {
            c.ownNavigation.endRide(userEnded = true)
            reopenAct.finish()
        }
    }
}
