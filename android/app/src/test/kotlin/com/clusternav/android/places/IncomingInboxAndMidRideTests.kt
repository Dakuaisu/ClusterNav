package com.clusternav.android.places

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.IncomingStatus
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class IncomingInboxAndMidRideTests {

    @Test
    fun inboxResetsReservedOnReloadDedupsResolvesAndNeverInterruptsActiveRide() {
        val dir = createTempDirectory("inbox-midride").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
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
        val inbox = IncomingInbox(dir)
        val linkRouter = IncomingLinkRouter(inbox, ownNav, ShortLinkExpander(), clock, scope)

        try {
            // 1. Status RESERVED resets to PENDING on reload, and resolve removes duplicates.
            val item1 = IncomingItem(text = "short1", receivedAtMs = clock.wallNowMs, link = "https://maps.app.goo.gl/abc", label = "Spot", status = IncomingStatus.RESERVED)
            inbox.add(item1, clock.wallNowMs)
            val reloaded = IncomingInbox(dir)
            assertEquals(IncomingStatus.PENDING, reloaded.items.value.first().status)
            val destCoord = Coordinate.of(28.6200, 77.2100)!!
            reloaded.add(IncomingItem(text = "dup", receivedAtMs = clock.wallNowMs, coordinate = destCoord, label = "Spot"), clock.wallNowMs)
            assertEquals(2, reloaded.items.value.size)
            reloaded.resolve(item1.id, destCoord, "Spot")
            assertEquals(1, reloaded.items.value.size)

            // 2. Start an active ride.
            location.acquire(LocationOwner.PLANNING)
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()
            ownNav.planTo(RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Original Dest", provenance = DestinationProvenance.MANUAL))
            val deadline1 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline1) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            ownNav.startSelectedRoute()
            assertEquals(OwnRidePhase.NAVIGATING, ownNav.ui.value.phase)

            // 3. Sharing a new place DURING the ride MUST NOT interrupt the ride!
            val sharedCoord = Coordinate.of(28.6050, 77.2030)!!
            linkRouter.handleSharedText("https://maps.google.com/?q=28.6050,77.2030")
            assertEquals(OwnRidePhase.NAVIGATING, ownNav.ui.value.phase)
            assertEquals("Original Dest", ownNav.ui.value.destination?.label)
            assertNotNull(linkRouter.linkMessage.value)
            assertTrue(inbox.items.value.any { it.coordinate == sharedCoord })

            // 4. Replacing destination while riding commits atomically after routing succeeds.
            val replacement = RideDestination(coordinate = sharedCoord, label = "New Dest", provenance = DestinationProvenance.SHARED)
            clock.advanceSeconds(3)
            ownNav.replaceDestinationWhileRiding(replacement)
            val deadline2 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.destination?.label != "New Dest" && System.currentTimeMillis() < deadline2) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals("New Dest", ownNav.ui.value.destination?.label)
            assertEquals(OwnRidePhase.NAVIGATING, ownNav.ui.value.phase)
        } finally {
            ownNav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun waitingPlaceIsConsumedOnlyWhenAcceptedAndRestoredOnCancelOrFailure() {
        val dir = createTempDirectory("inbox-consume-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), raw, scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val inbox = IncomingInbox(dir)
        val ownNav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            incomingInbox = inbox
        )
        val linkRouter = IncomingLinkRouter(inbox, ownNav, ShortLinkExpander(), clock, scope)

        try {
            location.acquire(LocationOwner.PLANNING)
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            // 1. Open -> cancel during confirmation restores PENDING
            val destA = Coordinate.of(28.6150, 77.2050)!!
            val itemA = inbox.add(
                IncomingItem(text = "a", receivedAtMs = clock.wallNowMs, coordinate = destA, label = "Cafe A"),
                clock.wallNowMs
            )
            linkRouter.openItem(itemA)
            assertEquals(IncomingStatus.RESERVED, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.cancelDestination()
            assertEquals(
                "Cancelling confirmation must restore waiting place to PENDING",
                IncomingStatus.PENDING,
                inbox.items.value.first { it.id == itemA.id }.status
            )

            // 2. Open -> confirm -> preview -> cancel restores PENDING
            linkRouter.openItem(inbox.items.value.first { it.id == itemA.id })
            ownNav.confirmDestination("Cafe A")
            val deadline1 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline1) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals(IncomingStatus.RESERVED, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.cancelDestination()
            assertEquals(
                "Cancelling preview must restore waiting place to PENDING",
                IncomingStatus.PENDING,
                inbox.items.value.first { it.id == itemA.id }.status
            )

            // 3. Open -> confirm -> start consumes the waiting place
            clock.advanceSeconds(3)
            linkRouter.openItem(inbox.items.value.first { it.id == itemA.id })
            ownNav.confirmDestination("Cafe A")
            val deadline2 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline2) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertTrue("Expected route candidates before starting", ownNav.ui.value.candidates.isNotEmpty())
            assertEquals(IncomingStatus.RESERVED, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.startSelectedRoute()
            assertEquals(OwnRidePhase.NAVIGATING, ownNav.ui.value.phase)
            assertTrue(
                "Starting route must consume the waiting place",
                inbox.items.value.none { it.id == itemA.id }
            )

            // 4. Mid-ride replacement failure restores PENDING; success consumes
            val itemB = inbox.add(
                IncomingItem(text = "b", receivedAtMs = clock.wallNowMs, coordinate = Coordinate.of(28.6250, 77.2150)!!, label = "Cafe B"),
                clock.wallNowMs
            )
            clock.advanceSeconds(3)
            raw.handler = { throw com.clusternav.core.routing.OnDeviceEngineFailure.Engine(442, "no path") }
            ownNav.replaceDestinationWhileRiding(
                RideDestination(coordinate = itemB.coordinate!!, label = "Cafe B", provenance = DestinationProvenance.SHARED),
                inboxItemId = itemB.id
            )
            val deadline3 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.routeError == null && System.currentTimeMillis() < deadline3) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals(
                "Failed mid-ride replacement must restore waiting place to PENDING",
                IncomingStatus.PENDING,
                inbox.items.value.first { it.id == itemB.id }.status
            )

            raw.handler = { FakeRawRouteEngine.STRAIGHT_ROUTE_JSON }
            clock.advanceSeconds(3)
            ownNav.replaceDestinationWhileRiding(
                RideDestination(coordinate = itemB.coordinate, label = "Cafe B", provenance = DestinationProvenance.SHARED),
                inboxItemId = itemB.id
            )
            val deadline4 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.destination?.label != "Cafe B" && System.currentTimeMillis() < deadline4) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals("Cafe B", ownNav.ui.value.destination?.label)
            assertTrue(
                "Successful mid-ride replacement must consume waiting place",
                inbox.items.value.none { it.id == itemB.id }
            )
        } finally {
            ownNav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun previewInboxItemIsScopedToItsRideAndRestoredOnUnrelatedTransitionsAndCancelledReplacement() {
        val dir = createTempDirectory("inbox-scope-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val raw = FakeRawRouteEngine()
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), raw, scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "rec")) { false }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val inbox = IncomingInbox(dir)
        val routeLibrary = com.clusternav.android.persistence.RouteLibrary(File(dir, "routes"))
        val ownNav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            routeLibrary = routeLibrary,
            incomingInbox = inbox
        )
        val linkRouter = IncomingLinkRouter(inbox, ownNav, ShortLinkExpander(), clock, scope)
        try {
            location.acquire(LocationOwner.PLANNING)
            val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            shadowOf(Looper.getMainLooper()).idle()

            val destA = Coordinate.of(28.6150, 77.2050)!!
            val destB = Coordinate.of(28.6250, 77.2150)!!
            val itemA = inbox.add(IncomingItem(text = "a", receivedAtMs = clock.wallNowMs, coordinate = destA, label = "Cafe A"), clock.wallNowMs)

            // 1. Confirm A -> unrelated planTo(B) must restore A and starting B must NOT consume A
            linkRouter.openItem(itemA)
            ownNav.confirmDestination("Cafe A")
            val d1 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d1) {
                scope.runCurrent(); Thread.sleep(15)
            }
            clock.advanceSeconds(3)
            ownNav.planTo(RideDestination(coordinate = destB, label = "Other B", provenance = DestinationProvenance.MANUAL))
            assertEquals("Unrelated planTo must restore waiting place A to PENDING", IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
            val d2 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d2) {
                scope.runCurrent(); Thread.sleep(15)
            }
            ownNav.startSelectedRoute()
            assertTrue("Starting unrelated ride B must not consume waiting place A", inbox.items.value.any { it.id == itemA.id })
            assertEquals(IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.endRide()

            // 2. Confirm A -> startFreeRide() restores A
            clock.advanceSeconds(3)
            linkRouter.openItem(inbox.items.value.first { it.id == itemA.id })
            ownNav.confirmDestination("Cafe A")
            ownNav.startFreeRide(recording = false)
            assertEquals("startFreeRide must restore waiting place A to PENDING", IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.endRide()

            // 3. Confirm A -> simulation preview restores A
            clock.advanceSeconds(3)
            linkRouter.openItem(inbox.items.value.first { it.id == itemA.id })
            ownNav.confirmDestination("Cafe A")
            settings.update { it.copy(simulationMode = true) }
            ownNav.planTo(RideDestination(coordinate = destB, label = "Sim B", provenance = DestinationProvenance.MANUAL))
            assertEquals("Simulation preview must restore waiting place A to PENDING", IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.cancelDestination()
            settings.update { it.copy(simulationMode = false) }

            // 4. Confirm A -> rideRoute(savedRef) restores A
            val pts = listOf(Coordinate.of(28.6000, 77.2000)!!, Coordinate.of(28.6100, 77.2050)!!, destB)
            routeLibrary.add(com.clusternav.android.persistence.SavedRoute(name = "Loop", points = pts, distanceMetres = 3_000.0, createdAtMs = clock.wallNowMs))
            val savedRef = com.clusternav.core.session.SavedRouteRef(routeLibrary.routes.value.first().id, reversed = false)
            clock.advanceSeconds(3)
            linkRouter.openItem(inbox.items.value.first { it.id == itemA.id })
            ownNav.confirmDestination("Cafe A")
            clock.advanceSeconds(3)
            ownNav.rideRoute(savedRef)
            assertEquals("rideRoute must restore waiting place A to PENDING", IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
            ownNav.cancelDestination()

            // 5. Mid-ride queued replacement cancelled by endRide restores item to PENDING
            clock.advanceSeconds(3)
            ownNav.planTo(RideDestination(coordinate = destB, label = "Base", provenance = DestinationProvenance.MANUAL))
            val d3 = System.currentTimeMillis() + 3_000L
            while (ownNav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < d3) {
                scope.runCurrent(); Thread.sleep(15)
            }
            ownNav.startSelectedRoute()
            // Force 2s cooldown by issuing a rapid replacement right after another
            ownNav.replaceDestinationWhileRiding(RideDestination(coordinate = destA, label = "Temp", provenance = DestinationProvenance.MANUAL))
            ownNav.replaceDestinationWhileRiding(
                RideDestination(coordinate = destA, label = "Cafe A", provenance = DestinationProvenance.SHARED),
                inboxItemId = itemA.id
            )
            ownNav.endRide()
            assertEquals("Cancelled queued replacement must restore item A to PENDING", IncomingStatus.PENDING, inbox.items.value.first { it.id == itemA.id }.status)
        } finally {
            ownNav.shutdown()
            dir.deleteRecursively()
        }
    }
}
