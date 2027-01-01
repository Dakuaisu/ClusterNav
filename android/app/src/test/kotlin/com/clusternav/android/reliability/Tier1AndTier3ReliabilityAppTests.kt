package com.clusternav.android.reliability

import com.clusternav.android.map.OfflineMapSwitch
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.packs.PackFolder
import com.clusternav.android.packs.PackManifest
import com.clusternav.android.packs.PackNetwork
import com.clusternav.android.packs.PackStatus
import com.clusternav.android.packs.PackTransferFailure
import com.clusternav.android.packs.PackTransfers
import com.clusternav.android.persistence.HeldLegRecord
import com.clusternav.android.persistence.HeldRoutes
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.ui.history.simplifyRecapSegment
import com.clusternav.android.ui.history.unwrapLongitudeSegment
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.packs.MapPart
import com.clusternav.core.packs.PackCatalogue
import com.clusternav.core.packs.PackCells
import com.clusternav.core.packs.PackRegion
import com.clusternav.core.session.RideId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class Tier1AndTier3ReliabilityAppTests {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun offlineMapSwitchUsesThreeSecondReturnAndThirtySecondWeakSignalDelay() {
        val h = OfflineMapSwitch.Hysteresis()
        assertFalse(h.update(wanted = false, nowMs = 0L))
        assertTrue(h.update(wanted = true, nowMs = 1_000L))
        assertTrue(h.update(wanted = false, nowMs = 2_000L))
        assertTrue(h.update(wanted = false, nowMs = 4_000L))
        assertFalse(h.update(wanted = false, nowMs = 5_000L))

        // Drop offline again before 60 s settled expires -> weak signal uses 30 s return delay.
        assertTrue(h.update(wanted = true, nowMs = 10_000L))
        assertTrue(h.update(wanted = false, nowMs = 11_000L))
        assertTrue(h.update(wanted = false, nowMs = 30_000L))
        assertFalse(h.update(wanted = false, nowMs = 41_000L))

        // Wait past 60 s settled -> normal 3 s return delay resumes.
        assertTrue(h.update(wanted = true, nowMs = 102_000L))
        assertTrue(h.update(wanted = false, nowMs = 103_000L))
        assertFalse(h.update(wanted = false, nowMs = 106_000L))
    }

    @Test
    fun offlinePackStoreRetriesRefusedResumedDownloadOnce() {
        val root = temp.newFolder("packs")
        val regionFile = "in-test-20261229.pmtiles"
        val map = MapPart(
            build = "20261229",
            minZoom = 0,
            maxZoom = 14,
            file = regionFile,
            bytes = 1000L,
            sha256 = "0".repeat(64)
        )
        val region = PackRegion(
            id = "in-test",
            name = "Test",
            group = "India",
            cells = PackCells.of(listOf(listOf(468, 1022, 1023)))!!,
            map = map
        )
        val cat = PackCatalogue(
            schema = 1,
            generated = "2026-12-29",
            licence = "ODbL-1.0",
            routing = null,
            regions = listOf(region)
        )
        val packDir = File(root, "Packs").apply { mkdirs() }
        File(packDir, "catalog.json").writeText(Json.encodeToString(PackCatalogue.serializer(), cat))
        val pending = PackManifest.Pending(
            source = region,
            part = PackManifest.Part.MAP,
            routing = null,
            address = "https://example.org/$regionFile",
            mobileData = true,
            received = 400L
        )
        File(packDir, "manifest.json").writeText(
            Json.encodeToString(PackManifest.serializer(), PackManifest(pending = listOf(pending)))
        )
        val folder = PackFolder(root)
        folder.make(folder.downloads)
        folder.partial(regionFile).writeBytes(ByteArray(400))

        val starts = mutableListOf<Long>()
        val fake = object : PackTransfers {
            override var onProgress: ((String, Long, Long) -> Unit)? = null
            override var onFinished: ((String, File) -> Unit)? = null
            override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
            override var onReattached: ((String) -> Unit)? = null
            override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
                val part = folder.partial(file)
                starts.add(if (part.exists()) part.length() else 0L)
            }
            override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
            override fun running(): List<String> = emptyList()
        }
        val store = OfflinePackStore(
            storageDir = root,
            catalogueAddress = "https://example.org/v1/catalog.json",
            transfers = fake,
            prefsGetter = { true },
            prefsSetter = {},
            networkProvider = { PackNetwork.ONLINE },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            freeBytesProvider = { 50_000_000_000L }
        )
        store.download("in-test")
        store.awaitPendingWrites()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(400L), starts)

        // First Refused retries fresh without partial data.
        fake.onFailed?.invoke(regionFile, PackTransferFailure.Refused(403))
        store.awaitPendingWrites()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(400L, 0L), starts)
        assertTrue(store.statusOf("in-test") is PackStatus.Downloading)

        // Second Refused fails permanently.
        fake.onFailed?.invoke(regionFile, PackTransferFailure.Refused(403))
        ShadowLooper.idleMainLooper()
        assertEquals(PackStatus.Failed("The download failed. Try again."), store.statusOf("in-test"))
    }

    @Test
    fun heldRoutesPreservesActiveMadeAtAndPrunesSkippedLegs() {
        val dir = temp.newFolder("held")
        val held = HeldRoutes(dir)
        val rideId = RideId("r1")
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.61, 77.21)!!
        val c = Coordinate.of(28.62, 77.22)!!
        val base = 1_000_000_000L
        held.holdActive(
            rideId,
            points = listOf(a, c),
            blockedRoads = emptyList(),
            nowMs = base,
            legs = listOf(HeldLegRecord(a, b, base), HeldLegRecord(b, c, base), HeldLegRecord(a, c, base))
        )
        // Re-save same route 23h later -> does not extend 24h lifetime.
        held.holdActive(rideId, points = listOf(a, c), blockedRoads = emptyList(), nowMs = base + 23L * 3_600_000L)
        assertNotNull(held.activeFor(rideId, base + 23L * 3_600_000L + 1_000L))
        assertNull(held.activeFor(rideId, base + 24L * 3_600_000L + 1_000L))

        held.keepLegs(listOf(a, c), rideId, base + 1_000L)
        val rec = held.activeFor(rideId, base + 2_000L)!!
        assertEquals(1, rec.legs.size)
        assertEquals(a, rec.legs.first().from)
        assertEquals(c, rec.legs.first().to)
    }

    @Test
    fun incomingInboxRejectsFutureTimestampsAndBlocksCorruptFile() {
        val dir = temp.newFolder("inbox")
        val inbox = IncomingInbox(dir)
        val now = 1_700_000_000_000L
        inbox.add(IncomingItem(id = "future", text = "Future", receivedAtMs = now + 600_000L), nowMs = now)
        inbox.add(IncomingItem(id = "ok", text = "Ok", receivedAtMs = now), nowMs = now)
        assertEquals(listOf("ok"), inbox.items.value.map { it.id })

        val corruptDir = temp.newFolder("inbox-corrupt")
        File(corruptDir, "incoming-inbox.json").writeText("{bad json")
        val blocked = IncomingInbox(corruptDir)
        assertTrue(blocked.isBlocked)
        assertTrue(blocked.discardStored())
        assertFalse(blocked.isBlocked)
    }

    @Test
    fun rideHistoryStoreBlocksCorruptFileAndClearsPendingFlagsOnDiscard() {
        val dir = temp.newFolder("history-corrupt")
        val prefs = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("hist_test", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(RideHistoryStore.KEY_OPT_OUT_PENDING, true)
            .putBoolean(RideHistoryStore.KEY_FINISH_PENDING, true)
            .commit()
        File(dir, "ride-history.json").writeText("not-json")
        val store = RideHistoryStore(dir, prefs)
        assertTrue(store.isBlocked)
        store.record(
            RideSummary(RideId("x"), "X", 1000L, 65000L, 64.0, 500.0, RideSummary.Outcome.COMPLETED, 1, "local"),
            nowMs = 65000L
        )
        assertTrue(store.rides.value.isEmpty())
        assertTrue(store.discardStored())
        assertFalse(store.isBlocked)
        assertFalse(prefs.contains(RideHistoryStore.KEY_OPT_OUT_PENDING))
        assertFalse(prefs.contains(RideHistoryStore.KEY_FINISH_PENDING))
    }

    @Test
    fun rideTrackStorePrunesOverLimitOnLoadAndFinishesAsync() {
        val dir = temp.newFolder("tracks")
        val store = RideTrackStore(dir)
        val total = RideTrack.MAX_TRACKS + 5
        for (i in 0 until total) {
            val id = RideId("t-${UUID.nameUUIDFromBytes(i.toString().toByteArray())}")
            val t = RideTrack(
                rideId = id,
                points = listOf(TrackPoint(28.60, 77.20, 1000L + i * 1000L)),
                startedAtMs = 1000L + i * 1000L,
                endedAtMs = 2000L + i * 1000L,
                complete = true
            )
            store.save(t)
        }
        val reloaded = RideTrackStore(dir)
        assertEquals(RideTrack.MAX_TRACKS, reloaded.tracks.value.size)

        val liveId = RideId("live-1")
        reloaded.begin(liveId, 900_000L)
        reloaded.add(liveId, TrackPoint(28.60, 77.20, 900_000L), 900_000L)
        reloaded.finish(liveId, 905_000L, complete = true)
        reloaded.awaitPendingWrites()
        assertNotNull(reloaded.load(liveId)?.endedAtMs)
    }

    @Test
    fun recapMapUnwrapsDateLineAndSimplifiesLongSegments() {
        val wrapped = listOf(
            Coordinate.of(0.0, 179.9)!!,
            Coordinate.of(0.0, -179.9)!!
        )
        val unwrapped = unwrapLongitudeSegment(wrapped)
        assertEquals(179.9, unwrapped[0].lon, 1e-6)
        assertEquals(180.1, unwrapped[1].lon, 1e-6)

        val longSeg = (0 until 5_000).map { i ->
            Coordinate.of(28.6 + i * 0.0001, 77.2 + kotlin.math.sin(i * 0.05) * 0.001)!!
        }
        val simplified = simplifyRecapSegment(unwrapLongitudeSegment(longSeg), maxPoints = 2_000)
        assertTrue(simplified.size <= 2_000)
        assertEquals(longSeg.first().latitude, simplified.first().latitude, 1e-6)
        assertEquals(longSeg.last().latitude, simplified.last().latitude, 1e-6)
    }
}
