package com.clusternav.android.navigation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.link.ClusterChannel
import com.clusternav.android.ble.ScriptedBikeTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationModeSwitchTests {

    @Test
    fun inactiveGoogleMapsStopMustNotEndActiveOwnNavigationSession() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        val bike = ScriptedBikeTransport(clock, container.coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)

        container.ownNavigation.startSimulationRide()
        val activeSession = container.coordinator.session
        assertTrue(activeSession != null)

        // Calling stop() on inactive Google Maps must NOT end OwnNavigation's coordinator session.
        container.googleMapsBridge.stop()
        assertEquals(activeSession, container.coordinator.session)
        container.ownNavigation.stop()
    }

    @Test
    fun switchingFromOwnNavigationToGoogleMapsStopsOwnSourceAndClearsDashboard() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        val bike = ScriptedBikeTransport(clock, container.coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)

        container.ownNavigation.startSimulationRide()
        assertEquals(OwnRidePhase.NAVIGATING, container.ownNavigation.ui.value.phase)

        container.setNavigationMode(NavigationMode.GOOGLE_MAPS)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        assertNull(container.coordinator.session)
        assertTrue(bike.writtenPackets.last { it.first == ClusterChannel.NAVIGATION }.second.contentEquals(TbtFrame.stop()))
    }

    @Test
    fun switchingFromGoogleMapsToOwnNavigationStopsBridgeAndIgnoresLaterPosts() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        val bike = ScriptedBikeTransport(clock, container.coordinator)
        bike.startScan()
        bike.connect(bike.discovered.value.first().id)

        container.googleMapsBridge.start()
        assertTrue(container.googleMapsBridge.isRunning.value)
        container.googleMapsBridge.onNotificationPosted(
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
        assertTrue(container.coordinator.intent.isGuidance)

        container.setNavigationMode(NavigationMode.OWN_NAVIGATION)
        assertFalse(container.googleMapsBridge.isRunning.value)
        assertNull(container.coordinator.session)
        assertTrue(bike.writtenPackets.last { it.first == ClusterChannel.NAVIGATION }.second.contentEquals(TbtFrame.stop()))

        // Later Google Maps notifications must NOT affect the dashboard.
        container.googleMapsBridge.onNotificationPosted(
            RawNavigationNotification(
                packageName = "com.google.android.apps.maps",
                isOngoing = true,
                title = "200 m",
                text = "Turn left onto Park Road",
                subText = "4 min · 1 km · 10:00",
                bigText = null,
                infoText = null,
                postedAtWallMs = clock.wallNowMs
            )
        )
        assertFalse(container.coordinator.intent.isGuidance)
    }
}
