package com.clusternav.android.googlemaps

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleMapsPollingTests {

    private fun navNotification(title: String, text: String, wallMs: Long, key: String = "nav-key", subText: String = "10 min · 3.1 km · 14:30") =
        ExtractedNotification(
            raw = RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = wallMs,
                isOngoing = true,
                title = title,
                text = text,
                subText = subText,
                notificationKey = key
            )
        )

    @Test
    fun pollsEveryTwoSecondsKeepingUnchangedTurnPastFiveSecondsAndClearsOnRules() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds))
        val location = AndroidLocationSource(app, clock)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val scope = TestScope(StandardTestDispatcher())

        var activeList = listOf(navNotification("200 m", "Turn left onto High St", clock.wallNowMs))
        var hasAccess = true

        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            activeNotificationsProvider = { activeList },
            accessCheckProvider = { hasAccess },
            locationSource = location
        )

        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        bridge.start()
        assertTrue(location.activeOwners.contains(LocationOwner.GOOGLE_MAPS))
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Advance 30 s in 2 s poll steps: unchanged notification MUST stay alive (unlike 5 s timeout!).
        repeat(15) {
            clock.advance(2.seconds)
            scope.advanceTimeBy(2_000L)
            scope.runCurrent()
            coordinator.tick()
            assertTrue("Expected guidance alive at ${(it + 1) * 2}s", coordinator.intent is DashboardIntent.Guidance)
        }

        // Move > 245 m past the 200 m turn -> must clear!
        clock.advance(2.seconds)
        lm.simulateLocation(makeGpsLocation(28.6030, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos + 32_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        assertTrue(bridge.state.value.statusDetail?.contains("moved", ignoreCase = true) == true)

        // Post new notification and lose notification access -> must clear!
        activeList = listOf(navNotification("500 m", "Turn right onto Ring Rd", clock.wallNowMs))
        clock.advance(2.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        hasAccess = false
        clock.advance(2.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        // Restore access & post, then remove notification -> must clear!
        hasAccess = true
        clock.advance(2.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        activeList = emptyList()
        clock.advance(2.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        // Stop releases location owner.
        bridge.stop()
        assertFalse(location.activeOwners.contains(LocationOwner.GOOGLE_MAPS))
    }

    @Test
    fun ignoresRemovalOfOtherGoogleMapsNotificationAndReadsExistingNavOnStart() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds))
        val scope = TestScope(StandardTestDispatcher())

        val downloadNotif = ExtractedNotification(
            raw = RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = clock.wallNowMs,
                isOngoing = true,
                title = "Downloading offline map",
                text = "Uttarakhand",
                notificationKey = "download-key"
            )
        )
        val navNotif = navNotification("300 m", "Turn right onto Ring Rd", clock.wallNowMs, key = "real-nav-key")

        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            activeNotificationsProvider = { listOf(downloadNotif, navNotif) },
            accessCheckProvider = { true }
        )

        // Reads the active navigation notification already present on start, skipping the download alert.
        bridge.start()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Removing the unrelated download notification MUST NOT clear the dashboard.
        bridge.onNotificationRemoved(GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE, "download-key")
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Removing the tracked navigation notification MUST clear the dashboard.
        bridge.onNotificationRemoved(GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE, "real-nav-key")
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
    }
}
