package com.clusternav.android.packs

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Address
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
import com.clusternav.android.persistence.HeldRoutes
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.packs.PackCatalogue
import com.clusternav.core.packs.PackFormat
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SavedRouteRef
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
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round3PacksAndPersistenceTests {
    private fun rawCatalogJson(mapFormat: String = "pmtiles", mapFile: String = "in-a-20260101.pmtiles"): ByteArray = """
        {
          "schema": ${PackFormat.CATALOGUE_SCHEMA},
          "generated": "2026-01-01T00:00:00Z",
          "licence": "ODbL",
          "base": "https://maps.example.com/",
          "regions": [
            {
              "id": "in-a",
              "name": "Alpha",
              "group": "India",
              "cells": [[10, 20, 21]],
              "map": {
                "file": "$mapFile",
                "format": "$mapFormat",
                "tiles": "protomaps-4",
                "build": "20260101",
                "bytes": 1000,
                "sha256": "${"a".repeat(64)}",
                "minZoom": 0,
                "maxZoom": 14
              }
            }
          ]
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    @Test
    fun removeAllNeverResurrectsManifestAndStopIgnoresLateProgressAndUpdatesSkipNewerApp() {
        val dir = Files.createTempDirectory("packs-r3").toFile()
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val fakeTransfers = object : PackTransfers {
            override var onProgress: ((String, Long, Long) -> Unit)? = null
            override var onFinished: ((String, File) -> Unit)? = null
            override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
            override var onReattached: ((String) -> Unit)? = null
            var started = mutableListOf<String>()
            var lastStopCb: ((Long) -> Unit)? = null
            override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
                started.add(file)
            }
            override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) {
                lastStopCb = onStopped
            }
            override fun running(): List<String> = emptyList()
        }
        try {
            val store = OfflinePackStore(
                storageDir = dir,
                catalogueAddress = "https://maps.example.com/catalog.json",
                transfers = fakeTransfers,
                fetchCatalogueBytes = { rawCatalogJson() },
                freeBytesProvider = { 10_000_000_000L },
                scope = scope
            )
            store.start()
            val catFile = File(store.folder.root, "catalog.json")
            catFile.parentFile?.mkdirs()
            catFile.writeBytes(rawCatalogJson())
            // Reload catalog by creating fresh store pointing to same dir.
            val store2 = OfflinePackStore(
                storageDir = dir,
                catalogueAddress = "https://maps.example.com/catalog.json",
                transfers = fakeTransfers,
                fetchCatalogueBytes = { rawCatalogJson() },
                freeBytesProvider = { 10_000_000_000L },
                scope = scope
            )
            assertNull(store2.download("in-a"))
            store2.stop("in-a")
            // Late progress callback must not flip stopped region back to downloading.
            fakeTransfers.onProgress?.invoke("in-a-20260101.pmtiles", 500L, 1000L)
            scope.testScheduler.runCurrent()
            assertEquals(PackStatus.Stopped(0L, 1000L), store2.statusOf("in-a"))

            // removeAll() immediately after download/stop must not resurrect manifest.json.
            store2.removeAll()
            scope.testScheduler.runCurrent()
            store2.awaitPendingWrites()
            scope.testScheduler.runCurrent()
            assertFalse(File(store2.folder.root, "manifest.json").exists())

            // updates/updateAll must ignore regions with needsNewerApp = true.
            val newerCatBytes = rawCatalogJson(mapFormat = "future-v99", mapFile = "in-a-20260201.pmtiles")
            val newerCat = PackCatalogue.read(newerCatBytes)
            assertTrue(newerCat.regions.single().needsNewerApp)
            val dir3 = Files.createTempDirectory("packs-r3-upd").toFile()
            try {
                File(dir3, "Packs").mkdirs()
                File(dir3, "Packs/manifest.json").writeText(
                    """{"regions":[{"id":"in-a","name":"Alpha","group":"India","cells":[[10,20,21]],"map":{"file":"in-a-20260101.pmtiles","build":"20260101","bytes":1000,"minZoom":0,"maxZoom":14}}]}"""
                )
                File(dir3, "Packs/catalog.json").writeBytes(newerCatBytes)
                val store3 = OfflinePackStore(
                    storageDir = dir3,
                    catalogueAddress = "https://maps.example.com/catalog.json",
                    transfers = fakeTransfers,
                    freeBytesProvider = { 10_000_000_000L },
                    scope = scope
                )
                assertTrue(store3.updates.isEmpty())
                assertNull(store3.updateAll())
            } finally {
                dir3.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stage5StoresSurviveIoErrorsAndForgetDestinationNamesKeepsIndexBak() {
        val dir = Files.createTempDirectory("s5-r3").toFile()
        try {
            // Directory in place of index.json forces IOException on read.
            val routesDir = File(dir, "routes").apply { mkdirs() }
            File(routesDir, "index.json").mkdirs()
            val lib = RouteLibrary(dir)
            assertTrue(lib.isBlocked)

            File(dir, "ride-history.json").mkdirs()
            val hist = RideHistoryStore(dir)
            assertTrue(hist.isBlocked)

            // RideTrackStore recovers index.json.bak content when index.json is missing and scrubs names cleanly.
            val tracksDir = File(dir, "tracks").apply { mkdirs() }
            val sampleRideId = RideId()
            File(tracksDir, "${sampleRideId.raw}.json").writeText(
                com.clusternav.android.persistence.AtomicJsonStore.json.encodeToString(
                    com.clusternav.core.history.RideTrack.serializer(),
                    com.clusternav.core.history.RideTrack(
                        rideId = sampleRideId,
                        points = listOf(com.clusternav.core.history.TrackPoint(28.60, 77.20, 1_767_000_000_000L)),
                        startedAtMs = 1_767_000_000_000L,
                        endedAtMs = 1_767_000_060_000L,
                        complete = true,
                        about = com.clusternav.core.history.RideAbout(title = "Secret Hill", isFree = false, inGroup = false)
                    )
                )
            )
            val sampleTrack = com.clusternav.core.history.RideTrackMetadata(
                rideId = sampleRideId,
                startedAtMs = 1_767_000_000_000L,
                endedAtMs = 1_767_000_060_000L,
                complete = true,
                pointCount = 10,
                segmentCount = 1,
                distanceMetres = 1_200.0,
                about = com.clusternav.core.history.RideAbout(title = "Secret Hill", isFree = false, inGroup = false)
            )
            File(tracksDir, "index.json.bak").writeText(
                com.clusternav.android.persistence.AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(com.clusternav.core.history.RideTrackMetadata.serializer()),
                    listOf(sampleTrack)
                )
            )
            val trackStore = RideTrackStore(dir)
            assertEquals(1, trackStore.tracks.value.size)
            assertEquals("Secret Hill", trackStore.tracks.value.single().about?.title)
            assertEquals(1_200.0, trackStore.tracks.value.single().distanceMetres ?: 0.0, 0.01)
            trackStore.forgetDestinationNames()
            val reopened = RideTrackStore(dir)
            assertEquals(1, reopened.tracks.value.size)
            assertEquals(sampleTrack.rideId, reopened.tracks.value.single().rideId)
            assertEquals(1_200.0, reopened.tracks.value.single().distanceMetres ?: 0.0, 0.01)
            assertNull(reopened.tracks.value.single().about?.title)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun placeLookupToPlaceReturnsNullWhenCoordinatesMissing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lookup = AndroidPlaceLookup(app)
        val noCoords = Address(Locale.UK).apply { featureName = "Nowhere" }
        assertNull(lookup.toPlace(noCoords, "Nowhere"))

        val onlyLat = Address(Locale.UK).apply { latitude = 12.97 }
        assertNull(lookup.toPlace(onlyLat, "Half"))

        val valid = Address(Locale.UK).apply {
            featureName = "MG Road"
            latitude = 12.97
            longitude = 77.59
        }
        val place = lookup.toPlace(valid, "Fallback")
        assertEquals("MG Road", place?.title)
        assertEquals(12.97, place!!.coordinate.latitude, 0.0001)
    }

    @Test
    fun coldStartToStopSavedRouteRecoveryRestoresElevationAndWaypoints() {
        val dir = Files.createTempDirectory("rec-tostop-").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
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
        val recovery = RecoveryStore(File(dir, "recovery"), isEnabled = { true })
        val heldRoutes = HeldRoutes(File(dir, "held"))
        val routeLibrary = RouteLibrary(File(dir, "routes"))
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})

        val gpxSb = StringBuilder("<gpx version=\"1.1\"><wpt lat=\"28.6050\" lon=\"77.2025\"><name>Fuel</name><sym>Gas</sym></wpt><trk><trkseg>")
        for (i in 0..12) {
            val lat = 28.6000 + i * 0.0010
            val lon = 77.2000 + i * 0.0005
            gpxSb.append("<trkpt lat=\"$lat\" lon=\"$lon\"><ele>${100 + i * 10}</ele></trkpt>")
        }
        gpxSb.append("</trkseg></trk></gpx>")
        val gpxFile = GPXFile.parse(gpxSb.toString().toByteArray(Charsets.UTF_8))
        assertNotNull(gpxFile.elevation)
        assertTrue(gpxFile.waypoints.isNotEmpty())
        assertNull(routeLibrary.add(gpxFile, "Hill Stop", clock.wallNowMs))
        val savedId = routeLibrary.routes.value.first().id
        val ref = SavedRouteRef(savedId, reversed = false)
        val stop = RideDestination(coordinate = Coordinate.of(28.6040, 77.2020)!!, label = "Cafe", provenance = DestinationProvenance.MANUAL)
        val dest = RideDestination(coordinate = gpxFile.points.last(), label = "Hill Stop", provenance = DestinationProvenance.SAVED)
        val ctx = RideContext.of(id = RideId(), itinerary = Itinerary(final = dest, stops = listOf(stop)), savedRoute = ref)!!
        recovery.recordCommitted(ctx, startedAtMs = clock.wallNowMs - 60_000L, nowMs = clock.wallNowMs - 10_000L)

        location.acquire(LocationOwner.PLANNING)
        lm.simulateLocation(
            makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L)
        )
        shadowOf(Looper.getMainLooper()).idle()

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
            assertEquals(OwnRidePhase.IDLE, nav.ui.value.phase)
            nav.resumeRecoveryOffer()
            assertNotNull("TO_STOP saved-route recovery must restore activeElevation", nav.ui.value.activeElevation)
            assertTrue("TO_STOP saved-route recovery must restore activeWaypoints", nav.ui.value.activeWaypoints.isNotEmpty())
        } finally {
            nav.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadSavesManifestBeforeQueueingTransferAndRollsBackOnWriteFailure() {
        val dir = Files.createTempDirectory("packs-save-first-").toFile()
        val failDir = Files.createTempDirectory("packs-save-fail-").toFile()
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        try {
            File(dir, "Packs").mkdirs()
            File(dir, "Packs/catalog.json").writeBytes(rawCatalogJson())
            var manifestHadEntryWhenStarted: Boolean? = null
            val manifestFile = File(dir, "Packs/manifest.json")
            val okTransfers = object : PackTransfers {
                override var onProgress: ((String, Long, Long) -> Unit)? = null
                override var onFinished: ((String, File) -> Unit)? = null
                override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
                override var onReattached: ((String) -> Unit)? = null
                override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
                    manifestHadEntryWhenStarted = manifestFile.exists() && manifestFile.readText().contains(file)
                }
                override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
                override fun running(): List<String> = emptyList()
            }
            val store = OfflinePackStore(
                storageDir = dir,
                catalogueAddress = "https://maps.example.com/catalog.json",
                transfers = okTransfers,
                freeBytesProvider = { 10_000_000_000L },
                scope = scope
            )
            assertNull(store.download("in-a"))
            store.awaitPendingWrites()
            scope.testScheduler.runCurrent()
            assertEquals("manifest.json must be saved on disk before transfers.start runs", true, manifestHadEntryWhenStarted)

            // Block manifest.json.new so AtomicFile write throws IOException.
            File(failDir, "Packs").mkdirs()
            File(failDir, "Packs/catalog.json").writeBytes(rawCatalogJson())
            File(failDir, "Packs/manifest.json.new").mkdirs()
            File(failDir, "Packs/manifest.json.new/blocker").writeText("block")
            var startedWhenSaveFailed = 0
            val failTransfers = object : PackTransfers {
                override var onProgress: ((String, Long, Long) -> Unit)? = null
                override var onFinished: ((String, File) -> Unit)? = null
                override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
                override var onReattached: ((String) -> Unit)? = null
                override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
                    startedWhenSaveFailed += 1
                }
                override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
                override fun running(): List<String> = emptyList()
            }
            val failStore = OfflinePackStore(
                storageDir = failDir,
                catalogueAddress = "https://maps.example.com/catalog.json",
                transfers = failTransfers,
                freeBytesProvider = { 10_000_000_000L },
                scope = scope
            )
            failStore.download("in-a")
            failStore.awaitPendingWrites()
            scope.testScheduler.runCurrent()
            assertEquals("transfers.start must never be called when manifest save fails", 0, startedWhenSaveFailed)
            assertTrue("Pending entry must be rolled back on save failure", failStore.manifest.value.pending.isEmpty())
            assertEquals(OfflinePackStore.NOT_SAVED, failStore.problem.value)
        } finally {
            dir.deleteRecursively()
            failDir.deleteRecursively()
        }
    }
}
