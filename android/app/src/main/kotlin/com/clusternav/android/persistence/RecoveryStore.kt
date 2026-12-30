package com.clusternav.android.persistence

import com.clusternav.core.session.PendingStart
import com.clusternav.core.session.RecoveryJournal
import com.clusternav.core.session.RecoveryOffer
import com.clusternav.core.session.RecoveryPolicy
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideId
import com.clusternav.core.session.RideIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

class RecoveryStore(
    storageDir: File,
    private val isEnabled: () -> Boolean
) {
    private val file = File(storageDir, "recovery-journal.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val suppressed = mutableSetOf<RideId>()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun load(): RecoveryJournal {
        return try {
            val text = SafeFileIO.readTextAtomic(file) ?: return RecoveryJournal()
            json.decodeFromString(RecoveryJournal.serializer(), text)
        } catch (_: Exception) {
            _problem.value = "Couldn't read saved recovery state."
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
        _problem.value = null
        if (file.exists() && !file.delete()) {
            _problem.value = "Couldn't remove saved recovery state."
        }
    }

    private fun save(journal: RecoveryJournal) {
        try {
            SafeFileIO.writeTextAtomic(file, json.encodeToString(RecoveryJournal.serializer(), journal))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride recovery state on this phone."
        }
    }
}
