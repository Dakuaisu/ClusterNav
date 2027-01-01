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
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Removing the tracked navigation notification MUST clear the dashboard.
        bridge.onNotificationRemoved(GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE, "real-nav-key")
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
    }

    @Test
    fun restartingModeDoesNotReviveStaleOrMovedPastTurnAndRemovalWhileStoppedClearsGuard() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds))
        val location = AndroidLocationSource(app, clock)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val scope = TestScope(StandardTestDispatcher())

        val startWall = clock.wallNowMs
        var activeList = listOf(navNotification("200 m", "Turn left onto High St", startWall, subText = "10 min · 3.1 km · 14:30"))

        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            activeNotificationsProvider = { activeList },
            accessCheckProvider = { true },
            locationSource = location
        )

        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        bridge.start()
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Advance 180 s with countdown changes only -> must become STALE_UNCHANGED.
        clock.advance(120.seconds)
        activeList = listOf(navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "8 min · 2.5 km · 14:30"))
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        clock.advance(60.seconds)
        activeList = listOf(navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "7 min · 2.2 km · 14:30"))
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue("Expected clear after 180s unchanged turn", coordinator.intent is DashboardIntent.Clear)

        // Stopping and restarting mode must NOT revive the stale notification.
        bridge.stop()
        bridge.start()
        assertTrue("Restarting mode must keep stale notification cleared", coordinator.intent is DashboardIntent.Clear)

        // Removal while stopped must NOT clear guard against the same turn; a changed turn renews guidance.
        bridge.stop()
        bridge.onNotificationRemoved(GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE, "nav-key")
        scope.runCurrent()
        activeList = listOf(navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "7 min · 2.2 km · 14:30"))
        bridge.start()
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos + 180_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue("Re-posting the same stale turn after removal must stay cleared", coordinator.intent is DashboardIntent.Clear)

        activeList = listOf(navNotification("150 m", "Turn left onto High St", clock.wallNowMs, subText = "7 min · 2.2 km · 14:30"))
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue("A changed turn after removal must show guidance", coordinator.intent is DashboardIntent.Guidance)

        // Move past turn -> cleared; stop/start must stay cleared.
        clock.advance(2.seconds)
        lm.simulateLocation(makeGpsLocation(28.6030, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos + 182_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
        bridge.start()
        assertTrue("Restarting mode must keep moved-past turn cleared", coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
    }

    @Test
    fun newKeyEmptyPollAfterDisconnectAndTransientClearDoNotReviveStaleTurn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds))
        val location = AndroidLocationSource(app, clock)
        val scope = TestScope(StandardTestDispatcher())
        var activeList: List<ExtractedNotification> = listOf(
            navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "10 min · 3.1 km · 14:30").let {
                it.copy(raw = it.raw.copy(notificationKey = "k1"))
            }
        )
        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            activeNotificationsProvider = { activeList },
            accessCheckProvider = { true },
            locationSource = location
        )

        bridge.start()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Become stale after 180 s unchanged.
        clock.advance(180.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        // 1. New notification key with identical turn/road/distance must NOT revive it.
        val sameTurnNewKey = navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "9 min · 2.8 km · 14:30").let {
            it.copy(raw = it.raw.copy(notificationKey = "k2"))
        }
        activeList = listOf(sameTurnNewKey)
        bridge.onNotificationPosted(sameTurnNewKey.raw, null)
        scope.runCurrent()
        assertTrue("New notification key must not revive stale turn", coordinator.intent is DashboardIntent.Clear)

        // 2. Empty poll during/after listener interruption must NOT clear freshness guard.
        bridge.onListenerDisconnected()
        scope.runCurrent()
        activeList = emptyList()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        activeList = listOf(sameTurnNewKey)
        bridge.onNotificationPosted(sameTurnNewKey.raw, null)
        scope.runCurrent()
        assertTrue("Replay after listener interruption must stay cleared", coordinator.intent is DashboardIntent.Clear)

        // 3. Transient unrecognized Clear must NOT clear freshness guard.
        val transient = navNotification("200 m", "Head southwest", clock.wallNowMs, subText = "9 min · 2.8 km · 14:30")
        bridge.onNotificationPosted(transient.raw, null)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        bridge.onNotificationPosted(sameTurnNewKey.raw, null)
        scope.runCurrent()
        assertTrue("Replay after transient Clear must stay cleared", coordinator.intent is DashboardIntent.Clear)

        // 4. Genuine distance change renews guidance.
        val changed = navNotification("150 m", "Turn left onto High St", clock.wallNowMs, subText = "9 min · 2.8 km · 14:30")
        activeList = listOf(changed)
        bridge.onNotificationPosted(changed.raw, null)
        scope.runCurrent()
        assertTrue("Changed distance must renew guidance", coordinator.intent is DashboardIntent.Guidance)
        bridge.stop()
    }

    @Test
    fun emptyPollAfterReconnectAndRemovalDoNotReviveStaleTurnAndMovedPastSurvivesGpsLoss() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val baseNanos = android.os.SystemClock.elapsedRealtimeNanos()
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds))
        val location = AndroidLocationSource(app, clock)
        val scope = TestScope(StandardTestDispatcher())
        var activeList: List<ExtractedNotification> = listOf(
            navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "10 min · 3.1 km · 14:30")
        )
        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT },
            scope = scope,
            activeNotificationsProvider = { activeList },
            accessCheckProvider = { true },
            locationSource = location
        )

        bridge.start()
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        // Become stale after 180 s unchanged.
        clock.advance(180.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        // Listener disconnects, reconnects, one empty poll runs, then the same turn is posted again.
        bridge.onListenerDisconnected()
        bridge.onListenerConnected()
        activeList = emptyList()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        val sameTurn = navNotification("200 m", "Turn left onto High St", clock.wallNowMs, subText = "9 min · 2.8 km · 14:30")
        activeList = listOf(sameTurn)
        bridge.onNotificationPosted(sameTurn.raw, null)
        scope.runCurrent()
        assertTrue("Re-posting stale turn after reconnect + empty poll must stay cleared", coordinator.intent is DashboardIntent.Clear)

        // Explicit removal must not clear the guard against the exact same turn either.
        bridge.onNotificationRemoved(GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE, sameTurn.raw.notificationKey)
        scope.runCurrent()
        bridge.onNotificationPosted(sameTurn.raw, null)
        scope.runCurrent()
        assertTrue("Re-posting stale turn after removal must stay cleared", coordinator.intent is DashboardIntent.Clear)

        // A changed turn renews guidance, then moving past it latches MOVED_PAST_TURN even after GPS expires.
        val nextTurn = navNotification("200 m", "Turn right onto Ring Rd", clock.wallNowMs, subText = "9 min · 2.8 km · 14:30")
        activeList = listOf(nextTurn)
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos + 180_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        bridge.onNotificationPosted(nextTurn.raw, null)
        scope.runCurrent()
        assertTrue("Changed turn must renew guidance", coordinator.intent is DashboardIntent.Guidance)

        clock.advance(2.seconds)
        lm.simulateLocation(makeGpsLocation(28.6030, 77.2000, clock.wallNowMs, accuracyM = 10f, elapsedNanos = baseNanos + 182_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        assertTrue("Moving past turn must clear dashboard", coordinator.intent is DashboardIntent.Clear)

        // Advance past LocationAdmission.MAX_AGE (5 s) so GPS fix is lost/expired.
        clock.advance(10.seconds)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        bridge.onNotificationPosted(nextTurn.raw, null)
        scope.runCurrent()
        assertTrue("MOVED_PAST_TURN must stay cleared after GPS is lost", coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
    }

    @Test
    fun listenerDoesNotExtractOrReadActiveNotificationsWhileGoogleMapsModeIsStopped() {
        val app = ApplicationProvider.getApplicationContext<Application>() as com.clusternav.android.ClusterNavApplication
        val bridge = app.container.googleMapsBridge
        bridge.stop()
        assertFalse(bridge.isRunning.value)

        val svc = org.robolectric.Robolectric.buildService(ClusterNotificationListener::class.java).create().get()
        svc.onListenerConnected()
        assertEquals(emptyList<ExtractedNotification>(), ClusterNotificationListener.activeNotificationsProvider?.invoke())

        val notif = android.app.Notification.Builder(app, "nav")
            .setContentTitle("250 m")
            .setContentText("Turn right onto Ring Rd")
            .setSubText("10 min · 3.1 km · 14:30")
            .setCategory(android.app.Notification.CATEGORY_NAVIGATION)
            .setOngoing(true)
            .build()
        val sbn = android.service.notification.StatusBarNotification(
            GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            1,
            null,
            1000,
            0,
            0,
            notif,
            android.os.Process.myUserHandle(),
            System.currentTimeMillis()
        )
        bridge.setCaptureEnabled(true)
        try {
            // While stopped, listener MUST skip extraction and capture.
            svc.onNotificationPosted(sbn)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("Stopped mode must not capture posted notifications", 0, bridge.captureCount.value)
            assertFalse(app.container.coordinator.intent is DashboardIntent.Guidance)

            // Once Google Maps mode starts, listener extracts and forwards posted notifications.
            bridge.start()
            svc.onNotificationPosted(sbn)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("Active mode must capture and forward posted notifications", 1, bridge.captureCount.value)
            assertTrue(
                "Expected Guidance intent, got ${app.container.coordinator.intent} / state=${bridge.state.value}",
                app.container.coordinator.intent is DashboardIntent.Guidance
            )

            // onNotificationRemoved still runs unguarded when stopped.
            bridge.stop()
            svc.onNotificationRemoved(sbn)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        } finally {
            bridge.setCaptureEnabled(false)
            bridge.clearCapture()
            bridge.stop()
            svc.onListenerDisconnected()
        }
    }
}
