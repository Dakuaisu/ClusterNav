package com.clusternav.android.navigation

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.routing.StopPlanner
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class DestinationAndStopsTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun stopPlannerBestPositionPicksLowestDetourSlot() {
        val start = Coordinate.of(28.6000, 77.2000)!!
        val mid = Coordinate.of(28.6500, 77.2000)!!
        val end = Coordinate.of(28.7000, 77.2000)!!

        val earlyStop = Coordinate.of(28.6200, 77.2000)!!
        val lateStop = Coordinate.of(28.6800, 77.2000)!!
        assertEquals(0, StopPlanner.bestPosition(earlyStop, listOf(mid), start, end))
        assertEquals(1, StopPlanner.bestPosition(lateStop, listOf(mid), start, end))
    }

    @Test
    fun confirmationAndStopsEditorFlowFromRideScreen() {
        val dir = createTempDirectory("dest-stops-ui").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        val places = SavedPlacesStore(dir)
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), raw, scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val ownNav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val gm = GoogleMapsBridge(app, clock, coord, drivingSideProvider = { settings.settings.value.drivingSide.resolved() })

        try {
            location.acquire(LocationOwner.PLANNING)
            lm.simulateLocation(
                makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = SystemClock.elapsedRealtimeNanos() + 1_000_000_000L)
            )
            shadowOf(Looper.getMainLooper()).idle()

            // Saved stops placed deliberately out of order (far stop first, near stop second).
            places.addFavourite("Far Stop", Coordinate.of(28.6080, 77.2040)!!)
            places.addFavourite("Near Stop", Coordinate.of(28.6020, 77.2010)!!)

            ownNav.propose(
                coordinate = Coordinate.of(28.6100, 77.2050)!!,
                label = "Old Name",
                provenance = DestinationProvenance.SEARCH_RESULT
            )
            assertEquals(OwnRidePhase.CONFIRMING, ownNav.ui.value.phase)

            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = ownNav,
                    googleMapsBridge = gm,
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    savedPlacesStore = places,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {}
                )
            }

            composeRule.onNodeWithText("Destination").assertIsDisplayed()
            composeRule.onNodeWithTag("confirmLabelField").performTextReplacement("Connaught Place")
            composeRule.onNodeWithText("Save as favourite").performScrollTo().performClick()
            composeRule.onNodeWithText("Stops on the way").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Add both saved stops out of order, then use 2-step "Find a shorter order" -> "Use this order".
            composeRule.onNodeWithText("Far Stop").performScrollTo().performClick()
            composeRule.onNodeWithText("Near Stop").performScrollTo().performClick()
            composeRule.onNodeWithText("Find a shorter order").performScrollTo().performClick()
            composeRule.onNodeWithText("Use this order").performScrollTo().performClick()
            composeRule.onNodeWithText("Use stops").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Get routes").performScrollTo().performClick()
            val deadline = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals(OwnRidePhase.PREVIEW, ownNav.ui.value.phase)
            assertEquals("Connaught Place", ownNav.ui.value.destination?.label)
            assertEquals(listOf("Near Stop", "Far Stop"), ownNav.ui.value.stops.map { it.label })
            assertTrue(places.favourites.value.items.any { it.label == "Connaught Place" })

            // Preview "Add/Edit stops" lets rider edit stops directly from preview.
            composeRule.onNodeWithText("Add/Edit stops").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Stops (2/8)").assertIsDisplayed()
            composeRule.onNodeWithText("Use stops").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(OwnRidePhase.PREVIEW, ownNav.ui.value.phase)
        } finally {
            ownNav.shutdown()
            dir.deleteRecursively()
        }
    }
}
