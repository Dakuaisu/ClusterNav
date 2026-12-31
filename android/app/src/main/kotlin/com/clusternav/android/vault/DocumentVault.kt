package com.clusternav.android.vault

import com.clusternav.android.persistence.SafeFileIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

class DocumentVault(
    storageDir: File,
    private val keys: VaultKeyStore,
    private val scope: CoroutineScope,
    val reminders: VaultExpiryReminders? = null,
    private val imageEncoder: (ByteArray) -> ByteArray = { VaultImage.toNormalizedJpeg(it) }
) {
    enum class State { EMPTY, LOCKED, UNLOCKED, KEY_LOST }

    @Serializable
    private data class Index(
        val schemaVersion: Int = SCHEMA_VERSION,
        val documents: List<VaultDocument> = emptyList()
    )

    val folder = File(storageDir, "Vault")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(State.EMPTY)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _documents = MutableStateFlow<List<VaultDocument>>(emptyList())
    val documents: StateFlow<List<VaultDocument>> = _documents.asStateFlow()

    private val _missingDocuments = MutableStateFlow<Set<String>>(emptySet())
    val missingDocuments: StateFlow<Set<String>> = _missingDocuments.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _deletionNeedsRetry = MutableStateFlow(false)
    val deletionNeedsRetry: StateFlow<Boolean> = _deletionNeedsRetry.asStateFlow()

    private val _listIsDamaged = MutableStateFlow(false)
    val listIsDamaged: StateFlow<Boolean> = _listIsDamaged.asStateFlow()

    val canDeleteAll: Boolean
        get() = _state.value == State.UNLOCKED ||
            _state.value == State.KEY_LOST ||
            _deletionNeedsRetry.value ||
            _listIsDamaged.value

    private val keyLock = Any()
    private var vaultKey: ByteArray? = null
    private var idleJob: Job? = null
    private var generation = 0
    private var hasSealedFiles = false
    private var deleting = false
    private var sceneIsActive = true
    private var authInFlight = false
    private var externalPickerInFlight = false

    init {
        val sealed = sealedFiles()
        hasSealedFiles = sealed.isNotEmpty()
        _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
    }

    fun beginSystemPicker() {
        externalPickerInFlight = true
    }

    fun endSystemPicker() {
        externalPickerInFlight = false
    }

    suspend fun unlock(reason: String): Boolean {
        if (deleting || _deletionNeedsRetry.value || !sceneIsActive) return false
        invalidateUnlock()
        _listIsDamaged.value = false
        val attempt = generation
        return try {
            val sealed = sealedFiles()
            hasSealedFiles = sealed.isNotEmpty()
            val exists = keys.exists()
            if (generation != attempt || !sceneIsActive) return false
            if (!exists && hasSealedFiles) {
                _state.value = State.KEY_LOST
                _problem.value = "These documents can no longer be opened on this phone."
                return false
            }
            authInFlight = true
            val candidate = try {
                keys.key(reason)
            } finally {
                authInFlight = false
            }
            if (generation != attempt) {
                candidate.fill(0)
                return false
            }
            val indexFile = File(folder, INDEX_NAME)
            val indexExists = sealed.any { it.name == INDEX_NAME }
            val index: Index = if (indexExists) {
                val bytes = readLimited(indexFile, MAX_INDEX_BYTES + VaultCrypto.OVERHEAD_BYTES)
                val decoded = try {
                    val plain = VaultCrypto.open(bytes, candidate, VaultCrypto.INDEX_ID, VaultCrypto.Purpose.INDEX)
                    try {
                        json.decodeFromString<Index>(plain.toString(Charsets.UTF_8))
                    } finally {
                        plain.fill(0)
                    }
                } catch (_: Exception) {
                    candidate.fill(0)
                    throw VaultException(VaultError.CORRUPT)
                }
                if (decoded.schemaVersion != SCHEMA_VERSION) {
                    candidate.fill(0)
                    throw VaultException(VaultError.UNSUPPORTED_SCHEMA)
                }
                if (!isValid(decoded)) {
                    candidate.fill(0)
                    throw VaultException(VaultError.CORRUPT)
                }
                decoded
            } else if (sealed.isNotEmpty()) {
                candidate.fill(0)
                throw VaultException(VaultError.CORRUPT)
            } else {
                Index(schemaVersion = SCHEMA_VERSION, documents = emptyList())
            }

            val known = index.documents.map { it.id.lowercase(Locale.ROOT) }.toSet()
            for (file in sealed) {
                if (file.name == INDEX_NAME) continue
                val base = file.name.removeSuffix(".sealed").lowercase(Locale.ROOT)
                if (base !in known) {
                    SafeFileIO.deleteAtomic(file)
                }
            }
            val missing = index.documents.filter { !SafeFileIO.existsAtomic(fileFor(it.id)) }.map { it.id }.toSet()
            _missingDocuments.value = missing
            _documents.value = index.documents
            synchronized(keyLock) {
                vaultKey?.fill(0)
                vaultKey = candidate
            }
            _state.value = State.UNLOCKED
            _problem.value = null
            refreshExpiryReminders()
            touch()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: VaultException) {
            if (generation != attempt) return false
            clearKey()
            _documents.value = emptyList()
            _missingDocuments.value = emptySet()
            if (e.error == VaultError.KEY_LOST) {
                _state.value = State.KEY_LOST
                _problem.value = "These documents can no longer be opened on this phone."
            } else if (e.error == VaultError.CORRUPT) {
                _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
                _listIsDamaged.value = true
                _problem.value = "The list of documents is damaged, so they can't be opened. You can delete them all and start again."
            } else {
                _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
                _problem.value = if (hasSealedFiles) {
                    "Couldn't open the documents. Check the phone's screen lock and try again."
                } else {
                    "Documents need a device screen lock. Check that one is set and try again."
                }
            }
            false
        } catch (_: Exception) {
            if (generation != attempt) return false
            clearKey()
            _documents.value = emptyList()
            _missingDocuments.value = emptySet()
            _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
            _problem.value = "Couldn't open the documents. Check the phone's screen lock and try again."
            false
        }
    }

    fun lock() {
        clear(preservingPendingUnlock = false)
    }

    fun sceneChanged(active: Boolean, background: Boolean) {
        sceneIsActive = active
        if (!active) {
            if (background && authInFlight && _state.value != State.UNLOCKED) {
                clear(preservingPendingUnlock = true)
            } else if (background && externalPickerInFlight && _state.value == State.UNLOCKED) {
                return
            } else {
                clear(preservingPendingUnlock = !background && _state.value != State.UNLOCKED)
            }
        }
    }

    private fun invalidateUnlock() {
        generation += 1
    }

    private fun clear(preservingPendingUnlock: Boolean) {
        if (!preservingPendingUnlock) invalidateUnlock()
        idleJob?.cancel()
        idleJob = null
        clearKey()
        _documents.value = emptyList()
        _missingDocuments.value = emptySet()
        if (_state.value != State.KEY_LOST) {
            _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
        }
    }

    private fun clearKey() {
        synchronized(keyLock) {
            vaultKey?.fill(0)
            vaultKey = null
        }
    }

    private fun copyKeyOrThrow(): ByteArray = synchronized(keyLock) {
        val key = vaultKey ?: throw VaultException(VaultError.LOCKED)
        if (_state.value != State.UNLOCKED) throw VaultException(VaultError.LOCKED)
        key.copyOf()
    }

    fun touch() {
        if (_state.value != State.UNLOCKED) return
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_TIME_MS)
            lock()
        }
    }

    fun setExpiryReminders(on: Boolean) {
        if (_state.value != State.UNLOCKED) return
        reminders?.setEnabled(on)
        if (_state.value == State.UNLOCKED) refreshExpiryReminders()
    }

    private fun refreshExpiryReminders() {
        val missing = _missingDocuments.value
        reminders?.refresh(_documents.value.filter { it.id !in missing })
    }

    suspend fun takeBiometricRebindOffer(): Boolean {
        if (_state.value != State.UNLOCKED || !sceneIsActive) return false
        val attempt = generation
        return try {
            val offer = keys.takeBiometricRebindOffer()
            generation == attempt && _state.value == State.UNLOCKED && sceneIsActive && offer
        } catch (_: Exception) {
            if (generation == attempt) _problem.value = "Couldn't check whether biometric settings changed."
            false
        }
    }

    suspend fun rebind(reason: String): Boolean {
        if (_state.value != State.UNLOCKED) return false
        val attempt = generation
        return try {
            keys.rebind(reason)
            true
        } catch (_: Exception) {
            if (generation == attempt) _problem.value = "Couldn't finish rebinding the documents. Unlock again to continue."
            false
        }
    }

    fun add(
        data: ByteArray,
        kind: VaultDocument.Kind,
        title: String,
        expiryMs: Long?,
        contentType: VaultDocument.ContentType,
        nowMs: Long
    ): VaultDocument {
        val key = copyKeyOrThrow()
        var encodedImage: ByteArray? = null
        try {
            if (_documents.value.size >= MAX_DOCUMENTS) throw VaultException(VaultError.TOO_MANY)
            val plain = when (contentType) {
                VaultDocument.ContentType.PDF -> data
                VaultDocument.ContentType.IMAGE -> imageEncoder(data).also { encodedImage = it }
            }
            if (plain.isEmpty() || plain.size > MAX_BYTES) throw VaultException(VaultError.TOO_LARGE)
            val cleanName = title.trim().take(120).ifEmpty { kind.title }
            val doc = VaultDocument(
                id = UUID.randomUUID().toString().lowercase(Locale.ROOT),
                kind = kind,
                title = cleanName,
                expiryMs = expiryMs,
                addedMs = nowMs,
                contentType = contentType,
                size = plain.size
            )
            val sealed = VaultCrypto.seal(plain, key, doc.id, VaultCrypto.Purpose.FILE)
            folder.mkdirs()
            val dest = fileFor(doc.id)
            try {
                val indexFile = File(folder, INDEX_NAME)
                if (!SafeFileIO.existsAtomic(indexFile)) writeIndex(emptyList(), key)
                SafeFileIO.writeBytesAtomic(dest, sealed)
                writeIndex(_documents.value + doc, key)
            } catch (_: Exception) {
                SafeFileIO.deleteAtomic(dest)
                throw VaultException(VaultError.UNAVAILABLE)
            }
            _documents.value = _documents.value + doc
            hasSealedFiles = true
            refreshExpiryReminders()
            touch()
            return doc
        } finally {
            encodedImage?.fill(0)
            key.fill(0)
        }
    }

    fun open(id: String): ByteArray {
        val key = copyKeyOrThrow()
        try {
            val doc = _documents.value.firstOrNull { it.id == id } ?: throw VaultException(VaultError.MISSING)
            if (id in _missingDocuments.value) throw VaultException(VaultError.MISSING)
            val sealed = readLimited(fileFor(id), MAX_BYTES + VaultCrypto.OVERHEAD_BYTES)
            val plain = VaultCrypto.open(sealed, key, id, VaultCrypto.Purpose.FILE)
            if (plain.size != doc.size) {
                plain.fill(0)
                throw VaultException(VaultError.CORRUPT)
            }
            touch()
            return plain
        } finally {
            key.fill(0)
        }
    }

    fun update(id: String, kind: VaultDocument.Kind, title: String, expiryMs: Long?) {
        val key = copyKeyOrThrow()
        try {
            val idx = _documents.value.indexOfFirst { it.id == id }
            if (idx < 0) throw VaultException(VaultError.MISSING)
            val updated = _documents.value.toMutableList()
            updated[idx] = updated[idx].copy(
                kind = kind,
                title = title.trim().take(120).ifEmpty { kind.title },
                expiryMs = expiryMs
            )
            writeIndex(updated, key)
            _documents.value = updated
            refreshExpiryReminders()
            touch()
        } finally {
            key.fill(0)
        }
    }

    fun delete(id: String) {
        val key = copyKeyOrThrow()
        try {
            if (_documents.value.none { it.id == id }) throw VaultException(VaultError.MISSING)
            val remaining = _documents.value.filterNot { it.id == id }
            writeIndex(remaining, key)
            _documents.value = remaining
            _missingDocuments.value = _missingDocuments.value - id
            refreshExpiryReminders()
            val file = fileFor(id)
            if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
                _problem.value = "The document was removed from the list, but its sealed file couldn't be removed."
                throw VaultException(VaultError.UNAVAILABLE)
            }
            touch()
        } finally {
            key.fill(0)
        }
    }

    suspend fun deleteAll() {
        if (deleting) throw VaultException(VaultError.UNAVAILABLE)
        deleting = true
        try {
            lock()
            val sealed = sealedFiles()
            for (file in sealed) {
                if (file.name != INDEX_NAME && !SafeFileIO.deleteAtomic(file)) {
                    throw VaultException(VaultError.UNAVAILABLE)
                }
            }
            reminders?.cancelAll()
            keys.delete()
            val index = sealed.firstOrNull { it.name == INDEX_NAME }
            if (index != null && !SafeFileIO.deleteAtomic(index)) {
                throw VaultException(VaultError.UNAVAILABLE)
            }
            hasSealedFiles = false
            _deletionNeedsRetry.value = false
            _listIsDamaged.value = false
            _state.value = State.EMPTY
            _problem.value = null
        } catch (_: Exception) {
            _deletionNeedsRetry.value = true
            _problem.value = "Couldn't remove all documents and their key. Try again."
            throw VaultException(VaultError.UNAVAILABLE)
        } finally {
            deleting = false
        }
    }

    private fun isValid(index: Index): Boolean {
        if (index.documents.size > MAX_DOCUMENTS) return false
        val ids = index.documents.map { it.id.lowercase(Locale.ROOT) }.toSet()
        if (ids.size != index.documents.size) return false
        return index.documents.all { it.size in 1..MAX_BYTES && it.title.length <= 120 }
    }

    private fun sealedFiles(): List<File> {
        if (!folder.exists()) return emptyList()
        val names = folder.listFiles().orEmpty()
            .filter { it.isFile && (it.name.endsWith(".sealed") || it.name.endsWith(".sealed.bak")) }
            .mapTo(LinkedHashSet()) { it.name.removeSuffix(".bak") }
        return names.map { File(folder, it) }
    }

    private fun fileFor(id: String): File = File(folder, "${id.lowercase(Locale.ROOT)}.sealed")

    private fun readLimited(file: File, limit: Int): ByteArray = try {
        SafeFileIO.readBytesAtomicLimited(file, limit) ?: throw VaultException(VaultError.MISSING)
    } catch (_: SafeFileIO.FileTooLargeException) {
        throw VaultException(VaultError.TOO_LARGE)
    }

    private fun writeIndex(documents: List<VaultDocument>, key: ByteArray) {
        val plain = json.encodeToString(Index(SCHEMA_VERSION, documents)).toByteArray(Charsets.UTF_8)
        try {
            if (plain.size > MAX_INDEX_BYTES) throw VaultException(VaultError.TOO_LARGE)
            val sealed = VaultCrypto.seal(plain, key, VaultCrypto.INDEX_ID, VaultCrypto.Purpose.INDEX)
            folder.mkdirs()
            SafeFileIO.writeBytesAtomic(File(folder, INDEX_NAME), sealed)
        } finally {
            plain.fill(0)
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_DOCUMENTS = 20
        const val MAX_BYTES = 15 * 1_024 * 1_024
        const val MAX_INDEX_BYTES = 128 * 1_024
        const val IDLE_TIME_MS = 120_000L
        const val INDEX_NAME = "index.sealed"
    }
}
