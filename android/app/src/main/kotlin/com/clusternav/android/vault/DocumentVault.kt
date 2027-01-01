package com.clusternav.android.vault

import com.clusternav.android.persistence.SafeFileIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val imageEncoder: (ByteArray) -> ByteArray = { VaultImage.toNormalizedJpeg(it) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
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

    // Strict lock ordering: always acquire ioLock before stateLock.
    private val ioLock = Any()
    private val stateLock = Any()
    private var vaultKey: ByteArray? = null
    private var idleJob: Job? = null
    private var generation = 0
    private var hasSealedFiles = false
    private var deleting = false
    private var sceneIsActive = true
    private var authInFlight = false
    private var externalPickerInFlight = false

    val isSceneActive: Boolean
        get() = synchronized(stateLock) { sceneIsActive }

    init {
        val sealed = sealedFiles()
        hasSealedFiles = sealed.isNotEmpty()
        _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
    }

    fun beginSystemPicker() {
        synchronized(stateLock) { externalPickerInFlight = true }
    }

    fun endSystemPicker() {
        synchronized(stateLock) { externalPickerInFlight = false }
    }

    suspend fun unlock(reason: String): Boolean {
        val attempt = synchronized(stateLock) {
            if (deleting || _deletionNeedsRetry.value || !sceneIsActive) return false
            invalidateUnlockLocked()
            _listIsDamaged.value = false
            generation
        }
        return try {
            val sealed = withContext(ioDispatcher) {
                synchronized(ioLock) { sealedFiles() }
            }
            val hasFiles = sealed.isNotEmpty()
            synchronized(stateLock) {
                if (generation != attempt || !sceneIsActive || deleting) return false
                hasSealedFiles = hasFiles
            }
            val exists = keys.exists()
            synchronized(stateLock) {
                if (generation != attempt || !sceneIsActive || deleting) return false
                if (!exists && hasFiles) {
                    _state.value = State.KEY_LOST
                    _problem.value = "These documents can no longer be opened on this phone."
                    return false
                }
                authInFlight = true
            }
            val candidate = try {
                keys.key(reason)
            } finally {
                synchronized(stateLock) { authInFlight = false }
            }
            if (synchronized(stateLock) { generation != attempt || !sceneIsActive || deleting }) {
                candidate.fill(0)
                return false
            }
            val unlockOutcome = try {
                withContext(ioDispatcher) {
                    synchronized(ioLock) {
                        val indexFile = File(folder, INDEX_NAME)
                        val indexExists = sealed.any { it.name == INDEX_NAME }
                        val index = if (indexExists) {
                            val bytes = readLimited(indexFile, MAX_INDEX_BYTES + VaultCrypto.OVERHEAD_BYTES)
                            val decoded = try {
                                val plain = VaultCrypto.open(bytes, candidate, VaultCrypto.INDEX_ID, VaultCrypto.Purpose.INDEX)
                                try {
                                    json.decodeFromString<Index>(plain.toString(Charsets.UTF_8))
                                } finally {
                                    plain.fill(0)
                                }
                            } catch (_: Exception) {
                                throw VaultException(VaultError.CORRUPT)
                            }
                            if (decoded.schemaVersion != SCHEMA_VERSION) {
                                throw VaultException(VaultError.UNSUPPORTED_SCHEMA)
                            }
                            if (!isValid(decoded)) {
                                throw VaultException(VaultError.CORRUPT)
                            }
                            decoded
                        } else if (sealed.isNotEmpty()) {
                            throw VaultException(VaultError.CORRUPT)
                        } else {
                            Index(schemaVersion = SCHEMA_VERSION, documents = emptyList())
                        }
                        if (synchronized(stateLock) { generation != attempt || !sceneIsActive || deleting }) {
                            return@withContext null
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
                        index to missing
                    }
                }
            } catch (t: Throwable) {
                candidate.fill(0)
                throw t
            }
            if (unlockOutcome == null) {
                candidate.fill(0)
                return false
            }
            val (index, missing) = unlockOutcome
            val committed = synchronized(stateLock) {
                if (generation != attempt || !sceneIsActive || deleting) {
                    candidate.fill(0)
                    false
                } else {
                    _missingDocuments.value = missing
                    _documents.value = index.documents
                    vaultKey?.fill(0)
                    vaultKey = candidate
                    _state.value = State.UNLOCKED
                    _problem.value = null
                    true
                }
            }
            if (!committed) return false
            refreshExpiryReminders()
            touch()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: VaultException) {
            synchronized(stateLock) {
                if (generation != attempt) return false
                clearKeyLocked()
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
            }
            false
        } catch (_: Exception) {
            synchronized(stateLock) {
                if (generation != attempt) return false
                clearKeyLocked()
                _documents.value = emptyList()
                _missingDocuments.value = emptySet()
                _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
                _problem.value = "Couldn't open the documents. Check the phone's screen lock and try again."
            }
            false
        }
    }

    fun lock() {
        synchronized(stateLock) { clearLocked(preservingPendingUnlock = false) }
    }

    fun sceneChanged(active: Boolean, background: Boolean) {
        synchronized(stateLock) {
            sceneIsActive = active
            if (active && !background) {
                externalPickerInFlight = false
            }
            if (!active) {
                if (background && authInFlight && _state.value != State.UNLOCKED) {
                    clearLocked(preservingPendingUnlock = true)
                } else if (background && externalPickerInFlight && _state.value == State.UNLOCKED) {
                    return
                } else {
                    clearLocked(preservingPendingUnlock = !background && _state.value != State.UNLOCKED)
                }
            }
        }
    }

    private fun invalidateUnlockLocked() {
        generation += 1
    }

    private fun clearLocked(preservingPendingUnlock: Boolean) {
        if (!preservingPendingUnlock) invalidateUnlockLocked()
        externalPickerInFlight = false
        idleJob?.cancel()
        idleJob = null
        clearKeyLocked()
        _documents.value = emptyList()
        _missingDocuments.value = emptySet()
        if (_state.value != State.KEY_LOST) {
            _state.value = if (hasSealedFiles) State.LOCKED else State.EMPTY
        }
    }

    private fun clearKeyLocked() {
        vaultKey?.fill(0)
        vaultKey = null
    }

    private fun copyKeyOrThrowLocked(): ByteArray {
        val key = vaultKey ?: throw VaultException(VaultError.LOCKED)
        if (_state.value != State.UNLOCKED || deleting) throw VaultException(VaultError.LOCKED)
        return key.copyOf()
    }

    fun touch() {
        synchronized(stateLock) {
            if (_state.value != State.UNLOCKED) return
            idleJob?.cancel()
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                delay(IDLE_TIME_MS)
                val shouldLock = synchronized(stateLock) { idleJob === job }
                if (shouldLock) lock()
            }
            idleJob = job
            job.start()
        }
    }

    fun setExpiryReminders(on: Boolean) {
        val docs = synchronized(stateLock) {
            if (_state.value != State.UNLOCKED) return
            val missing = _missingDocuments.value
            _documents.value.filter { it.id !in missing }
        }
        reminders?.setEnabled(on)
        val stillUnlocked = synchronized(stateLock) { _state.value == State.UNLOCKED }
        if (stillUnlocked) reminders?.refresh(docs)
    }

    private fun refreshExpiryReminders() {
        val docs = synchronized(stateLock) {
            if (_state.value != State.UNLOCKED) return
            val missing = _missingDocuments.value
            _documents.value.filter { it.id !in missing }
        }
        reminders?.refresh(docs)
    }

    suspend fun takeBiometricRebindOffer(): Boolean {
        val attempt = synchronized(stateLock) {
            if (_state.value != State.UNLOCKED || !sceneIsActive) return false
            generation
        }
        return try {
            val offer = keys.takeBiometricRebindOffer()
            synchronized(stateLock) {
                generation == attempt && _state.value == State.UNLOCKED && sceneIsActive && offer
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            synchronized(stateLock) {
                if (generation == attempt) _problem.value = "Couldn't check whether biometric settings changed."
            }
            false
        }
    }

    suspend fun rebind(reason: String): Boolean {
        val attempt = synchronized(stateLock) {
            if (_state.value != State.UNLOCKED) return false
            authInFlight = true
            generation
        }
        return try {
            keys.rebind(reason)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            synchronized(stateLock) {
                if (generation == attempt) _problem.value = "Couldn't finish rebinding the documents. Unlock again to continue."
            }
            false
        } finally {
            synchronized(stateLock) { authInFlight = false }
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
        val preCheckKey: ByteArray
        val preAttempt: Int
        val preDocs: List<VaultDocument>
        synchronized(stateLock) {
            preCheckKey = copyKeyOrThrowLocked()
            preAttempt = generation
            preDocs = _documents.value
        }
        preCheckKey.fill(0)
        if (preDocs.size >= MAX_DOCUMENTS) throw VaultException(VaultError.TOO_MANY)
        var encodedImage: ByteArray? = null
        try {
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
            synchronized(ioLock) {
                val attempt: Int
                val key: ByteArray
                val currentDocs: List<VaultDocument>
                synchronized(stateLock) {
                    if (generation != preAttempt) throw VaultException(VaultError.LOCKED)
                    key = copyKeyOrThrowLocked()
                    attempt = generation
                    currentDocs = _documents.value
                }
                try {
                    if (currentDocs.size >= MAX_DOCUMENTS) throw VaultException(VaultError.TOO_MANY)
                    val sealed = VaultCrypto.seal(plain, key, doc.id, VaultCrypto.Purpose.FILE)
                    folder.mkdirs()
                    val dest = fileFor(doc.id)
                    val nextDocs = currentDocs + doc
                    val stillValidBeforeCommit = synchronized(stateLock) {
                        generation == attempt && _state.value == State.UNLOCKED && vaultKey != null && !deleting
                    }
                    if (!stillValidBeforeCommit) throw VaultException(VaultError.LOCKED)
                    val indexFile = File(folder, INDEX_NAME)
                    var wroteInitialEmptyIndex = false
                    try {
                        if (!SafeFileIO.existsAtomic(indexFile)) {
                            writeIndex(emptyList(), key)
                            wroteInitialEmptyIndex = true
                        }
                        SafeFileIO.writeBytesAtomic(dest, sealed)
                        val stillValidForIndex = synchronized(stateLock) {
                            generation == attempt && _state.value == State.UNLOCKED && vaultKey != null && !deleting
                        }
                        if (!stillValidForIndex) {
                            SafeFileIO.deleteAtomic(dest)
                            if (wroteInitialEmptyIndex) SafeFileIO.deleteAtomic(indexFile)
                            throw VaultException(VaultError.LOCKED)
                        }
                        writeIndex(nextDocs, key)
                    } catch (e: VaultException) {
                        if (e.error == VaultError.LOCKED) throw e
                        SafeFileIO.deleteAtomic(dest)
                        if (wroteInitialEmptyIndex) SafeFileIO.deleteAtomic(indexFile)
                        throw VaultException(VaultError.UNAVAILABLE)
                    } catch (_: Exception) {
                        SafeFileIO.deleteAtomic(dest)
                        if (wroteInitialEmptyIndex) SafeFileIO.deleteAtomic(indexFile)
                        throw VaultException(VaultError.UNAVAILABLE)
                    }
                    val updated = synchronized(stateLock) {
                        hasSealedFiles = true
                        if (generation == attempt && _state.value == State.UNLOCKED && !deleting) {
                            _documents.value = nextDocs
                            true
                        } else {
                            if (_state.value == State.EMPTY) _state.value = State.LOCKED
                            false
                        }
                    }
                    if (updated) {
                        refreshExpiryReminders()
                        touch()
                    }
                    return doc
                } finally {
                    key.fill(0)
                }
            }
        } finally {
            encodedImage?.fill(0)
        }
    }

    fun open(id: String): ByteArray {
        synchronized(ioLock) {
            val attempt: Int
            val key: ByteArray
            val doc: VaultDocument
            synchronized(stateLock) {
                key = copyKeyOrThrowLocked()
                attempt = generation
                doc = _documents.value.firstOrNull { it.id == id } ?: run {
                    key.fill(0)
                    throw VaultException(VaultError.MISSING)
                }
                if (id in _missingDocuments.value) {
                    key.fill(0)
                    throw VaultException(VaultError.MISSING)
                }
            }
            try {
                val sealed = readLimited(fileFor(id), MAX_BYTES + VaultCrypto.OVERHEAD_BYTES)
                val plain = VaultCrypto.open(sealed, key, id, VaultCrypto.Purpose.FILE)
                if (plain.size != doc.size) {
                    plain.fill(0)
                    throw VaultException(VaultError.CORRUPT)
                }
                val stillUnlocked = synchronized(stateLock) {
                    generation == attempt && _state.value == State.UNLOCKED && !deleting
                }
                if (!stillUnlocked) {
                    plain.fill(0)
                    throw VaultException(VaultError.LOCKED)
                }
                touch()
                return plain
            } finally {
                key.fill(0)
            }
        }
    }

    fun update(id: String, kind: VaultDocument.Kind, title: String, expiryMs: Long?) {
        synchronized(ioLock) {
            val attempt: Int
            val key: ByteArray
            val currentDocs: List<VaultDocument>
            synchronized(stateLock) {
                key = copyKeyOrThrowLocked()
                attempt = generation
                currentDocs = _documents.value
            }
            try {
                val idx = currentDocs.indexOfFirst { it.id == id }
                if (idx < 0) throw VaultException(VaultError.MISSING)
                val updatedDocs = currentDocs.toMutableList()
                updatedDocs[idx] = updatedDocs[idx].copy(
                    kind = kind,
                    title = title.trim().take(120).ifEmpty { kind.title },
                    expiryMs = expiryMs
                )
                val stillValid = synchronized(stateLock) {
                    generation == attempt && _state.value == State.UNLOCKED && vaultKey != null && !deleting
                }
                if (!stillValid) throw VaultException(VaultError.LOCKED)
                writeIndex(updatedDocs, key)
                val applied = synchronized(stateLock) {
                    if (generation == attempt && _state.value == State.UNLOCKED && !deleting) {
                        _documents.value = updatedDocs
                        true
                    } else {
                        false
                    }
                }
                if (applied) {
                    refreshExpiryReminders()
                    touch()
                }
            } finally {
                key.fill(0)
            }
        }
    }

    fun delete(id: String) {
        synchronized(ioLock) {
            val attempt: Int
            val key: ByteArray
            val currentDocs: List<VaultDocument>
            synchronized(stateLock) {
                key = copyKeyOrThrowLocked()
                attempt = generation
                currentDocs = _documents.value
            }
            try {
                if (currentDocs.none { it.id == id }) throw VaultException(VaultError.MISSING)
                val remaining = currentDocs.filterNot { it.id == id }
                val stillValid = synchronized(stateLock) {
                    generation == attempt && _state.value == State.UNLOCKED && vaultKey != null && !deleting
                }
                if (!stillValid) throw VaultException(VaultError.LOCKED)
                writeIndex(remaining, key)
                val applied = synchronized(stateLock) {
                    if (generation == attempt && _state.value == State.UNLOCKED && !deleting) {
                        _documents.value = remaining
                        _missingDocuments.value = _missingDocuments.value - id
                        true
                    } else {
                        false
                    }
                }
                if (applied) refreshExpiryReminders()
                val file = fileFor(id)
                if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
                    synchronized(stateLock) {
                        if (generation == attempt) {
                            _problem.value = "The document was removed from the list, but its sealed file couldn't be removed."
                        }
                    }
                    throw VaultException(VaultError.UNAVAILABLE)
                }
                if (applied) touch()
            } finally {
                key.fill(0)
            }
        }
    }

    suspend fun deleteAll() {
        synchronized(stateLock) {
            if (deleting) throw VaultException(VaultError.UNAVAILABLE)
            deleting = true
            clearLocked(preservingPendingUnlock = false)
        }
        try {
            val index = withContext(ioDispatcher) {
                synchronized(ioLock) {
                    val sealed = sealedFiles()
                    for (file in sealed) {
                        if (file.name != INDEX_NAME && !SafeFileIO.deleteAtomic(file)) {
                            throw VaultException(VaultError.UNAVAILABLE)
                        }
                    }
                    reminders?.cancelAll()
                    sealed.firstOrNull { it.name == INDEX_NAME }
                }
            }
            keys.delete()
            withContext(ioDispatcher) {
                synchronized(ioLock) {
                    if (index != null && !SafeFileIO.deleteAtomic(index)) {
                        throw VaultException(VaultError.UNAVAILABLE)
                    }
                }
            }
            synchronized(stateLock) {
                hasSealedFiles = false
                _deletionNeedsRetry.value = false
                _listIsDamaged.value = false
                _state.value = State.EMPTY
                _problem.value = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            synchronized(stateLock) {
                _deletionNeedsRetry.value = true
                _problem.value = "Couldn't remove all documents and their key. Try again."
            }
            throw VaultException(VaultError.UNAVAILABLE)
        } finally {
            synchronized(stateLock) { deleting = false }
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
