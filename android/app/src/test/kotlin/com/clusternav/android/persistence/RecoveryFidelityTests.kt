package com.clusternav.android.persistence

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.routing.BlockedRoad
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.LegPhase
import com.clusternav.core.session.RecoveryJournal
import com.clusternav.core.session.RecoveryOffer
import com.clusternav.core.session.RecoveryPolicy
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryFidelityTests {

    @Test
    fun recoveryStorePersistsFinishedRides24hBlocksCorruptOrOversizedAndPrunesIndependently() {
        val dir = Files.createTempDirectory("rec-store-").toFile()
        val nowMs = 1_700_000_000_000L
        val store = RecoveryStore(dir, isEnabled = { true })
        val ride1 = RideContext.of(
            id = RideId(),
            itinerary = Itinerary(final = RideDestination(coordinate = Coordinate.of(28.65, 77.25)!!, label = "Fort", provenance = DestinationProvenance.MANUAL))
        )!!
        val ride2 = RideContext.of(
            id = RideId(),
            itinerary = Itinerary(final = RideDestination(coordinate = Coordinate.of(28.68, 77.28)!!, label = "Park", provenance = DestinationProvenance.MANUAL))
        )!!

        // Committed ride1 expired 25 h ago, pendingStart ride2 recorded 1 h ago -> independent pruning keeps ride2!
        store.recordCommitted(ride1, startedAtMs = nowMs - 26 * 3_600_000L, nowMs = nowMs - 25 * 3_600_000L)
        store.recordPendingStart(ride2, reason = "initial", nowMs = nowMs - 3_600_000L)
        val offer = store.pendingOffer(nowMs)
        assertTrue(offer is RecoveryOffer.UnfinishedStart)
        assertEquals(ride2.id, offer!!.rideId)
        assertNull((offer as RecoveryOffer.UnfinishedStart).previous)

        // Clearing ride2 persists finishedRides across reload so it is never re-offered
        store.clearRide(ride2.id, nowMs)
        val reloaded = RecoveryStore(dir, isEnabled = { true })
        reloaded.recordCommitted(ride2, startedAtMs = nowMs, nowMs = nowMs)
        assertNull("Finished ride must remain suppressed after restart for 24 h", reloaded.pendingOffer(nowMs + 1_000L))
        val after24h = nowMs + RecoveryPolicy.LIFETIME_MS + 1_000L
        reloaded.recordCommitted(ride2, startedAtMs = after24h, nowMs = after24h)
        assertNotNull("After 24 h finished suppression expires", reloaded.pendingOffer(after24h + 1_000L))

        // Corrupt file blocks writes until explicit discard
        val journalFile = File(dir, "recovery-journal.json")
        journalFile.writeText("{corrupt")
        val corrupt = RecoveryStore(dir, isEnabled = { true })
        assertNull(corrupt.pendingOffer(nowMs))
        assertTrue(corrupt.isBlocked)
        assertTrue("Blocked file must remain untouched", journalFile.readText() == "{corrupt")
        corrupt.recordCommitted(ride1, nowMs, nowMs)
        assertTrue("Must not overwrite blocked file", journalFile.readText() == "{corrupt")
        corrupt.discard()
        assertFalse(corrupt.isBlocked)
        assertFalse(journalFile.exists())

        // Oversized > 64 KiB file is also blocked
        journalFile.writeText("x".repeat(RecoveryStore.MAX_BYTES + 100))
        val big = RecoveryStore(dir, isEnabled = { true })
        assertNull(big.pendingOffer(nowMs))
        assertTrue(big.isBlocked)
        big.discard()

        // Unknown schemaVersion is blocked
        journalFile.writeText("""{"schemaVersion":99,"journal":{}}""")
        val future = RecoveryStore(dir, isEnabled = { true })
        assertNull(future.pendingOffer(nowMs))
        assertTrue(future.isBlocked)
        future.discard()
        assertEquals(RecoveryJournal.SCHEMA_VERSION, 1)
    }

    @Test
    fun resumeRecoveryOfferPreservesRideIdStartedAtPreferencesBlockedRoadsAndAtStopWithoutRouting() {
        val dir = Files.createTempDirectory("rec-nav-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app)
        settings.update { it.copy(simulationMode = false, recoveryEnabled = true, avoidTolls = false, avoidHighways = false) }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val location = AndroidLocationSource(app, clock)
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "recovery"), isEnabled = { settings.settings.value.recoveryEnabled })
        val heldRoutes = HeldRoutes(File(dir, "held"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})

        val rideId = RideId()
        val origStartMs = clock.wallNowMs - 600_000L
        val stop = RideDestination(coordinate = Coordinate.of(28.62, 77.22)!!, label = "Fuel", provenance = DestinationProvenance.MANUAL)
        val dest = RideDestination(coordinate = Coordinate.of(28.68, 77.28)!!, label = "Summit", provenance = DestinationProvenance.MANUAL)
        val atStopCtx = RideContext.of(
            id = rideId,
            itinerary = Itinerary(final = dest, stops = listOf(stop)),
            preferences = RoutePreferences(avoidTolls = true, avoidHighways = true),
            phase = LegPhase.AT_STOP
        )!!
        recovery.recordCommitted(atStopCtx, startedAtMs = origStartMs, nowMs = clock.wallNowMs - 60_000L)
        val block = BlockedRoad.of(listOf(Coordinate.of(28.63, 77.23)!!, Coordinate.of(28.64, 77.24)!!))!!
        heldRoutes.holdActive(rideId, listOf(Coordinate.of(28.60, 77.20)!!, Coordinate.of(28.62, 77.22)!!), listOf(block), clock.wallNowMs)

        val nav = OwnNavigationController(
            context = app,
            clock = clock,
            location = location,
            router = router,
            packs = packs,
            coordinator = coord,
            bikeLink = bike,
            settingsStore = settings,
            recoveryStore = recovery,
            voice = voice,
            scope = scope,
            heldRoutes = heldRoutes
        )
        var resumedId: RideId? = null
        var resumedStartedMs = 0L
        nav.onRideResumed = { ctx, started ->
            resumedId = ctx.id
            resumedStartedMs = started
        }
        try {
            assertNotNull(nav.ui.value.recoveryOffer)
            nav.resumeRecoveryOffer()
            assertEquals("AT_STOP recovery must restore directly without routing", OwnRidePhase.AT_STOP, nav.ui.value.phase)
            assertEquals(rideId, nav.ui.value.activeContext?.id)
            assertEquals(rideId, resumedId)
            assertEquals(origStartMs, resumedStartedMs)
            assertTrue("Preferences must be restored", settings.settings.value.avoidTolls)
            assertTrue("Preferences must be restored", settings.settings.value.avoidHighways)
            assertEquals(1, nav.ui.value.blockedRoadsCount)
        } finally {
            nav.shutdown()
        }
    }
}
