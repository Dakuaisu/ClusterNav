package com.clusternav.android.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.onboarding.OnboardingScreen
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class PositionAndPermissionsTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHarness(
        app: Application,
        testScope: TestScope,
        clock: ManualClock
    ): Harness {
        val dir = createTempDirectory("pos-perm-test").toFile()
        val settingsStore = RideSettingsStore(app)
        val packs = OfflinePackStore(storageDir = File(dir, "packs"), catalogueAddress = null, scope = testScope)
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val router = OnDeviceRouter(
            packs = FakeRoutingPackSource(tiles),
            engine = raw,
            scope = testScope
        )
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coordinator = SessionCoordinator(clock = clock)
        val bikeLink = ScriptedBikeTransport(clock = clock, coordinator = coordinator)
        val recovery = RecoveryStore(File(dir, "recovery")) { true }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val ownNav = OwnNavigationController(
            context = app,
            clock = clock,
            location = location,
            router = router,
            packs = packs,
            coordinator = coordinator,
            bikeLink = bikeLink,
            settingsStore = settingsStore,
            recoveryStore = recovery,
            voice = voice,
            scope = testScope
        )
        val gmBridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { settingsStore.settings.value.drivingSide.resolved() }
        )
        return Harness(settingsStore, packs, raw, router, location, bikeLink, ownNav, gmBridge, dir)
    }

    private data class Harness(
        val settingsStore: RideSettingsStore,
        val packs: OfflinePackStore,
        val raw: FakeRawRouteEngine,
        val router: OnDeviceRouter,
        val location: AndroidLocationSource,
        val bikeLink: ScriptedBikeTransport,
        val ownNav: OwnNavigationController,
        val gmBridge: GoogleMapsBridge,
        val dir: File
    )

    @Test
    fun locationSourceRefCountsOwnersAndStartsWhenPermissionGrantedAfterAcquire() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        var seenSamples = 0
        val listenerToken = location.addSampleListener { seenSamples++ }

        location.acquire(LocationOwner.RIDE_TAB)
        location.acquire(LocationOwner.FREE_RIDE)
        assertTrue(location.activeOwners.contains(LocationOwner.RIDE_TAB))
        assertTrue(location.activeOwners.contains(LocationOwner.FREE_RIDE))

        location.release(LocationOwner.FREE_RIDE)
        assertTrue(location.activeOwners.contains(LocationOwner.RIDE_TAB))

        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        location.refreshPermission()

        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        shadowLm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, seenSamples)
        assertNotNull(location.latestFix.value)

        location.release(LocationOwner.RIDE_TAB)
        clock.advance(5.seconds)
        shadowLm.simulateLocation(makeGpsLocation(28.6010, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 5_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, seenSamples)

        location.removeSampleListener(listenerToken)
    }

    @Test
    fun waitingPlanWaitsForPermissionThenFinishesOnFirstUsableFix() = runTest(StandardTestDispatcher()) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val h = createHarness(app, this, clock)
        try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

            val dest = RideDestination(
                coordinate = Coordinate.of(28.6100, 77.2050)!!,
                label = "Connaught Place",
                provenance = DestinationProvenance.SEARCH_RESULT
            )

            h.ownNav.setRideTabVisible(true)
            assertTrue(h.location.activeOwners.contains(LocationOwner.RIDE_TAB))

            h.ownNav.planTo(dest)
            assertTrue(h.ownNav.ui.value.waitingForLocationPermission)
            assertTrue(h.ownNav.ui.value.candidates.isEmpty())

            shadowOf(app).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            h.ownNav.onLocationPermissionChanged()
            assertFalse(h.ownNav.ui.value.waitingForLocationPermission)
            assertTrue(h.ownNav.ui.value.candidates.isEmpty())

            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            // Inaccurate fix (> 150 m) must NOT complete the waiting plan.
            shadowLm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 200f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()
            Thread.sleep(50)
            runCurrent()
            assertTrue(h.ownNav.ui.value.candidates.isEmpty())

            // Usable fix (<= 150 m) must finish the waiting plan automatically.
            clock.advance(2.seconds)
            shadowLm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 12f, elapsedNanos = baseNanos + 2_000_000_000L))
            shadowOf(Looper.getMainLooper()).idle()
            val deadline = System.currentTimeMillis() + 3_000L
            while (h.ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                runCurrent()
                Thread.sleep(20)
            }

            assertEquals(OwnRidePhase.PREVIEW, h.ownNav.ui.value.phase)
            assertEquals(1, h.ownNav.ui.value.candidates.size)
            assertNotNull(h.raw.lastRequest)

            h.ownNav.setRideTabVisible(false)
            assertFalse(h.location.activeOwners.contains(LocationOwner.RIDE_TAB))
        } finally {
            h.ownNav.shutdown()
            h.dir.deleteRecursively()
        }
    }

    @Test
    fun onboardingExplainsLocationNotificationsAndBluetoothLater() {
        var finished = false
        composeRule.setContent {
            OnboardingScreen(onFinished = { finished = true })
        }
        composeRule.onNodeWithText("Next").performClick()
        composeRule.onNodeWithText("Next").performClick()
        composeRule.onNodeWithText("What the app asks for").assertIsDisplayed()
        composeRule.onNodeWithText("Location").assertIsDisplayed()
        composeRule.onNodeWithText("Notifications").assertIsDisplayed()
        composeRule.onNodeWithText("Bluetooth").assertIsDisplayed()
        composeRule.onNodeWithText("Get started").performClick()
        assertTrue(finished)
    }

    @Test
    fun rideScreenShowsLocationRationaleWhenDeniedAndReleasesOwnerOnModeSwitch() = runTest(StandardTestDispatcher()) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val h = createHarness(app, this, clock)
        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = h.settingsStore,
                    ownNav = h.ownNav,
                    googleMapsBridge = h.gmBridge,
                    packStore = h.packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = h.bikeLink,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {}
                )
            }
            composeRule.onNodeWithText("Allow location").assertIsDisplayed()
            assertTrue(h.location.activeOwners.contains(LocationOwner.RIDE_TAB))

            h.settingsStore.update { it.copy(navigationMode = NavigationMode.GOOGLE_MAPS) }
            composeRule.waitForIdle()
            assertFalse(h.location.activeOwners.contains(LocationOwner.RIDE_TAB))
        } finally {
            h.ownNav.shutdown()
            h.dir.deleteRecursively()
        }
    }

    @Test
    fun startRideExplainsNotificationsBeforeStartingWhenPermissionMissingOnApi33Plus() = runTest(StandardTestDispatcher()) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val h = createHarness(app, this, clock)
        try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            h.location.acquire(LocationOwner.PLANNING)
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            shadowLm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            h.ownNav.planTo(
                RideDestination(
                    coordinate = Coordinate.of(28.6100, 77.2050)!!,
                    label = "Connaught Place",
                    provenance = DestinationProvenance.SEARCH_RESULT
                )
            )
            val deadline = System.currentTimeMillis() + 3_000L
            while (h.ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                runCurrent()
                Thread.sleep(20)
            }
            assertEquals(1, h.ownNav.ui.value.candidates.size)

            composeRule.setContent {
                RideScreen(
                    settingsStore = h.settingsStore,
                    ownNav = h.ownNav,
                    googleMapsBridge = h.gmBridge,
                    packStore = h.packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = h.bikeLink,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {}
                )
            }
            composeRule.onNodeWithText("Start ride").performClick()
            composeRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onNodeWithText("Allow notifications").assertIsDisplayed()
            composeRule.onNodeWithText("Not now").performClick()
            composeRule.waitForIdle()
            assertEquals(OwnRidePhase.NAVIGATING, h.ownNav.ui.value.phase)
        } finally {
            h.ownNav.shutdown()
            h.dir.deleteRecursively()
        }
    }

    @Test
    fun idleAndPlanningOwnersStopUpdatesInBackgroundWhileNavigationAndGroupContinue() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val clock = ManualClock(initialWallMs = 1_700_000_000_000L)
        val location = AndroidLocationSource(app, clock)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        var seen = 0
        val token = location.addSampleListener { seen++ }
        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L

        location.acquire(LocationOwner.RIDE_TAB)
        location.acquire(LocationOwner.PLANNING)
        // Fresh AndroidLocationSource defaults to background, so RIDE_TAB/PLANNING must not deliver fixes yet.
        lm.simulateLocation(makeGpsLocation(28.5990, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos - 1_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Background default must not deliver RIDE_TAB/PLANNING fixes", 0, seen)

        // Entering foreground starts updates.
        location.setForeground(true)
        seen = 0
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, seen)

        // Going to background stops RIDE_TAB / PLANNING updates.
        location.setForeground(false)
        clock.advance(3.seconds)
        lm.simulateLocation(makeGpsLocation(28.6010, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 3_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Idle/planning must not receive background fixes", 1, seen)

        // Adding NAVIGATION keeps receiving fixes in background.
        location.acquire(LocationOwner.NAVIGATION)
        clock.advance(3.seconds)
        lm.simulateLocation(makeGpsLocation(28.6020, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 6_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, seen)

        // Releasing NAVIGATION drops back to stopped while still in background.
        location.release(LocationOwner.NAVIGATION)
        clock.advance(3.seconds)
        lm.simulateLocation(makeGpsLocation(28.6030, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 9_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, seen)

        // Returning to foreground resumes RIDE_TAB / PLANNING updates.
        location.setForeground(true)
        clock.advance(3.seconds)
        lm.simulateLocation(makeGpsLocation(28.6040, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 12_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, seen)

        location.removeSampleListener(token)
        location.release(LocationOwner.RIDE_TAB)
        location.release(LocationOwner.PLANNING)
    }
}
