package com.clusternav.android.persistence

import com.clusternav.core.session.PendingStart
import com.clusternav.core.session.RecoveryJournal
import com.clusternav.core.session.RecoveryOffer
import com.clusternav.core.session.RecoveryPolicy
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideId
import com.clusternav.core.session.RideIntent
import kotlinx.serialization.json.Json
import java.io.File

class RecoveryStore(
    storageDir: File,
    private val isEnabled: () -> Boolean
) {
    private val file = File(storageDir, "recovery-journal.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val suppressed = mutableSetOf<RideId>()

    fun load(): RecoveryJournal {
        if (!file.exists()) return RecoveryJournal()
        return try {
            json.decodeFromString(RecoveryJournal.serializer(), file.readText())
        } catch (_: Exception) {
            RecoveryJournal()
        }
    }

    fun pendingOffer(nowMs: Long): RecoveryOffer? {
        if (!isEnabled()) return null
        return RecoveryPolicy.offer(load(), nowMs, suppressed)
    }

    fun recordCommitted(context: RideContext, startedAtMs: Long, nowMs: Long) {
        if (!isEnabled()) return
        val current = load()
        save(current.copy(lastCommitted = RideIntent(context, startedAtMs, nowMs), pendingStart = null))
    }

    fun recordPendingStart(context: RideContext, reason: String, nowMs: Long) {
        if (!isEnabled()) return
        val current = load()
        save(current.copy(pendingStart = PendingStart(context, reason, nowMs)))
    }

    fun clearRide(rideId: RideId) {
        suppressed.add(rideId)
        val current = load()
        val updated = current.copy(
            lastCommitted = current.lastCommitted?.takeUnless { it.context.id == rideId },
            pendingStart = current.pendingStart?.takeUnless { it.context.id == rideId }
        )
        if (updated.isEmpty) clearAll() else save(updated)
    }

    fun clearAll() {
        suppressed.clear()
        if (file.exists()) file.delete()
    }

    private fun save(journal: RecoveryJournal) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(RecoveryJournal.serializer(), journal))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }
}
