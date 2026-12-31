package com.clusternav.android

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.ui.settings.LicenceScreen
import com.clusternav.core.domain.ManualClock
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveTabletFixesTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun licenceScreenLoadsOfflineNoticesAndShowsMapLibreAndroidVersion() {
        composeRule.setContent {
            LicenceScreen(onBack = {}, ioDispatcher = Dispatchers.Unconfined)
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("PolyForm Noncommercial License 1.0.0", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("Offline maps").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("## MapLibre Native Android 13.9.0", substring = true))
        composeRule.onAllNodesWithText("MapLibre Native Android 13.9.0", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun locationSourceTracksSystemLocationEnabledAcrossModeChangedBroadcast() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = shadowOf(lm)
        shadowLm.setLocationEnabled(true)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val source = AndroidLocationSource(app, ManualClock()).apply { setForeground(true) }
        source.acquire(LocationOwner.RIDE_TAB)
        try {
            assertTrue("Expected locationEnabled true initially", source.locationEnabled.value)

            shadowLm.setLocationEnabled(false)
            app.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Expected locationEnabled false after MODE_CHANGED off", source.locationEnabled.value)

            shadowLm.setLocationEnabled(true)
            app.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Expected locationEnabled true after MODE_CHANGED on", source.locationEnabled.value)
        } finally {
            source.release(LocationOwner.RIDE_TAB)
        }
    }
}
