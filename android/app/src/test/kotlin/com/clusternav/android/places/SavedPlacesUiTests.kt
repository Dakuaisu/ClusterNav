package com.clusternav.android.places

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class SavedPlacesUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun homeWorkFavouritesAndRecentsAreSettableRenamedReplacedAndClearedFromRideScreen() {
        val dir = createTempDirectory("saved-places-ui").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        val store = SavedPlacesStore(dir)
        var changedCalls = 0
        store.onChanged = { changedCalls++ }

        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(null), FakeRawRouteEngine(), scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val ownNav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        val gm = GoogleMapsBridge(app, clock, coord, drivingSideProvider = { settings.settings.value.drivingSide.resolved() })

        try {
            val favCoord = Coordinate.of(28.6300, 77.2200)!!
            store.addFavourite("Cafe", favCoord)
            store.recordRecent("India Gate", Coordinate.of(28.6129, 77.2295)!!, enabled = true)

            composeRule.setContent {
                RideScreen(
                    settingsStore = settings,
                    ownNav = ownNav,
                    googleMapsBridge = gm,
                    packStore = packs,
                    placeLookup = AndroidPlaceLookup(app),
                    bikeLink = bike,
                    savedPlacesStore = store,
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {}
                )
            }

            composeRule.onNodeWithText("Home").assertIsDisplayed()
            composeRule.onNodeWithText("Work").assertIsDisplayed()
            composeRule.onNodeWithText("India Gate").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Cafe").performScrollTo().assertIsDisplayed()

            // Expand inline options row on Cafe -> Rename inline (no Popup/Dialog thrash).
            composeRule.onNodeWithContentDescription("Options for Cafe").performScrollTo().performClick()
            composeRule.onNodeWithText("Rename").performScrollTo().performClick()
            composeRule.onNodeWithTag("renameFavouriteField").performScrollTo().performTextReplacement("Cafe Express")
            composeRule.onNodeWithText("Save").performScrollTo().performClick()
            composeRule.waitForIdle()
            val renamed = store.favourites.value.items.first().label
            assertEquals("Cafe Express", renamed)

            // Set as Home via inline options.
            composeRule.onNodeWithContentDescription("Options for $renamed").performScrollTo().performClick()
            composeRule.onNodeWithText("Set as Home").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNotNull(store.places.value.home)
            assertEquals(1, changedCalls)

            // Edit Home -> Remove Home from full-screen ShortcutSetupSheet.
            composeRule.onNodeWithText("Search, coords or link").performScrollTo()
            composeRule.onNodeWithContentDescription("Edit Home").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Remove Home").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNull(store.places.value.home)
            assertEquals(2, changedCalls)

            // Tap Home pill to open full-screen ShortcutSetupSheet and set via coordinates.
            composeRule.onNodeWithText("Search, coords or link").performScrollTo()
            composeRule.onNodeWithText("Home").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Set Home").assertIsDisplayed()
            composeRule.onNodeWithTag("shortcutCoordsField").performScrollTo().performTextReplacement("28.6139, 77.2090")
            composeRule.onNodeWithText("Use coordinates").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Save Home").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNotNull(store.places.value.home)
            assertEquals(3, changedCalls)

            // Favourite deleteAt removes matching coordinate.
            store.deleteFavouriteAt(favCoord)
            assertEquals(0, store.favourites.value.items.size)
        } finally {
            ownNav.shutdown()
            dir.deleteRecursively()
        }
    }
}
