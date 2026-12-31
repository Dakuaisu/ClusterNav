package com.clusternav.android.hazards

import android.app.Application
import android.content.Context
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.guidance.LocationSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.math.cos
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HazardPackAndRoadAlertsTests {
    private fun writePack(
        file: File,
        region: String = "Test Region",
        bbox: String = "-10,170,10,-170",
        rows: List<Triple<Long, Coordinate, Triple<Int, Int?, Int>>>,
        walMode: Boolean = false
    ) {
        val driver = BundledSQLiteDriver()
        val conn = driver.open(file.absolutePath)
        try {
            if (walMode) {
                conn.execSQL("PRAGMA journal_mode=WAL;")
            } else {
                conn.execSQL("PRAGMA journal_mode=DELETE;")
            }
            conn.execSQL("PRAGMA application_id=0x434E4856;")
            conn.execSQL("PRAGMA user_version=1;")
            conn.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT) WITHOUT ROWID;")
            conn.execSQL(
                "CREATE VIRTUAL TABLE hazard USING rtree_i32(" +
                    "id, min_lat, max_lat, min_lon, max_lon, +kind INTEGER, +bearing INTEGER, +oneway INTEGER);"
            )
            val meta = mapOf(
                "format" to "clusternav-hazards",
                "region" to region,
                "bbox" to bbox,
                "source" to "OSM",
                "source_date" to "2026-12-01",
                "built_at" to "2026-12-01T00:00:00Z",
                "count" to rows.size.toString(),
                "attribution" to "© OpenStreetMap contributors",
                "licence" to "ODbL-1.0"
            )
            for ((k, v) in meta) {
                val stmt = conn.prepare("INSERT INTO meta VALUES (?, ?)")
                stmt.bindText(1, k)
                stmt.bindText(2, v)
                stmt.step()
                stmt.close()
            }
            for ((id, coord, props) in rows) {
                val lat = Math.round(coord.latitude * HazardPack.SCALE)
                val lon = Math.round(coord.longitude * HazardPack.SCALE)
                val stmt = conn.prepare("INSERT INTO hazard VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                stmt.bindLong(1, id)
                stmt.bindLong(2, lat)
                stmt.bindLong(3, lat)
                stmt.bindLong(4, lon)
                stmt.bindLong(5, lon)
                stmt.bindLong(6, props.first.toLong())
                if (props.second == null) stmt.bindNull(7) else stmt.bindLong(7, props.second!!.toLong())
                stmt.bindLong(8, props.third.toLong())
                stmt.step()
                stmt.close()
            }
        } finally {
            conn.close()
        }
    }

    @Test
    fun packOpensSafelyRejectsWalAndHandlesAntimeridian() {
        val dir = java.nio.file.Files.createTempDirectory("hz").toFile()
        try {
            val valid = File(dir, "valid.sqlite")
            val eastPoint = Coordinate.of(0.0, 179.99)!!
            val westPoint = Coordinate.of(0.0, -179.99)!!
            writePack(
                file = valid,
                bbox = "-1,179,1,-179",
                rows = listOf(
                    Triple(1L, eastPoint, Triple(RoadHazardKind.BUMP.code, null, 0)),
                    Triple(2L, westPoint, Triple(RoadHazardKind.SPEED_CAMERA.code, 90, 1))
                )
            )
            HazardPack.open(valid).use { pack ->
                assertEquals("Test Region", pack.metadata.region)
                assertEquals(2, pack.metadata.count)
                val found = pack.hazards(HazardBounds.create(-0.5, 179.5, 0.5, -179.5)!!)
                assertEquals(setOf(1L, 2L), found.map { it.id }.toSet())
            }

            // WAL file rejected by header bytes [18]/[19] != 1.
            val wal = File(dir, "wal.sqlite")
            writePack(wal, rows = emptyList(), walMode = true)
            val rejected = runCatching { HazardPack.open(wal) }.isFailure
            assertTrue("WAL sqlite must be rejected", rejected)

            // Store handles corrupt file beside good pack and replaces matching region atomically.
            val storeDir = File(dir, "store").apply { mkdirs() }
            val hazardsDir = File(storeDir, "Hazards").apply { mkdirs() }
            File(hazardsDir, "broken.sqlite").writeText("not a database")
            val store = HazardPackStore(storeDir)
            val firstImport = store.importFile(valid)
            assertEquals(1, store.installedPacks().size)
            assertEquals(listOf("broken.sqlite"), store.unreadablePacks())
            store.removeUnreadable()
            assertTrue(store.unreadablePacks().isEmpty())

            // Re-import same region reuses ID.
            val updated = File(dir, "updated.sqlite")
            writePack(updated, region = "Test Region", bbox = "-1,179,1,-179", rows = emptyList())
            val secondImport = store.importFile(updated)
            assertEquals(firstImport.id, secondImport.id)
            assertEquals(0, store.installedPacks().first().metadata.count)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun roadAlertsGroupsBumpsSpeaksWithGapAndDismissesAcrossDateLine() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("ra-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val clock = ManualClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val spoken = mutableListOf<String>()

        fun eastOf(lat: Double, lon: Double, eastM: Double): Coordinate {
            var next = lon + eastM / (111_319.49 * cos(Math.toRadians(lat)))
            while (next > 180.0) next -= 360.0
            while (next < -180.0) next += 360.0
            return Coordinate.of(lat, next)!!
        }

        val riderStart = Coordinate.of(0.0, 179.9995)!!
        val bump1 = HazardRecord(10L, eastOf(0.0, 179.9995, 80.0), RoadHazardKind.BUMP, null, false)
        val bump2 = HazardRecord(11L, eastOf(0.0, 179.9995, 110.0), RoadHazardKind.HUMP, null, false)
        val cam = HazardRecord(12L, eastOf(0.0, 179.9995, 120.0), RoadHazardKind.SPEED_CAMERA, 90.0, false)

        val coordinator = RoadAlertsCoordinator(
            prefs = prefs,
            clock = clock,
            scope = scope,
            query = { _, _ -> listOf(bump1, bump2, cam) },
            announce = { en, _, _, whileRelevant, didStart ->
                if (whileRelevant()) {
                    spoken.add(en)
                    didStart()
                    true
                } else {
                    false
                }
            },
            ioDispatcher = dispatcher
        )
        // Defaults: breakers ON, cameras OFF.
        assertTrue(coordinator.speedBreakers.value)
        assertTrue(!coordinator.speedCameras.value)

        // Heading east (90 deg) at 10 m/s.
        val sample = LocationSample(riderStart, horizontalAccuracy = 5.0, timestampMs = clock.wallNowMs, speed = 10.0, course = 90.0)
        coordinator.moved(sample, null)
        scope.runCurrent()

        val active = coordinator.current.value
        assertNotNull(active)
        assertEquals("Speed bumps ahead.", active!!.text)
        assertEquals(listOf("Speed bumps ahead."), spoken)

        // After passing both bumps across the date line into west longitude, banner dismisses.
        clock.advance(2.seconds)
        val pastWest = Coordinate.of(0.0, -179.998)!!
        val pastSample = LocationSample(pastWest, horizontalAccuracy = 5.0, timestampMs = clock.wallNowMs, speed = 10.0, course = 90.0)
        coordinator.moved(pastSample, null)
        assertNull(coordinator.current.value)
        coordinator.stop()
    }
}
