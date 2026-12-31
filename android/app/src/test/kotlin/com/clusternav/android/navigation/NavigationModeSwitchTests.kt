package com.clusternav.android.navigation

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.android.IntentHandlerTarget
import com.clusternav.android.MainActivity
import com.clusternav.android.MainTab
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.IncomingStatus
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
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

    @Test
    fun googleMapsRunningBlocksOwnNavAndDeepLinksAndQueuesSharedLinks() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val clock = ManualClock()
        val container = AppContainer(ctx, clock)
        container.locationSource.setForeground(true)
        container.settingsStore.update { it.copy(navigationMode = NavigationMode.GOOGLE_MAPS, simulationMode = false, recordRideHistory = true) }
        val home = Coordinate.of(28.61, 77.21)!!
        val work = Coordinate.of(28.65, 77.25)!!
        container.savedPlacesStore.setHome("Home", home)
        container.savedPlacesStore.setWork("Work", work)

        container.googleMapsBridge.start()
        assertTrue(container.googleMapsBridge.isRunning.value)

        // Direct OwnNav entry points blocked while Google Maps runs.
        assertEquals("Stop Google Maps mode first.", container.ownNavigation.freeRideBlocker())
        container.ownNavigation.askAboutFreeRide()
        assertFalse(container.ownNavigation.ui.value.asksAboutFreeRide)
        container.ownNavigation.startFreeRide()
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        container.ownNavigation.startSimulationRide()
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)

        val queuedItem = container.incomingInbox.add(
            IncomingItem(text = "cafe", receivedAtMs = clock.wallNowMs, coordinate = home, label = "Cafe"),
            clock.wallNowMs
        )
        container.incomingInbox.setStatus(queuedItem.id, IncomingStatus.RESERVED)
        container.ownNavigation.propose(home, "Cafe", inboxItemId = queuedItem.id)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        assertEquals(IncomingStatus.PENDING, container.incomingInbox.items.value.first { it.id == queuedItem.id }.status)

        container.ownNavigation.planTo(RideDestination(coordinate = home, label = "Home", provenance = DestinationProvenance.MANUAL))
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)

        // Deep links and shared links blocked/queued while Google Maps runs.
        val target = IntentHandlerTarget(onTab = {}, onOpenGroup = {})
        val beforeInbox = container.incomingInbox.items.value.size
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://ride"), container, target)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://home"), container, target)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://work"), container, target)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://open?ll=28.64,77.24&name=Stop"), container, target)
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        assertEquals(beforeInbox + 1, container.incomingInbox.items.value.size)
        assertTrue(container.incomingLinkRouter.handleSharedText("https://maps.google.com/?q=28.63,77.23"))
        assertEquals(OwnRidePhase.IDLE, container.ownNavigation.ui.value.phase)
        assertEquals(beforeInbox + 2, container.incomingInbox.items.value.size)
        assertTrue(container.googleMapsBridge.isRunning.value)

        // Active OwnNav blocks Google Maps start.
        container.googleMapsBridge.stop()
        assertFalse(container.googleMapsBridge.isRunning.value)

        // Idle Google Maps mode switches to OwnNavigation on home/ride deep link.
        var lastTab: MainTab? = null
        MainActivity.dispatchDeepLink(Uri.parse("n250ride://ride"), container, IntentHandlerTarget(onTab = { lastTab = it }, onOpenGroup = {}))
        assertEquals(NavigationMode.OWN_NAVIGATION, container.settingsStore.settings.value.navigationMode)
        assertEquals(MainTab.RIDE, lastTab)
        assertEquals(OwnRidePhase.FREE_RIDE, container.ownNavigation.ui.value.phase)

        container.googleMapsBridge.start()
        assertFalse("Google Maps must not start during FREE_RIDE", container.googleMapsBridge.isRunning.value)
        assertEquals(NavigationState.Stopped, container.googleMapsBridge.state.value.state)
        container.ownNavigation.endRide()

        container.ownNavigation.startSimulationRide()
        assertEquals(OwnRidePhase.NAVIGATING, container.ownNavigation.ui.value.phase)
        container.googleMapsBridge.start()
        assertFalse("Google Maps must not start during NAVIGATING", container.googleMapsBridge.isRunning.value)
        assertEquals(NavigationState.Stopped, container.googleMapsBridge.state.value.state)
        container.ownNavigation.endRide()
    }
}
