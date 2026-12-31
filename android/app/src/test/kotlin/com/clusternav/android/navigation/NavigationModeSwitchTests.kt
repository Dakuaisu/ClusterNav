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

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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

    @Test
    fun switchingToGoogleMapsPreservesGuidedAtStopAndFreeRideHistoryWithoutOpeningHistoryOrDoubleCompleting() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        val dir = java.nio.file.Files.createTempDirectory("mode-history-").toFile()
        try {
            val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
            val container = AppContainer(ctx, clock)
            container.historyStore.clearAll()
            container.trackStore.clearAll()
            container.recoveryStore.clearAll()
            container.locationSource.setForeground(true)
            container.settingsStore.update {
                it.copy(
                    navigationMode = NavigationMode.OWN_NAVIGATION,
                    simulationMode = false,
                    recordRideHistory = true,
                    recordGpsTracks = true,
                    recoveryEnabled = true
                )
            }
            var freeRideOpenedHistory = false
            container.ownNavigation.onFreeRideSaved = { freeRideOpenedHistory = true }

            // 1. Guided ride (>60 s) -> switch to GOOGLE_MAPS saves history & track as ENDED_BY_RIDER and clears recovery
            val tiles = FakeRawRouteEngine.sampleTiles(java.io.File(dir, "tiles"))
            val testScope = kotlinx.coroutines.test.TestScope(kotlinx.coroutines.test.UnconfinedTestDispatcher())
            val localNav = OwnNavigationController(
                ctx, clock, container.locationSource,
                OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), testScope),
                com.clusternav.android.packs.OfflinePackStore(java.io.File(dir, "packs"), null, scope = testScope),
                container.coordinator, container.bikeLink, container.settingsStore, container.recoveryStore,
                container.ownNavigation.voice, testScope
            )
            val completedIds = mutableListOf<com.clusternav.core.session.RideId>()
            localNav.onRideStarted = container.ownNavigation.onRideStarted
            localNav.onRideAdmittedFix = container.ownNavigation.onRideAdmittedFix
            localNav.onRideLocationSample = container.ownNavigation.onRideLocationSample
            localNav.onRideResumed = container.ownNavigation.onRideResumed
            localNav.onRideArrived = container.ownNavigation.onRideArrived
            localNav.onRideCompleted = { rc, startMs, dist ->
                completedIds.add(rc.id)
                container.ownNavigation.onRideCompleted?.invoke(rc, startMs, dist)
            }
            localNav.onRideEnded = container.ownNavigation.onRideEnded
            localNav.onFreeRideStarted = container.ownNavigation.onFreeRideStarted
            localNav.onFreeRideEnded = container.ownNavigation.onFreeRideEnded
            localNav.onFreeRideSaved = { freeRideOpenedHistory = true }

            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            container.locationSource.acquire(com.clusternav.android.location.LocationOwner.PLANNING)
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            localNav.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Office", provenance = DestinationProvenance.MANUAL))
            val deadline = System.currentTimeMillis() + 3_000L
            while (localNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15)
            }
            assertTrue("Expected route candidate", localNav.ui.value.candidates.isNotEmpty())
            localNav.startSelectedRoute()
            val guidedId = localNav.ui.value.activeContext!!.id
            clock.advance(kotlin.time.Duration.parse("75s"))
            lm.simulateLocation(makeGpsLocation(28.6010, 77.2010, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 75_000_000_000L))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // Simulates AppContainer.setNavigationMode(GOOGLE_MAPS) -> localNav.stop()
            localNav.stop()
            val savedGuided = container.historyStore.rides.value.firstOrNull { it.id == guidedId }
            assertTrue("Guided ride must be saved when switching to Google Maps", savedGuided != null)
            assertEquals(com.clusternav.core.history.RideSummary.Outcome.ENDED_BY_RIDER, savedGuided!!.outcome)
            assertTrue("Guided track must be saved", container.trackStore.tracks.value.any { it.rideId == guidedId })
            assertNull("Recovery offer must be cleared", container.recoveryStore.pendingOffer(clock.wallNowMs))

            // 2. AT_STOP ride (>60 s) -> stop() saves history & clears recovery
            val stopCtx = com.clusternav.core.session.RideContext.of(
                itinerary = com.clusternav.core.session.Itinerary(
                    final = RideDestination(coordinate = Coordinate.of(28.6200, 77.2100)!!, label = "Home", provenance = DestinationProvenance.MANUAL),
                    stops = listOf(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Stop", provenance = DestinationProvenance.MANUAL))
                )
            )!!.let {
                val r = com.clusternav.core.session.ItineraryPolicy.arrival(it)
                (r as com.clusternav.core.session.ItineraryPolicy.Arrival.ReachedStop).context
            }
            container.recoveryStore.recordCommitted(stopCtx, clock.wallNowMs, clock.wallNowMs)
            localNav.refreshRecoveryOffer()
            localNav.resumeRecoveryOffer()
            assertEquals(OwnRidePhase.AT_STOP, localNav.ui.value.phase)
            clock.advance(kotlin.time.Duration.parse("75s"))
            localNav.stop()
            assertTrue("AT_STOP ride must be saved when switching to Google Maps", container.historyStore.rides.value.any { it.id == stopCtx.id })

            // 3. Free ride (>60 s) -> stop() saves history WITHOUT firing onFreeRideSaved
            localNav.startFreeRide(recording = true)
            val freeId = localNav.ui.value.freeRide!!.rideId
            clock.advance(kotlin.time.Duration.parse("75s"))
            lm.simulateLocation(makeGpsLocation(28.6020, 77.2020, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos + 225_000_000_000L))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            localNav.stop()
            assertTrue("Free ride must be saved on mode switch", container.historyStore.rides.value.any { it.id == freeId })
            assertFalse("Mode switch must NOT open History tab", freeRideOpenedHistory)

            // 4. Verify completedIds recorded guided + atStop (never double-counted on stop)
            assertEquals(2, completedIds.size)
            localNav.shutdown()
        } finally {
            dir.deleteRecursively()
        }
    }
}
