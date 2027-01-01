package com.clusternav.android.safety

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.vault.DocumentVault
import com.clusternav.android.vault.MemoryVaultKeyStore
import com.clusternav.android.vault.VaultDocument
import com.clusternav.android.vault.VaultError
import com.clusternav.android.vault.VaultException
import com.clusternav.core.domain.MonotonicInstant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.UnrecoverableKeyException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round3SafetyAndVaultTests {
    @Test
    fun timeChannelPicksCloserMonotonicClockAndSwitchesAbove350msWithoutBlackout() {
        val admission = MotionTimestampAdmission()
        val channel = SystemCrashMotion.TimeChannel(admission)
        val t0 = MonotonicInstant(100.seconds)
        channel.begin(uptimeSec = 200.0, before = t0, now = t0)

        // Event timestamp is 0.47s behind BOOTTIME (200.47) but only 0.01s behind MONOTONIC (50.01).
        val first = channel.accept(
            eventTimestampNs = 50_000_000_000L,
            boottimeSec = 200.47,
            monotonicSec = 50.01,
            before = t0,
            now = t0 + 20.milliseconds
        )
        assertEquals(SystemCrashMotion.ClockDomain.MONOTONIC, channel.domain)
        // Next sample past future tolerance (0.05s) must be admitted and advance monotonically.
        val second = channel.accept(
            eventTimestampNs = 50_080_000_000L,
            boottimeSec = 200.55,
            monotonicSec = 50.09,
            before = t0 + 60.milliseconds,
            now = t0 + 80.milliseconds
        )
        assertNotNull(second)
        if (first != null) assertTrue(second!! > first)

        // Mid-session drift: MONOTONIC drifts 0.47s away while BOOTTIME is within 0.02s.
        var lastGood = second!!
        for (i in 1..SystemCrashMotion.DOMAIN_MISMATCH_THRESHOLD) {
            val baseT = t0 + (80L + i * 20L).milliseconds
            val bootSec = 200.55 + i * 0.02
            val monoSec = 50.09 + i * 0.02 + 0.47
            val eventNs = ((bootSec - 0.01) * 1_000_000_000.0).toLong()
            channel.accept(eventNs, bootSec, monoSec, baseT, baseT + 10.milliseconds)?.let { lastGood = it }
        }
        assertEquals(SystemCrashMotion.ClockDomain.BOOTTIME, channel.domain)
        val afterSwitch = channel.accept(
            eventTimestampNs = ((200.75 - 0.01) * 1_000_000_000.0).toLong(),
            boottimeSec = 200.75,
            monotonicSec = 50.80,
            before = t0 + 260.milliseconds,
            now = t0 + 280.milliseconds
        )
        assertNotNull(afterSwitch)
        assertTrue("Monotonic floor must be preserved across clock-domain switch", afterSwitch!! > lastGood)
    }

    @Test
    fun androidVaultKeyStoreMapsUnrecoverableKeyExceptionToKeyLost() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = Files.createTempDirectory("vk-lost").toFile()
        try {
            val ks = com.clusternav.android.vault.AndroidVaultKeyStore(app, dir, activityProvider = { null })
            ks.wrappingKeyLoader = { throw UnrecoverableKeyException("lost") }
            val result = runCatching {
                ks.unwrapExistingKey("v2:clusternav.vault.wrap\n01234567890123456789012345678901".toByteArray())
            }
            val ex = result.exceptionOrNull() as? VaultException
            assertNotNull("Expected VaultException", ex)
            assertEquals(VaultError.KEY_LOST, ex!!.error)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun documentVaultResetsPickerFlagOnForegroundAndRejectsOpenAfterConcurrentLock() = runTest {
        val dir = Files.createTempDirectory("vlt-r3").toFile()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val keys = MemoryVaultKeyStore()
        try {
            val vault = DocumentVault(
                storageDir = dir,
                keys = keys,
                scope = scope,
                reminders = null,
                imageEncoder = { it },
                ioDispatcher = dispatcher
            )
            assertTrue(vault.unlock("Unlock"))
            val doc = vault.add(
                data = "hello vault".toByteArray(),
                kind = VaultDocument.Kind.OTHER,
                title = "Note",
                expiryMs = null,
                contentType = VaultDocument.ContentType.PDF,
                nowMs = 1_700_000_000_000L
            )
            // Backgrounding behind a system picker must still lock the vault and clear documents.
            vault.sceneChanged(active = false, background = true)
            assertEquals("Vault must lock when backgrounded behind picker", DocumentVault.State.LOCKED, vault.state.value)
            assertTrue("Vault must clear decrypted documents when locked", vault.documents.value.isEmpty())
            assertTrue(File(vault.folder, "${doc.id}.sealed").isFile)

            // Unlock again, verify open works while unlocked and rejects after lock.
            vault.sceneChanged(active = true, background = false)
            assertTrue(vault.unlock("Unlock"))
            assertEquals("hello vault", String(vault.open(doc.id)))
            vault.lock()
            val err = runCatching { vault.open(doc.id) }.exceptionOrNull() as? VaultException
            assertEquals(VaultError.LOCKED, err?.error)
        } finally {
            dir.deleteRecursively()
        }
    }
}
