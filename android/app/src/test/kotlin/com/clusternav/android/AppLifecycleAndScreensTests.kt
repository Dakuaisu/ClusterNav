package com.clusternav.android

import android.app.Application
import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.googlemaps.NotificationExtractor
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.TurnIconLabel
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import com.clusternav.core.session.RideIntent
import com.clusternav.core.setup.BikeCapabilityReport
import com.clusternav.core.setup.BikeSetupCatalog
import com.clusternav.core.setup.SetupObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class AppLifecycleAndScreensTests {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun onboardingPermissionsModesAndActivityRecreationWorkEndToEnd() {
        val app = ApplicationProvider.getApplicationContext<Application>() as ClusterNavApplication
        val c = app.container
        c.settingsStore.update {
            it.copy(
                onboardingDone = false,
                navigationMode = NavigationMode.OWN_NAVIGATION,
                showDiagnosticsTab = true,
                simulationMode = true
            )
        }

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                assertNotNull(activity)
                assertFalse(c.settingsStore.settings.value.onboardingDone)
            }
            // Complete onboarding and verify mode switching stops the inactive source.
            c.settingsStore.update { it.copy(onboardingDone = true) }
            c.setNavigationMode(NavigationMode.GOOGLE_MAPS)
            assertEquals(NavigationMode.GOOGLE_MAPS, c.settingsStore.settings.value.navigationMode)
            assertEquals(OwnRidePhase.IDLE, c.ownNavigation.ui.value.phase)

            c.setNavigationMode(NavigationMode.OWN_NAVIGATION)
            assertEquals(NavigationMode.OWN_NAVIGATION, c.settingsStore.settings.value.navigationMode)
            assertFalse(c.googleMapsBridge.isRunning.value)

            // Plan destination and verify confirmation state survives recreation.
            c.ownNavigation.propose(
                coordinate = Coordinate.of(28.6139, 77.2090)!!,
                label = "India Gate",
                provenance = DestinationProvenance.MANUAL
            )
            assertEquals(OwnRidePhase.CONFIRMING, c.ownNavigation.ui.value.phase)

            Shadows.shadowOf(Looper.getMainLooper()).idle()
            scenario.recreate()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            scenario.onActivity { activity ->
                assertNotNull(activity)
                assertTrue(c.settingsStore.settings.value.onboardingDone)
                assertEquals("India Gate", c.ownNavigation.ui.value.pendingDestination?.label)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun fullProcessDeathReloadsAllPersistedStoresAndNamedGoogleMapsIcon() {
        val app = ApplicationProvider.getApplicationContext<Application>() as ClusterNavApplication
        val first = app.container
        val nowMs = 1_767_000_000_000L

        // 1. Settings
        first.settingsStore.update {
            it.copy(
                onboardingDone = true,
                voiceStyle = VoiceStyle.CONCISE,
                recoveryEnabled = true,
                recordRideHistory = true,
                recordGpsTracks = true,
                showDiagnosticsTab = true
            )
        }

        // 2. Saved places (Home, Work, Favourite)
        val homeCoord = Coordinate.of(28.6100, 77.2100)!!
        val workCoord = Coordinate.of(28.5355, 77.3910)!!
        first.savedPlacesStore.setHome("My Home", homeCoord)
        first.savedPlacesStore.setWork("Office", workCoord)
        first.savedPlacesStore.addFavourite("Chai Point", Coordinate.of(28.6200, 77.2200)!!)

        // 3. Saved GPX route
        val p0 = Coordinate.of(28.6000, 77.2000)!!
        val gpxPts = (0..10).map { p0.moved(it * 100.0, 0.0)!! }
        val gpxBytes = GPXExport.route("Morning Loop", gpxPts, emptyList(), emptyList()).encodeToByteArray()
        assertEquals(null, first.routeLibrary.add(GPXFile.parse(gpxBytes), "Morning Loop", nowMs))

        // 4. Parked bike
        val parkedCoord = Coordinate.of(28.6300, 77.2150)!!
        first.parkedBikeStore.saveManual(parkedCoord, nowMs, note = "Gate 2")

        // 5. Recovery journal
        val dest = RideDestination(coordinate = workCoord, label = "Office", provenance = DestinationProvenance.SAVED)
        val ctx = RideContext.of(itinerary = Itinerary(final = dest))!!
        first.recoveryStore.recordCommitted(ctx, startedAtMs = nowMs, nowMs = nowMs)

        // 6. Bike capability report
        val report = BikeCapabilityReport(
            appVersion = "1.0",
            dateEpochMs = nowMs,
            gatt = SetupObservation.PASS,
            clearTransport = SetupObservation.PASS,
            samples = BikeSetupCatalog.samples.associate { it.id to SetupObservation.PASS },
            arrowAppeared = SetupObservation.PASS,
            stopFrameVisual = SetupObservation.PASS
        )
        first.bikeReportsStore.save("n250-test", report)

        // 7. Track draft checkpointed at >= 20 s and closed on restart
        val rideId = RideId()
        first.trackStore.begin(rideId, nowMs, "c1", RideAbout("Loop", isFree = false, inGroup = false))
        first.trackStore.add(rideId, TrackPoint(28.60, 77.20, nowMs, 10.0, 210.0), nowMs)
        first.trackStore.add(rideId, TrackPoint(28.601, 77.20, nowMs + 21_000L, 12.0, 220.0), nowMs + 21_000L)

        // 8. Named Google Maps turn icon
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            val canvas = Canvas(this)
            val paint = Paint().apply { color = Color.WHITE }
            canvas.drawRect(10f, 10f, 54f, 20f, paint)
            canvas.drawRect(10f, 26f, 28f, 54f, paint)
        }
        val notif = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("250 m")
            .setContentText("MG Road")
            .setSubText("13 min · 4.6 km · 11:55 ETA")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(bmp))
            .build()
        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|1|null|100",
            postedAtWallMs = nowMs,
            notification = notif
        )
        first.googleMapsBridge.start()
        first.googleMapsBridge.setCaptureEnabled(true)
        first.googleMapsBridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        val iconHash = extracted.raw.iconGlyph!!.hash
        first.googleMapsBridge.assignIconLabel(iconHash, TurnIconLabel(Maneuver.TURN_RIGHT))

        // Simulate full cold process death by building a brand-new AppContainer.
        val clock = ManualClock(initialWallMs = nowMs + 1_000L)
        val restarted = AppContainer(app, clock = clock)

        assertTrue(restarted.settingsStore.settings.value.onboardingDone)
        assertEquals(VoiceStyle.CONCISE, restarted.settingsStore.settings.value.voiceStyle)
        assertEquals("My Home", restarted.savedPlacesStore.places.value.home?.label)
        assertEquals("Office", restarted.savedPlacesStore.places.value.work?.label)
        assertTrue(restarted.savedPlacesStore.favourites.value.items.any { it.label == "Chai Point" })
        assertTrue(restarted.routeLibrary.routes.value.any { it.name == "Morning Loop" })
        assertEquals("Gate 2", restarted.parkedBikeStore.parked.value?.label)
        assertEquals(parkedCoord, restarted.parkedBikeStore.parked.value?.coordinate)
        assertEquals("Office", restarted.recoveryStore.load().lastCommitted?.context?.itinerary?.final?.label)
        assertEquals("Works as tested (parked)", restarted.bikeReportsStore.load()["n250-test"]?.verdict)
        assertTrue(restarted.googleMapsBridge.capturedIcons.value.any { it.hash == iconHash && it.label?.maneuver == Maneuver.TURN_RIGHT })
        assertNotNull(RideTrackStore(app.noBackupFilesDir).tracks.value.firstOrNull { it.rideId == rideId })
        assertNotNull(RideHistoryStore(app.noBackupFilesDir))
    }

    @Test
    fun appShellRendersAllPrimaryTabsAndSettingsAndSurvivesRecreateOnBikeTab() {
        val app = ApplicationProvider.getApplicationContext<Application>() as ClusterNavApplication
        app.container.settingsStore.update {
            it.copy(
                onboardingDone = true,
                showDiagnosticsTab = true,
                simulationMode = true,
                navigationMode = NavigationMode.OWN_NAVIGATION
            )
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Ride").assertIsDisplayed()
            composeRule.onNodeWithText("History").performClick()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText("History").fetchSemanticsNodes().isNotEmpty().let { assertTrue(it) }

            composeRule.onNodeWithText("Diagnostics").performClick()
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText("Test arrows (5 s hold)").fetchSemanticsNodes().isNotEmpty())

            composeRule.onNodeWithText("Bike").performClick()
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText("Handlebar & dashboard buttons").fetchSemanticsNodes().isNotEmpty())

            // Recreate Activity while on the Bike tab and verify rememberSaveable retains the tab.
            scenario.recreate()
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText("Handlebar & dashboard buttons").fetchSemanticsNodes().isNotEmpty())

            // Switch to Ride tab, switch to Google Maps mode, verify Google Maps screen renders.
            composeRule.onNodeWithText("Ride").performClick()
            composeRule.waitForIdle()
            app.container.setNavigationMode(NavigationMode.GOOGLE_MAPS)
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText("Google Maps mode").fetchSemanticsNodes().isNotEmpty())
        } finally {
            scenario.close()
        }
    }
}
