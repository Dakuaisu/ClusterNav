package com.clusternav.android.vault

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.garage.ReminderRequest
import com.clusternav.android.garage.ReminderScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultCryptoAndStoreTests {
    private class FakeScheduler : ReminderScheduler {
        val scheduled = mutableMapOf<String, ReminderRequest>()
        override fun hasPermission(): Boolean = true
        override fun schedule(request: ReminderRequest) { scheduled[request.id] = request }
        override fun cancel(ids: Collection<String>) { ids.forEach { scheduled.remove(it) } }
        override fun pending(): List<String> = scheduled.keys.toList()
        override fun scheduledFireAt(id: String): Long? = scheduled[id]?.fireAtMs
    }

    @Test
    fun aesGcmSealsWithAadAndRejectsTamperedIdOrPurpose() {
        val key = ByteArray(32) { it.toByte() }
        val plain = "secret document".toByteArray()
        val id = UUID.randomUUID().toString()
        val sealed = VaultCrypto.seal(plain, key, id, VaultCrypto.Purpose.FILE)
        assertEquals("secret document", String(VaultCrypto.open(sealed, key, id, VaultCrypto.Purpose.FILE)))

        // Wrong purpose rejected.
        assertTrue(runCatching { VaultCrypto.open(sealed, key, id, VaultCrypto.Purpose.INDEX) }.isFailure)
        // Wrong ID rejected.
        assertTrue(runCatching { VaultCrypto.open(sealed, key, UUID.randomUUID().toString(), VaultCrypto.Purpose.FILE) }.isFailure)
        // Bit flip rejected.
        val flipped = sealed.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertTrue(runCatching { VaultCrypto.open(flipped, key, id, VaultCrypto.Purpose.FILE) }.isFailure)
    }

    @Test
    fun vaultHandlesAddOpenIdleLockKeyLossAndPrivacySafeReminders() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("vlt-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val dir = java.nio.file.Files.createTempDirectory("vlt").toFile()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val scheduler = FakeScheduler()
        val nowMs = 1_700_000_000_000L
        val reminders = VaultExpiryReminders(scheduler, prefs, nowMs = { nowMs })
        val keys = MemoryVaultKeyStore()
        try {
            val vault = DocumentVault(
                storageDir = dir,
                keys = keys,
                scope = scope,
                reminders = reminders,
                imageEncoder = { it }
            )
            assertEquals(DocumentVault.State.EMPTY, vault.state.value)
            assertTrue(vault.unlock("Unlock"))
            assertEquals(DocumentVault.State.UNLOCKED, vault.state.value)

            // Add secret document with expiry 30 days ahead; reminder MUST NOT contain title!
            vault.setExpiryReminders(true)
            val secretTitle = "Policy ABC-123456789"
            val doc = vault.add(
                data = "%PDF-1.7 test".toByteArray(),
                kind = VaultDocument.Kind.INSURANCE,
                title = secretTitle,
                expiryMs = nowMs + 30L * 86_400_000L,
                contentType = VaultDocument.ContentType.PDF,
                nowMs = nowMs
            )
            assertTrue(File(vault.folder, DocumentVault.INDEX_NAME).isFile)
            assertEquals("%PDF-1.7 test", String(vault.open(doc.id)))
            assertEquals(2, scheduler.scheduled.size)
            for (req in scheduler.scheduled.values) {
                assertEquals("Insurance", req.title)
                assertFalse("Document title must never appear in notifications", req.title.contains(secretTitle) || req.body.contains(secretTitle))
            }

            // Idle lock after 120 s clears in-memory docs & locks.
            scope.advanceTimeBy(DocumentVault.IDLE_TIME_MS + 1L)
            scope.runCurrent()
            assertEquals(DocumentVault.State.LOCKED, vault.state.value)
            assertTrue(vault.documents.value.isEmpty())

            // Key loss transitions to KEY_LOST without wiping sealed files.
            keys.failKeyLost = true
            assertFalse(vault.unlock("Unlock"))
            assertEquals(DocumentVault.State.KEY_LOST, vault.state.value)
            assertTrue(File(vault.folder, "${doc.id}.sealed").isFile)

            // deleteAll removes sealed files, cancels vault reminders, and deletes key.
            vault.deleteAll()
            assertEquals(DocumentVault.State.EMPTY, vault.state.value)
            assertTrue(keys.deleted)
            assertTrue(scheduler.pending().isEmpty())
            assertFalse(File(vault.folder, DocumentVault.INDEX_NAME).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentLockDuringAddRejectsCommitAndLeavesVaultLockedWithoutOrphans() = runTest {
        val dir = java.nio.file.Files.createTempDirectory("vlt-race").toFile()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val keys = MemoryVaultKeyStore()
        var vaultRef: DocumentVault? = null
        try {
            val vault = DocumentVault(
                storageDir = dir,
                keys = keys,
                scope = scope,
                reminders = null,
                imageEncoder = { bytes ->
                    vaultRef?.lock()
                    bytes
                }
            )
            vaultRef = vault
            assertTrue(vault.unlock("Unlock"))
            val result = runCatching {
                vault.add(
                    data = byteArrayOf(1, 2, 3, 4),
                    kind = VaultDocument.Kind.OTHER,
                    title = "In-flight",
                    expiryMs = null,
                    contentType = VaultDocument.ContentType.IMAGE,
                    nowMs = 1_700_000_000_000L
                )
            }
            assertTrue(result.exceptionOrNull() is VaultException)
            assertEquals(VaultError.LOCKED, (result.exceptionOrNull() as VaultException).error)
            assertEquals(DocumentVault.State.EMPTY, vault.state.value)
            assertTrue(vault.documents.value.isEmpty())
            val remainingSealed = vault.folder.listFiles().orEmpty().filter { it.name.endsWith(".sealed") }
            assertTrue("Expected no sealed files after aborted add, got $remainingSealed", remainingSealed.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun duePendingExpiryReminderIsNotCancelledOnUnlockRefresh() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("vlt-due-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        var currentMs = 1_700_000_000_000L
        val scheduler = FakeScheduler()
        val reminders = VaultExpiryReminders(scheduler, prefs, nowMs = { currentMs })
        reminders.setEnabled(true)

        val doc = VaultDocument(
            id = "doc-1",
            kind = VaultDocument.Kind.INSURANCE,
            title = "Secret",
            expiryMs = currentMs + 20L * 86_400_000L,
            addedMs = currentMs,
            contentType = VaultDocument.ContentType.PDF,
            size = 100
        )
        reminders.refresh(listOf(doc))
        val advanceId = "vault.doc-1.expiry.advance"
        val dueAt = scheduler.scheduled[advanceId]!!.fireAtMs
        assertTrue(scheduler.pending().contains(advanceId))

        // Past dueAt before WorkManager delivers it; unlocking refreshes reminders.
        currentMs = dueAt + 300_000L
        reminders.refresh(listOf(doc))
        assertTrue("Due pending expiry reminder must not be cancelled on refresh", scheduler.pending().contains(advanceId))

        // Deleting the document cancels the due reminder.
        reminders.refresh(emptyList())
        assertFalse(scheduler.pending().contains(advanceId))
    }
}
