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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File

class RecoveryStore(
    storageDir: File,
    private val isEnabled: () -> Boolean
) {
    private val file = File(storageDir, "recovery-journal.json")
    private val finishedFile = File(storageDir, "recovery-finished.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val strictJson = Json { ignoreUnknownKeys = false; encodeDefaults = true }

    @Serializable
    private data class WrappedJournal(
        val schemaVersion: Int,
        val journal: RecoveryJournal
    )

    @Serializable
    private data class FinishedRide(
        val rideId: String,
        val atMs: Long
    )

    private var _isBlocked = false
    val isBlocked: Boolean get() = _isBlocked

    var onDiscard: (() -> Unit)? = null

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    init {
        if (!isEnabled()) {
            SafeFileIO.deleteAtomic(finishedFile)
        } else {
            // Inspect existing journal immediately so isBlocked is accurate before writes.
            loadInternal()
        }
    }

    fun load(): RecoveryJournal = loadInternal()

    private fun loadInternal(): RecoveryJournal {
        if (!SafeFileIO.existsAtomic(file)) {
            _isBlocked = false
            return RecoveryJournal()
        }
        val bytes = try {
            SafeFileIO.readBytesAtomicLimited(file, MAX_BYTES)
        } catch (_: SafeFileIO.FileTooLargeException) {
            _isBlocked = true
            _problem.value = "The saved ride was too large. Discard it to continue."
            return RecoveryJournal()
        } catch (_: Exception) {
            _isBlocked = true
            _problem.value = "The saved ride can't be opened right now."
            return RecoveryJournal()
        }
        if (bytes == null) {
            _isBlocked = true
            _problem.value = "The saved ride can't be opened right now."
            return RecoveryJournal()
        }
        val text = bytes.toString(Charsets.UTF_8)
        return try {
            val obj = json.parseToJsonElement(text) as? JsonObject ?: return markDamaged()
            val hasSchema = obj.containsKey("schemaVersion")
            if (hasSchema) {
                if (obj.keys != setOf("schemaVersion", "journal")) {
                    return markDamaged()
                }
                val version = (obj["schemaVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    ?: return markDamaged()
                if (version != RecoveryJournal.SCHEMA_VERSION) {
                    _isBlocked = true
                    _problem.value = "A saved ride from a newer version can't be read. Discard it to continue."
                    return RecoveryJournal()
                }
                val journalObj = obj["journal"] as? JsonObject ?: return markDamaged()
                if (journalObj.isEmpty()) return markDamaged()
                val journal = strictJson.decodeFromJsonElement(RecoveryJournal.serializer(), journalObj)
                _isBlocked = false
                _problem.value = null
                journal
            } else {
                if (obj.isEmpty()) return markDamaged()
                val hasLegacyCommitted = obj["lastCommitted"]?.let { it is JsonObject || it === JsonNull } == true
                val hasLegacyPending = obj["pendingStart"]?.let { it is JsonObject || it === JsonNull } == true
                if (!hasLegacyCommitted && !hasLegacyPending) {
                    return markDamaged()
                }
                val legacy = strictJson.decodeFromJsonElement(RecoveryJournal.serializer(), obj)
                _isBlocked = false
                _problem.value = null
                legacy
            }
        } catch (_: Exception) {
            markDamaged()
        }
    }

    private fun markDamaged(): RecoveryJournal {
        _isBlocked = true
        _problem.value = "The saved ride was damaged. Discard it to continue."
        return RecoveryJournal()
    }

    fun pendingOffer(nowMs: Long): RecoveryOffer? {
        if (!isEnabled()) return null
        val journal = loadInternal()
        if (_isBlocked) return null
        val pruned = pruneExpired(journal, nowMs)
        if (pruned != journal) {
            if (pruned.isEmpty) {
                SafeFileIO.deleteAtomic(file)
            } else {
                save(pruned)
            }
        }
        return RecoveryPolicy.offer(pruned, nowMs, finishedIds(nowMs))
    }

    fun recordCommitted(context: RideContext, startedAtMs: Long, nowMs: Long) {
        if (!isEnabled()) return
        loadInternal()
        if (_isBlocked) return
        save(RecoveryJournal(lastCommitted = RideIntent(context, startedAtMs, nowMs), pendingStart = null))
    }

    fun recordPendingStart(context: RideContext, reason: String, nowMs: Long) {
        if (!isEnabled()) return
        val current = pruneExpired(loadInternal(), nowMs)
        if (_isBlocked) return
        save(current.copy(pendingStart = PendingStart(context, reason, nowMs)))
    }

    fun clearPendingStart(nowMs: Long, rideId: RideId? = null) {
        if (!isEnabled()) return
        val current = loadInternal()
        val pending = current.pendingStart ?: return
        if (_isBlocked || (rideId != null && pending.context.id != rideId)) return
        val updated = current.copy(pendingStart = null)
        if (updated.isEmpty) {
            SafeFileIO.deleteAtomic(file)
        } else {
            save(updated)
        }
    }

    fun clearRide(rideId: RideId, nowMs: Long = System.currentTimeMillis()) {
        if (!isEnabled()) {
            SafeFileIO.deleteAtomic(finishedFile)
            SafeFileIO.deleteAtomic(file)
            return
        }
        val currentFinished = loadFinished(nowMs).filterNot { it.rideId == rideId.raw } +
            FinishedRide(rideId.raw, nowMs)
        saveFinished(currentFinished)
        val current = loadInternal()
        if (_isBlocked) return
        val updated = current.copy(
            lastCommitted = current.lastCommitted?.takeUnless { it.context.id == rideId },
            pendingStart = current.pendingStart?.takeUnless { it.context.id == rideId }
        )
        if (updated.isEmpty) {
            SafeFileIO.deleteAtomic(file)
        } else {
            save(updated)
        }
    }

    fun discard() = clearAll()

    fun clearAll() {
        _isBlocked = false
        _problem.value = null
        onDiscard?.invoke()
        SafeFileIO.deleteAtomic(finishedFile)
        if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
            _problem.value = "Couldn't remove saved recovery state."
        }
    }

    private fun pruneExpired(journal: RecoveryJournal, nowMs: Long): RecoveryJournal {
        val committed = journal.lastCommitted?.takeIf { RecoveryPolicy.isCurrent(it.checkpointAtMs, nowMs) }
        val pending = journal.pendingStart?.takeIf { RecoveryPolicy.isCurrent(it.recordedAtMs, nowMs) }
        return RecoveryJournal(lastCommitted = committed, pendingStart = pending)
    }

    private fun loadFinished(nowMs: Long): List<FinishedRide> {
        val text = try {
            SafeFileIO.readTextAtomic(finishedFile)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(FinishedRide.serializer()), text)
        }.getOrNull() ?: return emptyList()
        return parsed.filter { RecoveryPolicy.isCurrent(it.atMs, nowMs) }
    }

    private fun finishedIds(nowMs: Long): Set<RideId> =
        loadFinished(nowMs).map { RideId(it.rideId) }.toSet()

    private fun saveFinished(list: List<FinishedRide>) {
        runCatching {
            SafeFileIO.writeTextAtomic(
                finishedFile,
                json.encodeToString(ListSerializer(FinishedRide.serializer()), list)
            )
        }
    }

    private fun save(journal: RecoveryJournal) {
        if (_isBlocked) return
        try {
            SafeFileIO.writeTextAtomic(
                file,
                json.encodeToString(
                    WrappedJournal.serializer(),
                    WrappedJournal(schemaVersion = RecoveryJournal.SCHEMA_VERSION, journal = journal)
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride recovery state on this phone."
        }
    }

    companion object {
        const val MAX_BYTES = 64 * 1024
    }
}
