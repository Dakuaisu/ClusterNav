package com.clusternav.android.persistence

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.HondaKeyStore
import com.clusternav.android.input.HandlebarCoordinator
import com.clusternav.android.ui.bike.BikeReportsStore
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.input.RiderAction
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.setup.BikeCapabilityReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtomicStorageTests {

    @Test
    fun atomicFileRecoversFromBackupAndMoveNeverDeletesTargetOnMissingSource() {
        val dir = createTempDirectory("atomic-io").toFile()
        try {
            val target = File(dir, "state.json")
            SafeFileIO.writeTextAtomic(target, "{\"v\":1}")
            assertEquals("{\"v\":1}", SafeFileIO.readTextAtomic(target))

            // Simulate crash leaving .bak intact while main file is absent.
            val bak = File(dir, "state.json.bak")
            target.copyTo(bak, overwrite = true)
            target.delete()
            assertEquals("{\"v\":1}", SafeFileIO.readTextAtomic(target))

            // moveReplaceAtomic preserves target if source fails/is missing.
            SafeFileIO.writeTextAtomic(target, "{\"v\":2}")
            val missing = File(dir, "missing.tmp")
            val failed = runCatching { SafeFileIO.moveReplaceAtomic(missing, target) }.isFailure
            assertTrue(failed)
            assertEquals("{\"v\":2}", target.readText())

            // moveReplaceAtomic replaces cleanly when source exists.
            val next = File(dir, "next.tmp").apply { writeText("{\"v\":3}") }
            SafeFileIO.moveReplaceAtomic(next, target)
            assertEquals("{\"v\":3}", target.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storesReportWriteFailuresInsteadOfSilentlySwallowing() {
        val dir = createTempDirectory("atomic-stores").toFile()
        try {
            // Place directories where JSON files belong so writes throw IOException.
            File(dir, "saved-places.json").mkdirs()
            val saved = SavedPlacesStore(dir)
            saved.setHome("Home", Coordinate.of(28.6, 77.2)!!)
            assertNotNull(saved.problem.value)

            File(dir, "recovery-journal.json").mkdirs()
            val rec = RecoveryStore(dir) { true }
            val ctx = RideContext.of(
                itinerary = Itinerary(
                    final = RideDestination(
                        coordinate = Coordinate.of(28.6, 77.2)!!,
                        label = "Dest",
                        provenance = DestinationProvenance.MANUAL
                    )
                )
            )!!
            rec.recordCommitted(ctx, 1000L, 2000L)
            assertNotNull(rec.problem.value)

            File(dir, "bike-reports.json").mkdirs()
            val reports = BikeReportsStore(dir)
            reports.save("AA:BB", BikeCapabilityReport(appVersion = "1.0", dateEpochMs = 1L))
            assertNotNull(reports.problem.value)

            val app = ApplicationProvider.getApplicationContext<Application>()
            val bindingsBlocker = File(app.noBackupFilesDir, "handlebar-bindings.json")
            bindingsBlocker.deleteRecursively()
            bindingsBlocker.mkdirs()
            try {
                val hb = HandlebarCoordinator(app, ManualClock())
                hb.setBinding(RiderAction.REPEAT_INSTRUCTION, HandlebarButton.key("n"), HandlebarPress.SHORT)
                hb.awaitPendingWrites()
                assertNotNull(hb.problem.value)
            } finally {
                bindingsBlocker.deleteRecursively()
            }

            // HondaKeyStore keeps in-memory fallback and reports problem when AndroidKeyStore isn't available.
            val honda = HondaKeyStore(app)
            val key = byteArrayOf(1, 2, 3, 4)
            honda.save("11:22:33", key)
            assertTrue(key.contentEquals(honda.load("11:22:33")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeWithTempReplaceHandlesConcurrentWritersWithUniqueTempFiles() {
        val dir = createTempDirectory("atomic-concurrent").toFile()
        try {
            val target = File(dir, "Ride.png")
            val threads = 8
            val iterations = 25
            val startGate = java.util.concurrent.CountDownLatch(1)
            val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            val pool = (0 until threads).map { t ->
                Thread {
                    startGate.await()
                    repeat(iterations) { i ->
                        try {
                            val payload = "thread=$t,iter=$i".repeat(200)
                            SafeFileIO.writeWithTempReplace(target) { tmp ->
                                tmp.writeText(payload)
                            }
                        } catch (e: Throwable) {
                            errors.add(e)
                        }
                    }
                }.also { it.start() }
            }
            startGate.countDown()
            pool.forEach { it.join() }
            assertTrue("Concurrent writeWithTempReplace must not fail: ${errors.map { it.message }}", errors.isEmpty())
            assertTrue(target.exists() && target.length() > 0L)
            val leftoverTmps = dir.listFiles { f -> f.name.endsWith(".tmp") }.orEmpty()
            assertTrue("No stray .tmp files should remain", leftoverTmps.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
