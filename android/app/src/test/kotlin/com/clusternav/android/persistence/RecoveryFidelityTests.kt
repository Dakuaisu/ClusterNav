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
import kotlinx.coroutines.test.runCurrent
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

        // Empty or malformed JSON objects or unknown keys must be treated as damaged, not empty journals
        for (
            bad in listOf(
                "{}",
                """{"garbage":123}""",
                """{"schemaVersion":1}""",
                """{"schemaVersion":1,"journal":{}}""",
                """{"schemaVersion":1,"extra":true,"journal":{"lastCommitted":null,"pendingStart":null}}""",
                """{"schemaVersion":1,"journal":{"lastCommitted":null,"pendingStart":null,"extra":1}}""",
                """{"lastCommitted":null,"pendingStart":null,"extra":1}"""
            )
        ) {
            journalFile.writeText(bad)
            val badStore = RecoveryStore(dir, isEnabled = { true })
            assertNull("Malformed payload $bad must not offer recovery", badStore.pendingOffer(nowMs))
            assertTrue("Malformed payload $bad must set isBlocked", badStore.isBlocked)
            assertEquals("Malformed payload $bad must not be overwritten", bad, journalFile.readText())
            badStore.recordCommitted(ride1, nowMs, nowMs)
            assertEquals("Malformed payload $bad must not be overwritten on write", bad, journalFile.readText())
            badStore.discard()
            assertFalse(badStore.isBlocked)
        }

        // Valid unwrapped legacy journal still loads cleanly
        val legacyJournal = RecoveryJournal(
            lastCommitted = com.clusternav.core.session.RideIntent(
                context = ride1,
                startedAtMs = nowMs - 60_000L,
                checkpointAtMs = nowMs - 10_000L
            )
        )
        val legacyJson = kotlinx.serialization.json.Json { encodeDefaults = true }
            .encodeToString(RecoveryJournal.serializer(), legacyJournal)
        journalFile.writeText(legacyJson)
        val legacyStore = RecoveryStore(dir, isEnabled = { true })
        assertFalse("Valid legacy journal should load", legacyStore.isBlocked)
        assertNotNull("Valid legacy journal should offer recovery", legacyStore.pendingOffer(nowMs))
        legacyStore.discard()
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
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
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

    @Test
    fun resumeRecoveryOfferContinuesSameRideRecordingAndBlockedRoadsForNormalAndSavedRoute() {
        val dir = Files.createTempDirectory("rec-continue-").toFile()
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
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "recovery"), isEnabled = { settings.settings.value.recoveryEnabled })
        val heldRoutes = HeldRoutes(File(dir, "held"))
        val historyStore = RideHistoryStore(File(dir, "hist"))
        val trackStore = RideTrackStore(File(dir, "tracks"))
        val routeLibrary = RouteLibrary(File(dir, "routes"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})

        val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        location.acquire(com.clusternav.android.location.LocationOwner.PLANNING)
        lm.simulateLocation(
            com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // Case 1: Normal route recovery preserves RideId, blockedRoads, history & track points across startSelectedRoute()
        val rideId1 = RideId()
        val startMs1 = clock.wallNowMs - 300_000L
        val dest1 = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
        val ctx1 = RideContext.of(id = rideId1, itinerary = Itinerary(final = dest1))!!
        recovery.recordCommitted(ctx1, startedAtMs = startMs1, nowMs = clock.wallNowMs - 60_000L)
        val block1 = BlockedRoad.of(listOf(Coordinate.of(28.6040, 77.2020)!!, Coordinate.of(28.6060, 77.2030)!!))!!
        heldRoutes.holdActive(rideId1, listOf(Coordinate.of(28.6000, 77.2000)!!, Coordinate.of(28.6100, 77.2050)!!), listOf(block1), clock.wallNowMs)

        historyStore.begin(rideId1, startedAtMs = startMs1, nowMs = startMs1, title = "Fort")
        historyStore.record(
            com.clusternav.core.history.RideSummary(
                id = rideId1,
                title = "Fort",
                startedAtMs = startMs1,
                lastObservedAtMs = clock.wallNowMs - 60_000L,
                activeSeconds = 240.0,
                estimatedMetres = 1_800.0,
                outcome = com.clusternav.core.history.RideSummary.Outcome.INTERRUPTED,
                revision = 2,
                consentEpoch = "local"
            ),
            nowMs = clock.wallNowMs - 60_000L
        )
        trackStore.begin(rideId1, startedAtMs = startMs1)
        trackStore.add(rideId1, com.clusternav.core.history.TrackPoint(28.6000, 77.2000, startMs1), startMs1)
        trackStore.add(rideId1, com.clusternav.core.history.TrackPoint(28.6020, 77.2010, startMs1 + 10_000L), startMs1 + 10_000L)
        trackStore.checkpoint(rideId1, startMs1 + 20_000L)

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
            routeLibrary = routeLibrary,
            heldRoutes = heldRoutes
        )
        var startedCount = 0
        var resumedCount = 0
        var resumedId: RideId? = null
        var resumedStartMs = 0L
        nav.onRideStarted = { startedCount += 1 }
        nav.onRideResumed = { ctx, started ->
            resumedCount += 1
            resumedId = ctx.id
            resumedStartMs = started
            historyStore.resume(ctx.id, started, 0.0, 0.0, clock.wallNowMs, title = ctx.itinerary.final.label)
            trackStore.resume(ctx.id)
        }
        try {
            nav.resumeRecoveryOffer()
            val deadline1 = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline1) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals("Resumed preview must preserve blockedRoadsCount", 1, nav.ui.value.blockedRoadsCount)
            assertEquals("onRideResumed must wait until Start is tapped", 0, resumedCount)

            nav.startSelectedRoute()
            assertEquals(OwnRidePhase.NAVIGATING, nav.ui.value.phase)
            assertEquals("Must NOT call onRideStarted for a resumed ride", 0, startedCount)
            assertEquals(1, resumedCount)
            assertEquals(rideId1, nav.ui.value.activeContext?.id)
            assertEquals(rideId1, resumedId)
            assertEquals(startMs1, resumedStartMs)
            assertEquals(1, nav.ui.value.blockedRoadsCount)
            trackStore.add(rideId1, com.clusternav.core.history.TrackPoint(28.6030, 77.2015, clock.wallNowMs), clock.wallNowMs)
            val continued = trackStore.load(rideId1)
            assertNotNull(continued)
            assertEquals("Must keep previous track points and append new point", 3, continued!!.points.size)
            assertTrue("Segment break must be marked after resume", continued.points.last().newSegment)

            val finishedSummary = historyStore.finish(rideId1, com.clusternav.core.history.RideSummary.Outcome.COMPLETED, clock.wallNowMs)
            assertNotNull(finishedSummary)
            assertEquals(1_800.0, finishedSummary!!.estimatedMetres, 0.01)
            nav.endRide(userEnded = true)

            // Case 2: Saved GPX route recovery preserves original RideId and blockedRoads
            val gpxPts = (0..12).map { i ->
                Coordinate.of(28.6000 + i * 0.0010, 77.2000 + i * 0.0005)!!
            }
            val gpxXml = com.clusternav.core.routing.GPXExport.route("Hill Loop", gpxPts, emptyList(), emptyList())
            val gpxFile = com.clusternav.core.routing.GPXFile.parse(gpxXml.toByteArray(Charsets.UTF_8))
            assertEquals(null, routeLibrary.add(gpxFile, "Hill Loop", clock.wallNowMs))
            val savedId = routeLibrary.routes.value.first().id
            val ref = com.clusternav.core.session.SavedRouteRef(savedId, reversed = false)
            val rideId2 = RideId()
            val startMs2 = clock.wallNowMs - 180_000L
            val ctx2 = RideContext.of(
                id = rideId2,
                itinerary = Itinerary(final = RideDestination(coordinate = gpxPts.last(), label = "Hill Loop", provenance = DestinationProvenance.SAVED)),
                savedRoute = ref
            )!!
            recovery.recordCommitted(ctx2, startedAtMs = startMs2, nowMs = clock.wallNowMs - 30_000L)
            heldRoutes.holdActive(rideId2, gpxPts, listOf(block1), clock.wallNowMs)
            nav.refreshRecoveryOffer()
            startedCount = 0
            resumedCount = 0
            clock.advanceSeconds(3)
            nav.resumeRecoveryOffer()
            val deadline2 = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.candidates.isEmpty() && System.currentTimeMillis() < deadline2) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertEquals("Saved route recovery must preserve RideId in preview", rideId2, nav.ui.value.activeContext?.id)
            assertEquals("Saved route recovery must preserve blockedRoadsCount", 1, nav.ui.value.blockedRoadsCount)
            nav.startSelectedRoute()
            assertEquals(0, startedCount)
            assertEquals(1, resumedCount)
            assertEquals(rideId2, nav.ui.value.activeContext?.id)
            assertEquals(ref, nav.ui.value.activeContext?.savedRoute)
            assertEquals(1, nav.ui.value.blockedRoadsCount)
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingOrReplacingPlanClearsPendingStartSoRestartDoesNotReOfferIt() {
        val dir = Files.createTempDirectory("rec-cancel-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false, recoveryEnabled = true) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recoveryDir = File(dir, "recovery")
        val recovery = RecoveryStore(recoveryDir, isEnabled = { settings.settings.value.recoveryEnabled })
        val routeLibrary = RouteLibrary(File(dir, "routes"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(
            app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope,
            routeLibrary = routeLibrary
        )
        try {
            val dest = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort", provenance = DestinationProvenance.MANUAL)
            // 1. cancelDestination clears pendingStart
            nav.planTo(dest)
            assertNotNull(RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))
            nav.cancelDestination()
            assertNull("cancelDestination must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))

            // 2. propose clears pendingStart
            nav.planTo(dest)
            nav.propose(dest.coordinate, "New")
            assertNull("propose must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))

            // 3. startFreeRide clears pendingStart
            nav.planTo(dest)
            nav.startFreeRide(recording = false)
            assertNull("startFreeRide must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))
            nav.endRide()

            // 4. simulation preview clears pendingStart
            nav.planTo(dest)
            settings.update { it.copy(simulationMode = true) }
            nav.planTo(dest)
            assertNull("simulation preview must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))
            nav.cancelDestination()
            settings.update { it.copy(simulationMode = false) }

            // 5. rideRoute (overrideContext == null) clears pendingStart
            val pts = listOf(Coordinate.of(28.6000, 77.2000)!!, Coordinate.of(28.6100, 77.2050)!!, Coordinate.of(28.6200, 77.2100)!!)
            routeLibrary.add(SavedRoute(name = "Loop", points = pts, distanceMetres = 3_000.0, createdAtMs = clock.wallNowMs))
            val ref = com.clusternav.core.session.SavedRouteRef(routeLibrary.routes.value.first().id, reversed = false)
            nav.planTo(dest)
            nav.rideRoute(ref)
            assertNull("rideRoute must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))
            nav.cancelDestination()

            // 6. endRide from PREVIEW clears pendingStart
            nav.planTo(dest)
            nav.endRide(userEnded = false)
            assertNull("endRide from PREVIEW must clear pendingStart", RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs))
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoveredGpxRideWithBlockedRoadAndNoGpsWaitsForFixInsteadOfLeadingThroughBlock() {
        val dir = Files.createTempDirectory("rec-blocked-nogps-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false, recoveryEnabled = true) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recovery = RecoveryStore(File(dir, "recovery"), isEnabled = { settings.settings.value.recoveryEnabled })
        val heldRoutes = HeldRoutes(File(dir, "held"))
        val routeLibrary = RouteLibrary(File(dir, "routes"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})

        val gpxPts = (0..12).map { i ->
            Coordinate.of(28.6000 + i * 0.0010, 77.2000 + i * 0.0005)!!
        }
        val gpxXml = com.clusternav.core.routing.GPXExport.route("Hill Loop", gpxPts, emptyList(), emptyList())
        val gpxFile = com.clusternav.core.routing.GPXFile.parse(gpxXml.toByteArray(Charsets.UTF_8))
        assertEquals(null, routeLibrary.add(gpxFile, "Hill Loop", clock.wallNowMs))
        val savedId = routeLibrary.routes.value.first().id
        val ref = com.clusternav.core.session.SavedRouteRef(savedId, reversed = false)
        val rideId = RideId()
        val ctx = RideContext.of(
            id = rideId,
            itinerary = Itinerary(final = RideDestination(coordinate = gpxPts.last(), label = "Hill Loop", provenance = DestinationProvenance.SAVED)),
            savedRoute = ref
        )!!
        val block = BlockedRoad.of(listOf(gpxPts[2], gpxPts[3]))!!
        recovery.recordCommitted(ctx, startedAtMs = clock.wallNowMs - 120_000L, nowMs = clock.wallNowMs - 30_000L)
        heldRoutes.holdActive(rideId, gpxPts, listOf(block), clock.wallNowMs)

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
            routeLibrary = routeLibrary,
            heldRoutes = heldRoutes
        )
        try {
            assertNull(location.latestSample.value)
            nav.refreshRecoveryOffer()
            nav.resumeRecoveryOffer()
            assertTrue("Recovered GPX ride with blocked road and no GPS must not expose a startable candidate", nav.ui.value.candidates.isEmpty())
            assertEquals(1, nav.ui.value.blockedRoadsCount)
            nav.startSelectedRoute()
            assertFalse("Start must wait for GPS instead of navigating through the blocked road", nav.ui.value.phase == OwnRidePhase.NAVIGATING)

            // Once a GPS fix arrives near the start, rideRoute re-runs with joinFollowedLine and avoids the block.
            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(
                com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos)
            )
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val deadline = System.currentTimeMillis() + 3_000L
            while (nav.ui.value.candidates.isEmpty() && nav.ui.value.routeError?.contains("Waiting") != false && System.currentTimeMillis() < deadline) {
                scope.runCurrent()
                Thread.sleep(20)
            }
            assertTrue(
                "After GPS arrives, recovery must compute a route avoiding the block (candidates=${nav.ui.value.candidates.size}, err=${nav.ui.value.routeError})",
                nav.ui.value.candidates.isNotEmpty() &&
                    !nav.ui.value.candidates.first().line.any { it.distanceTo(gpxPts[2]) < 5.0 }
            )
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun simulatedStopDoesNotOverwriteRealRideInRecoveryJournal() {
        val dir = Files.createTempDirectory("rec-sim-stop-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = true, recoveryEnabled = true) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recoveryDir = File(dir, "recovery")
        val recovery = RecoveryStore(recoveryDir, isEnabled = { settings.settings.value.recoveryEnabled })
        val realCtx = RideContext.of(
            id = RideId(),
            itinerary = Itinerary(final = RideDestination(coordinate = Coordinate.of(28.65, 77.25)!!, label = "Real Fort", provenance = DestinationProvenance.MANUAL))
        )!!
        recovery.recordCommitted(realCtx, startedAtMs = clock.wallNowMs - 60_000L, nowMs = clock.wallNowMs - 10_000L)

        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope)
        try {
            val stop = RideDestination(coordinate = Coordinate.of(28.62, 77.22)!!, label = "Demo Stop", provenance = DestinationProvenance.MANUAL)
            val dest = RideDestination(coordinate = Coordinate.of(28.63, 77.23)!!, label = "Demo End", provenance = DestinationProvenance.MANUAL)
            nav.planTo(dest, stops = listOf(stop))
            nav.startSelectedRoute()
            assertTrue(nav.ui.value.isSimulating)

            val arrived = com.clusternav.core.domain.NavigationSnapshot(
                session = coord.session!!,
                generation = com.clusternav.core.domain.RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = com.clusternav.core.domain.NavigationState.Arrived
            )
            val method = OwnNavigationController::class.java.getDeclaredMethod(
                "handleSnapshot",
                com.clusternav.core.domain.NavigationSnapshot::class.java,
                com.clusternav.core.guidance.GuidanceEstimate::class.java,
                com.clusternav.core.guidance.SharpBend::class.java
            ).apply { isAccessible = true }
            method.invoke(nav, arrived, null, null)

            assertEquals(OwnRidePhase.AT_STOP, nav.ui.value.phase)
            val offer = RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs)
            assertEquals("Simulated stop must NOT replace real ride in recovery journal", realCtx.id, offer?.rideId)
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingQueuedPlanDuringCooldownInIdleClearsPendingStartAndKeepsCommittedRide() {
        val dir = Files.createTempDirectory("rec-cooldown-cancel-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val settings = RideSettingsStore(app).apply { update { it.copy(simulationMode = false, recoveryEnabled = true) } }
        val tiles = FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), FakeRawRouteEngine(), scope)
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val coord = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coord)
        val recoveryDir = File(dir, "recovery")
        val recovery = RecoveryStore(recoveryDir, isEnabled = { settings.settings.value.recoveryEnabled })
        val gate = com.clusternav.core.routing.RouteRequestGate(
            clock = clock,
            policy = com.clusternav.core.routing.RouteRequestPolicy.Metered(
                com.clusternav.core.routing.RouteRequestLimits(perDay = 50, perMonth = 500)
            ),
            store = com.clusternav.core.routing.InMemoryUsageCounterStore()
        )
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val nav = OwnNavigationController(app, clock, location, router, packs, coord, bike, settings, recovery, voice, scope, routeGate = gate)
        try {
            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            location.acquire(com.clusternav.android.location.LocationOwner.PLANNING)
            lm.simulateLocation(
                com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos)
            )
            shadowOf(android.os.Looper.getMainLooper()).idle()

            // Consume one route ticket so the 2-second cooldown is active while we are back in IDLE.
            val ticket = (gate.authorize(1) as com.clusternav.core.routing.RouteAuthorization.Authorized).ticket
            gate.finish(ticket)
            assertTrue(gate.cooldown > kotlin.time.Duration.ZERO)

            val destA = RideDestination(coordinate = Coordinate.of(28.6100, 77.2050)!!, label = "Fort A", provenance = DestinationProvenance.MANUAL)
            val destB = RideDestination(coordinate = Coordinate.of(28.6150, 77.2080)!!, label = "Fort B", provenance = DestinationProvenance.MANUAL)

            // Superseding planA with planB keeps planB in the journal.
            nav.planTo(destA)
            assertEquals(OwnRidePhase.IDLE, nav.ui.value.phase)
            nav.planTo(destB)
            assertEquals(destB.label, (RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs) as? RecoveryOffer.UnfinishedStart)?.pending?.context?.itinerary?.final?.label)

            // Cancelling via stop() while still in IDLE during the 2-second wait clears pendingStart.
            nav.stop()
            assertNull(
                "Cancelling a queued plan during cooldown must clear pendingStart",
                RecoveryStore(recoveryDir) { true }.pendingOffer(clock.wallNowMs)
            )
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }
}
