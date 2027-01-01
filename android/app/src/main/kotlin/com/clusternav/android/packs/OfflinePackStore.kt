package com.clusternav.android.packs

import android.content.Context
import android.os.StatFs
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.packs.FileDigest
import com.clusternav.core.packs.MapPackHeader
import com.clusternav.core.packs.PackCatalogue
import com.clusternav.core.packs.PackCatalogueProblem
import com.clusternav.core.packs.PackRegion
import com.clusternav.core.packs.TileArchive
import com.clusternav.core.routing.RouteProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed class PackStatus {
    data object Available : PackStatus()
    data class Downloading(val received: Long, val of: Long) : PackStatus()
    data class Stopped(val received: Long, val of: Long) : PackStatus()
    data object Checking : PackStatus()
    data object Installing : PackStatus()
    data class Installed(val updateAvailable: Boolean) : PackStatus()
    data class Failed(val message: String) : PackStatus()
}

data class InstalledMap(
    val region: String,
    val file: File,
    val minZoom: Int,
    val maxZoom: Int
)

data class RoutingTiles(
    val directory: File,
    val buildId: String,
    val probes: List<RouteProbe>,
    val largestTileBytes: Long
) {
    constructor(
        directory: File,
        buildId: String,
        probe: RouteProbe,
        largestTileBytes: Long
    ) : this(directory, buildId, listOf(probe), largestTileBytes)

    val probe: RouteProbe get() = probes.first()
}

enum class PackNetwork { OFFLINE, ONLINE, EXPENSIVE, CONSTRAINED }

interface RoutingPackSource {
    val routingTiles: RoutingTiles?
    fun routingCovers(place: Coordinate): Boolean
}

class OfflinePackStore(
    storageDir: File,
    val catalogueAddress: String?,
    private val transfers: PackTransfers = NoPackTransfers(),
    private val prefsGetter: () -> Boolean = { false },
    private val prefsSetter: (Boolean) -> Unit = {},
    private val fetchCatalogueBytes: ((String) -> ByteArray?) = Companion::fetchHttpBytes,
    private val freeBytesProvider: (File) -> Long? = Companion::freeSpaceBytes,
    private val networkProvider: () -> PackNetwork = { PackNetwork.ONLINE },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) : RoutingPackSource {

    enum class ListProblem { UNREACHABLE, UNREADABLE, NEWER_APP }
    private enum class BusyState { CHECKING, INSTALLING }

    val folder = PackFolder(storageDir)
    private val manifestFile = File(folder.root, "manifest.json")
    private val catalogueFile = File(folder.root, "catalog.json")
    private val jsonCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val worker = Executors.newSingleThreadExecutor()
    private val manifestWriter = Executors.newSingleThreadExecutor()
    private val manifestWriteGen = AtomicLong(0L)
    private val pendingPostCommit = mutableListOf<() -> Unit>()
    private val pendingResults = mutableListOf<(Boolean) -> Unit>()

    internal fun awaitPendingWrites() {
        val mLatch = java.util.concurrent.CountDownLatch(1)
        try {
            manifestWriter.execute { mLatch.countDown() }
            mLatch.await()
        } catch (_: Exception) {
        }
        val wLatch = java.util.concurrent.CountDownLatch(1)
        try {
            worker.execute { wLatch.countDown() }
            wLatch.await()
        } catch (_: Exception) {
        }
    }

    private val _manifest = MutableStateFlow(PackManifest())
    val manifest: StateFlow<PackManifest> = _manifest.asStateFlow()

    private val _catalogue = MutableStateFlow<PackCatalogue?>(null)
    val catalogue: StateFlow<PackCatalogue?> = _catalogue.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _listProblem = MutableStateFlow<ListProblem?>(null)
    val listProblem: StateFlow<ListProblem?> = _listProblem.asStateFlow()

    private val _isFetchingList = MutableStateFlow(false)
    val isFetchingList: StateFlow<Boolean> = _isFetchingList.asStateFlow()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val _usesMobileData = MutableStateFlow(prefsGetter())
    val usesMobileData: StateFlow<Boolean> = _usesMobileData.asStateFlow()

    var onMapPacksChange: (() -> Unit)? = null
    var onRoutingInstalled: (() -> Unit)? = null
    var isMapFileOpen: (File) -> Boolean = { false }
    var changeRoutingTiles: ((change: () -> Unit, done: () -> Unit) -> Unit) = { change, done ->
        worker.execute {
            change()
            scope.launch { done() }
        }
    }

    @Volatile
    private var routable = PackManifest()
    private val busy = mutableMapOf<String, BusyState>()
    private val progress = mutableMapOf<String, Long>()
    private val stopped = mutableSetOf<String>()
    private val userStopped = mutableSetOf<String>()
    private val failures = mutableMapOf<String, String>()
    private val underWay = mutableSetOf<String>()
    private val resumed = mutableSetOf<String>()
    private val finished = mutableMapOf<String, Long>()
    private val assembled = mutableMapOf<String, PackManifest.RoutingInfo>()
    private val routingJobs = ArrayDeque<() -> Unit>()
    private var isRoutingBusy = false
    private var isBlocked = false
    private var hasStarted = false

    val isOffered: Boolean
        get() = !catalogueAddress.isNullOrBlank() || _manifest.value.regions.isNotEmpty() || _problem.value != null

    val needsRemovingAll: Boolean get() = isBlocked

    val installed: List<PackManifest.Region>
        get() {
            val m = _manifest.value
            return m.regions.filter { region ->
                m.pending.none {
                    it.region == region.id &&
                        if (it.part == PackManifest.Part.MAP) region.map == null else region.routing == null
                }
            }.sortedBy { it.name }
        }

    val installedBytes: Long get() = _manifest.value.regions.sumOf { it.bytes }

    val freeBytes: Long? get() = freeBytesProvider(folder.root.parentFile ?: folder.root)

    val offered: List<Pair<String, List<PackRegion>>>
        get() {
            val mine = installed.mapTo(mutableSetOf()) { it.id }
            val grouped = _catalogue.value?.regions.orEmpty()
                .filter { it.id !in mine }
                .groupBy { it.group }
            return grouped.entries.sortedBy { it.key }.map { it.key to it.value.sortedBy { r -> r.name } }
        }

    val updates: List<PackRegion>
        get() {
            val mine = installed.mapTo(mutableSetOf()) { it.id }
            val active = _manifest.value.pending.mapTo(mutableSetOf()) { it.region }
            return _catalogue.value?.regions.orEmpty().filter {
                it.id in mine && it.id !in active && !it.needsNewerApp && missingParts(it.id).isNotEmpty()
            }
        }

    val updateBytes: Long
        get() = updates.sumOf { region ->
            missingParts(region.id).sumOf { part ->
                (if (part == PackManifest.Part.MAP) region.map?.bytes else region.routing?.bytes) ?: 0L
            }
        }

    init {
        readFromDisk()
        transfers.onProgress = { file, received, _ ->
            scope.launch { onTransferProgress(file, received) }
        }
        transfers.onFinished = { file, location ->
            scope.launch { onTransferFinished(file, location) }
        }
        transfers.onFailed = { file, failure ->
            scope.launch { onTransferFailed(file, failure) }
        }
        transfers.onReattached = { file ->
            scope.launch { onTransferReattached(file) }
        }
    }

    fun start() {
        if (hasStarted) return
        hasStarted = true
        if (!isBlocked) finishWhatWasInterrupted()
    }

    fun setUsesMobileData(enabled: Boolean) {
        if (_usesMobileData.value == enabled) return
        _usesMobileData.value = enabled
        prefsSetter(enabled)
        restartWhatHasNotBegun()
    }

    fun installedMap(covering: Coordinate): InstalledMap? {
        for (region in _manifest.value.regions) {
            if (!region.cells.contains(covering)) continue
            val map = region.map ?: continue
            val file = folder.map(map.file)
            if (file.exists()) {
                return InstalledMap(region.id, file, map.minZoom, map.maxZoom)
            }
        }
        return null
    }

    fun hasAnyMap(): Boolean = installed.any { it.map != null }

    override val routingTiles: RoutingTiles?
        get() {
            val build = routable.routing?.build ?: return null
            val routingRegions = routable.regions
                .filter { it.routing != null }
                .sortedBy { it.id }
            val probes = routingRegions.mapNotNull { region ->
                val p = region.routing?.probe ?: return@mapNotNull null
                val from = p.from.coordinate ?: return@mapNotNull null
                val to = p.to.coordinate ?: return@mapNotNull null
                RouteProbe(from, to)
            }
            if (probes.isEmpty()) return null
            val largest = routingRegions.mapNotNull { it.routing?.largestTile }.maxOrNull() ?: 0L
            return RoutingTiles(folder.tiles(build), build, probes, largest)
        }

    override fun routingCovers(place: Coordinate): Boolean =
        routable.regions.any { it.routing != null && it.cells.contains(place) }

    fun statusOf(regionId: String): PackStatus {
        failures[regionId]?.let { return PackStatus.Failed(it) }
        val parts = _manifest.value.pending.filter { it.region == regionId }
        if (parts.isNotEmpty()) {
            val total = parts.fold(finished[regionId] ?: 0L) { acc, p -> acc + p.bytes }
            if (parts.any { busy[it.file] == BusyState.INSTALLING }) return PackStatus.Installing
            if (parts.any { busy[it.file] == BusyState.CHECKING }) return PackStatus.Checking
            val left = parts.sumOf { p ->
                if (p.isVerified) 0L else p.bytes - minOf(progress[p.file] ?: p.received, p.bytes)
            }
            val received = (total - left).coerceAtLeast(0L)
            return if (regionId in stopped) PackStatus.Stopped(received, total) else PackStatus.Downloading(received, total)
        }
        return if (_manifest.value.regions.any { it.id == regionId }) {
            PackStatus.Installed(missingParts(regionId).isNotEmpty())
        } else {
            PackStatus.Available
        }
    }

    fun heldBackReason(regionId: String): String? {
        val allowed = _manifest.value.pending.firstOrNull { it.region == regionId && !it.isVerified }?.mobileData
            ?: _usesMobileData.value
        return heldBack(networkProvider(), allowed)
    }

    fun refreshCatalogue() {
        val address = catalogueAddress?.takeIf { it.isNotBlank() } ?: return
        if (_isFetchingList.value) return
        _isFetchingList.value = true
        worker.execute {
            val bytes = fetchCatalogueBytes(address)
            scope.launch {
                _isFetchingList.value = false
                if (bytes == null) {
                    _listProblem.value = ListProblem.UNREACHABLE
                    return@launch
                }
                val parsed = try {
                    PackCatalogue.read(bytes)
                } catch (_: PackCatalogueProblem.UnknownSchema) {
                    _listProblem.value = ListProblem.NEWER_APP
                    return@launch
                } catch (_: Exception) {
                    _listProblem.value = ListProblem.UNREADABLE
                    return@launch
                }
                _catalogue.value = parsed
                _listProblem.value = null
                val rawCatalogueBytes = bytes.copyOf()
                worker.execute {
                    try {
                        folder.make(folder.root)
                        SafeFileIO.writeBytesAtomic(catalogueFile, rawCatalogueBytes)
                    } catch (_: Exception) {
                    }
                }
                dropWhatIsNoLongerOffered(parsed)
                bump()
            }
        }
    }

    fun download(regionId: String): String? {
        if (isBlocked) return _problem.value
        val list = _catalogue.value
        val source = list?.regions?.firstOrNull { it.id == regionId }
        if (source?.needsNewerApp == true) return NEEDS_NEWER_APP
        failures.remove(regionId)
        userStopped.remove(regionId)
        stopped.remove(regionId)
        val existing = _manifest.value.pending.filter {
            it.region == regionId && !it.isVerified && busy[it.file] == null && it.file !in underWay
        }
        if (existing.isNotEmpty()) {
            existing.forEach { part ->
                updatePending(part.file) { it.copy(mobileData = _usesMobileData.value) }
            }
            val existingFiles = existing.mapTo(mutableSetOf()) { it.file }
            val saved = saveManifest(onResult = { ok ->
                if (!ok) return@saveManifest
                _manifest.value.pending.filter {
                    it.file in existingFiles && !it.isVerified && busy[it.file] == null && it.file !in underWay && it.region !in stopped
                }.forEach(::beginTransfer)
                bump()
            })
            if (!saved) {
                _problem.value = NOT_SAVED
                bump()
                return NOT_SAVED
            }
            bump()
        }
        if (source == null) {
            return if (existing.isEmpty()) GONE else null
        }
        val activeBuild = _manifest.value.routing?.build
            ?: _manifest.value.pending.firstOrNull { it.part == PackManifest.Part.ROUTING }?.routing?.build
        if (source.routing != null && activeBuild != null && list.routing?.build != activeBuild) {
            return UPDATE_FIRST
        }
        return queueParts(listOf(source to missingParts(regionId)))
    }

    fun updateAll(): String? {
        if (isBlocked) return _problem.value
        val eligible = updates.filterNot { it.needsNewerApp }
        eligible.forEach {
            userStopped.remove(it.id)
            stopped.remove(it.id)
        }
        return queueParts(eligible.map { it to missingParts(it.id) })
    }

    fun stop(regionId: String) {
        userStopped.add(regionId)
        stopped.add(regionId)
        for (part in _manifest.value.pending) {
            if (part.region != regionId || part.isVerified || busy[part.file] != null) continue
            underWay.remove(part.file)
            transfers.stop(part.file, folder) { received ->
                scope.launch {
                    if (findPending(part.file) == null || part.file in underWay) return@launch
                    updatePending(part.file) { it.copy(received = received) }
                    progress[part.file] = received
                    saveManifest()
                    bump()
                }
            }
        }
        bump()
    }

    fun remove(regionId: String) {
        if (isBlocked) return
        failures.remove(regionId)
        userStopped.add(regionId)
        stopped.add(regionId)
        val region = _manifest.value.regions.firstOrNull { it.id == regionId }
        val currentBuild = _manifest.value.routing?.build
        for (part in _manifest.value.pending.filter { it.region == regionId }) {
            val newBuild = part.routing?.build
            if (part.part == PackManifest.Part.ROUTING && newBuild != null && newBuild != currentBuild && part.file in assembled) {
                removeAssembled(regionId, newBuild)
            }
            cancelPart(part)
        }
        val remainingRegions = _manifest.value.regions.filterNot { it.id == regionId }
        val routingBuild = if (remainingRegions.any { it.routing != null }) _manifest.value.routing else null
        _manifest.value = _manifest.value.copy(regions = remainingRegions, routing = routingBuild)
        saveManifest(
            onCommitted = {
                region?.map?.let {
                    val file = folder.map(it.file)
                    if (!isMapFileOpen(file)) runCatching { PackFolder.delete(file) }
                }
            },
            onResult = { ok ->
                if (ok && region?.routing != null && currentBuild != null) {
                    removeRouting(regionId, currentBuild)
                }
            }
        )
        if (region?.map != null) {
            onMapPacksChange?.invoke()
        }
        changeBuildIfComplete()
        bump()
    }

    fun removeAll() {
        _manifest.value.pending.forEach(::cancelPart)
        val mapFiles = _manifest.value.regions.mapNotNull { it.map?.file }
        val openMaps = mapFiles.filter { isMapFileOpen(folder.map(it)) }.toSet()
        val clearGen = manifestWriteGen.incrementAndGet()
        val cancelledResults = synchronized(pendingPostCommit) {
            pendingPostCommit.clear()
            val copy = pendingResults.toList()
            pendingResults.clear()
            copy
        }
        if (cancelledResults.isNotEmpty()) {
            scope.launch { cancelledResults.forEach { it(false) } }
        }
        _manifest.value = PackManifest()
        isBlocked = false
        _problem.value = null
        failures.clear()
        stopped.clear()
        userStopped.clear()
        progress.clear()
        busy.clear()
        assembled.clear()
        finished.clear()
        manifestWriter.execute {
            val deleteOk = try {
                !SafeFileIO.existsAtomic(manifestFile) || SafeFileIO.deleteAtomic(manifestFile)
            } catch (_: Exception) {
                false
            }
            if (!deleteOk) {
                scope.launch {
                    if (manifestWriteGen.get() == clearGen) {
                        _problem.value = "Couldn't remove the offline maps."
                        bump()
                    }
                }
                return@execute
            }
            worker.execute {
                runCatching { PackFolder.delete(folder.downloads) }
                for (name in PackFolder.names(folder.maps)) {
                    if (name !in openMaps) runCatching { PackFolder.delete(folder.map(name)) }
                }
            }
            scope.launch {
                enqueueRoutingJob {
                    changeRouting(PackManifest(), { PackFolder.delete(folder.routing); true }) { endRoutingJob() }
                }
            }
        }
        onMapPacksChange?.invoke()
        bump()
    }

    private fun readFromDisk() {
        if (SafeFileIO.existsAtomic(manifestFile)) {
            val loaded = runCatching {
                val text = SafeFileIO.readTextAtomic(manifestFile) ?: return@runCatching null
                jsonCodec.decodeFromString(PackManifest.serializer(), text)
            }.getOrNull()
            if (loaded != null) {
                _manifest.value = loaded
                isBlocked = false
                _problem.value = null
            } else {
                isBlocked = true
                _problem.value = "Offline maps can't be read. Remove them to download again."
            }
        }
        routable = _manifest.value
        if (SafeFileIO.existsAtomic(catalogueFile)) {
            _catalogue.value = runCatching {
                val raw = SafeFileIO.readBytesAtomic(catalogueFile) ?: return@runCatching null
                PackCatalogue.read(raw)
            }.getOrNull()
        }
    }

    private fun saveManifest(
        onCommitted: (() -> Unit)? = null,
        onResult: ((Boolean) -> Unit)? = null
    ): Boolean {
        val encoded = try {
            jsonCodec.encodeToString(PackManifest.serializer(), _manifest.value)
        } catch (_: Exception) {
            return false
        }
        if (onCommitted != null || onResult != null) {
            synchronized(pendingPostCommit) {
                if (onCommitted != null) pendingPostCommit.add(onCommitted)
                if (onResult != null) pendingResults.add(onResult)
            }
        }
        val gen = manifestWriteGen.incrementAndGet()
        return try {
            manifestWriter.execute {
                if (gen < manifestWriteGen.get()) return@execute
                try {
                    folder.make(folder.root)
                    writeAtomic(manifestFile, encoded)
                    val (toRun, results) = synchronized(pendingPostCommit) {
                        val runCopy = pendingPostCommit.toList()
                        pendingPostCommit.clear()
                        val resCopy = pendingResults.toList()
                        pendingResults.clear()
                        runCopy to resCopy
                    }
                    toRun.forEach { task -> worker.execute { runCatching { task() } } }
                    scope.launch {
                        if (gen == manifestWriteGen.get() && _problem.value == NOT_SAVED) {
                            _problem.value = null
                            bump()
                        }
                        results.forEach { it(true) }
                    }
                } catch (_: Exception) {
                    val failedResults = synchronized(pendingPostCommit) {
                        val copy = pendingResults.toList()
                        pendingResults.clear()
                        copy
                    }
                    scope.launch {
                        if (gen == manifestWriteGen.get()) {
                            _problem.value = NOT_SAVED
                            bump()
                        }
                        failedResults.forEach { it(false) }
                    }
                }
            }
            true
        } catch (_: Exception) {
            synchronized(pendingPostCommit) {
                if (onCommitted != null) pendingPostCommit.remove(onCommitted)
                if (onResult != null) pendingResults.remove(onResult)
            }
            false
        }
    }

    private fun missingParts(regionId: String): List<PackManifest.Part> {
        val list = _catalogue.value ?: return emptyList()
        val source = list.regions.firstOrNull { it.id == regionId } ?: return emptyList()
        val mine = _manifest.value.regions.firstOrNull { it.id == regionId }
        val parts = mutableListOf<PackManifest.Part>()
        val map = source.map
        if (map != null && mine?.map?.file != map.file) parts.add(PackManifest.Part.MAP)
        val build = list.routing?.build
        if (source.routing != null && build != null &&
            (mine?.routing == null || _manifest.value.routing?.build != build) &&
            canChangeToBuild(build)
        ) {
            parts.add(PackManifest.Part.ROUTING)
        }
        return parts
    }

    private fun canChangeToBuild(build: String): Boolean {
        if (_manifest.value.routing?.build == build) return true
        val offered = _catalogue.value?.regions.orEmpty().filter { it.routing != null }.mapTo(mutableSetOf()) { it.id }
        return _manifest.value.regions.all { it.routing == null || it.id in offered }
    }

    private fun queueParts(wanted: List<Pair<PackRegion, List<PackManifest.Part>>>): String? {
        val list = _catalogue.value ?: return GONE
        val address = catalogueAddress ?: return GONE
        val toAdd = mutableListOf<PackManifest.Pending>()
        val existingFiles = _manifest.value.pending.mapTo(mutableSetOf()) { it.file }
        for ((source, parts) in wanted) {
            for (part in parts) {
                val fileName = (if (part == PackManifest.Part.MAP) source.map?.file else source.routing?.file) ?: continue
                if (fileName in existingFiles) continue
                toAdd.add(
                    PackManifest.Pending(
                        source = source,
                        part = part,
                        routing = list.routing,
                        address = list.addressOf(fileName, address),
                        mobileData = _usesMobileData.value
                    )
                )
            }
        }
        if (toAdd.isEmpty()) return null
        noRoomMessage(toAdd)?.let { return it }
        val before = _manifest.value
        val addedFiles = toAdd.mapTo(mutableSetOf()) { it.file }
        _manifest.value = before.copy(pending = before.pending + toAdd)
        val saved = saveManifest(onResult = { ok ->
            if (ok) {
                _manifest.value.pending.filter {
                    it.file in addedFiles && !it.isVerified && busy[it.file] == null && it.file !in underWay && it.region !in stopped
                }.forEach {
                    failures.remove(it.region)
                    beginTransfer(it)
                }
                bump()
            } else {
                val unstarted = _manifest.value.pending.filter { it.file in addedFiles && it.file !in underWay }
                if (unstarted.isNotEmpty()) {
                    val drop = unstarted.mapTo(mutableSetOf()) { it.file }
                    _manifest.value = _manifest.value.copy(pending = _manifest.value.pending.filterNot { it.file in drop })
                }
                _problem.value = NOT_SAVED
                bump()
            }
        })
        if (!saved) {
            _manifest.value = before
            return NOT_SAVED
        }
        bump()
        return null
    }

    private fun noRoomMessage(toAdd: List<PackManifest.Pending>): String? {
        val queued = _manifest.value.pending.filter { !it.isVerified }
        val neededQueued = queued.fold(0L) { acc, part ->
            val onDisk = if (part.part == PackManifest.Part.ROUTING && part.file in assembled) {
                0L
            } else {
                val partialLen = folder.partial(part.file).takeIf { it.exists() }?.length() ?: 0L
                val downloadLen = folder.download(part.file).takeIf { it.exists() }?.length() ?: 0L
                val remaining = (part.bytes - maxOf(partialLen, downloadLen)).coerceAtLeast(0L)
                remaining + if (part.part == PackManifest.Part.ROUTING) part.bytes else 0L
            }
            acc + onDisk
        }
        val neededNew = toAdd.fold(0L) { acc, part ->
            acc + part.bytes * (if (part.part == PackManifest.Part.ROUTING) 2L else 1L)
        }
        val needed = SPARE_BYTES + neededQueued + neededNew
        val free = freeBytes ?: return null
        if (free >= needed) return null
        return "Not enough free space. This needs ${formatBytes(needed)} and ${formatBytes(free)} is free."
    }

    private fun beginTransfer(part: PackManifest.Pending) {
        stopped.remove(part.region)
        failures.remove(part.region)
        underWay.add(part.file)
        updatePending(part.file) { it.copy(mobileData = _usesMobileData.value) }
        val partialLen = folder.partial(part.file).takeIf { it.exists() }?.length() ?: 0L
        if (partialLen > 0L) {
            resumed.add(part.file)
        } else {
            resumed.remove(part.file)
        }
        progress[part.file] = partialLen
        transfers.start(part.file, part.address, part.bytes, _usesMobileData.value, folder)
    }

    private fun restartWhatHasNotBegun() {
        for (part in _manifest.value.pending) {
            if (part.isVerified || busy[part.file] != null || part.region in stopped) continue
            if ((progress[part.file] ?: 0L) != 0L) continue
            underWay.remove(part.file)
            transfers.stop(part.file, folder) { _ ->
                scope.launch {
                    val refreshed = findPending(part.file) ?: return@launch
                    if (refreshed.file !in underWay && !refreshed.isVerified && busy[refreshed.file] == null && refreshed.region !in stopped) {
                        updatePending(refreshed.file) { it.copy(mobileData = _usesMobileData.value) }
                        saveManifest(onResult = { ok ->
                            if (!ok) return@saveManifest
                            val latest = findPending(refreshed.file) ?: return@saveManifest
                            if (latest.file !in underWay && !latest.isVerified && busy[latest.file] == null && latest.region !in stopped) {
                                beginTransfer(latest)
                                bump()
                            }
                        })
                    }
                }
            }
        }
    }

    private fun dropWhatIsNoLongerOffered(list: PackCatalogue) {
        val named = list.regions.flatMap { listOfNotNull(it.map?.file, it.routing?.file) }.toSet()
        val old = _manifest.value.pending.filter { it.file !in named }
        if (old.isEmpty()) return
        old.forEach(::cancelPart)
        val inUse = _manifest.value.routing?.build
        val orphanedBuilds = old.mapNotNull { if (it.part == PackManifest.Part.ROUTING) it.routing?.build else null }
            .filter { build -> build != inUse && _manifest.value.pending.none { it.part == PackManifest.Part.ROUTING && it.routing?.build == build } }
            .toSet()
        saveManifest(
            onCommitted = if (orphanedBuilds.isNotEmpty()) {
                {
                    orphanedBuilds.forEach { build -> runCatching { PackFolder.delete(folder.build(build)) } }
                }
            } else {
                null
            }
        )
    }

    private fun onTransferReattached(file: String) {
        val part = findPending(file) ?: return
        if (part.region in userStopped) {
            transfers.stop(part.file, folder) {}
            return
        }
        underWay.add(file)
        stopped.remove(part.region)
        bump()
    }

    private fun onTransferProgress(file: String, received: Long) {
        val part = findPending(file) ?: return
        if (file !in underWay || part.region in stopped || part.isVerified || busy[file] != null) return
        progress[file] = received
        bump()
    }

    private fun onTransferFinished(file: String, location: File) {
        val part = findPending(file)
        val dest = runCatching { folder.download(file) }.getOrNull()
        val sameAsLive = dest != null && runCatching {
            location.canonicalFile == dest.canonicalFile
        }.getOrDefault(location.absolutePath == dest.absolutePath)
        if (part == null || part.isVerified || busy[file] != null) {
            if (!sameAsLive && busy[file] == null) {
                PackFolder.delete(location)
            }
            return
        }
        underWay.remove(file)
        try {
            val target = dest ?: folder.download(file)
            if (!sameAsLive) {
                folder.move(location, target)
            }
        } catch (_: Exception) {
            failPart(part, NOT_SAVED)
            return
        }
        progress[file] = part.bytes
        checkPart(part)
    }

    private fun onTransferFailed(file: String, failure: PackTransferFailure) {
        val part = findPending(file) ?: return
        if (busy[file] != null || part.isVerified) return
        underWay.remove(file)
        when (failure) {
            PackTransferFailure.Connection -> {
                stopped.add(part.region)
                failures[part.region] = "The download stopped. Try again when you have a connection."
                bump()
            }
            PackTransferFailure.TimeLimit -> {
                stopped.add(part.region)
                failures[part.region] = "Android reached its background download time limit. Tap Resume to continue."
                bump()
            }
            PackTransferFailure.Gone -> failPart(part, GONE)
            PackTransferFailure.NoSpace -> failPart(part, NOT_SAVED)
            is PackTransferFailure.Refused -> {
                if (resumed.remove(file)) {
                    PackFolder.delete(folder.partial(file))
                    progress[file] = 0L
                    updatePending(file) { it.copy(mobileData = _usesMobileData.value) }
                    val saved = saveManifest(onResult = { ok ->
                        val latest = findPending(file) ?: return@saveManifest
                        if (ok) {
                            if (!latest.isVerified && busy[file] == null && latest.file !in underWay && latest.region !in stopped) {
                                beginTransfer(latest)
                                bump()
                            }
                        } else {
                            failPart(latest, NOT_SAVED)
                        }
                    })
                    if (!saved) {
                        failPart(part, NOT_SAVED)
                    }
                    bump()
                } else {
                    failPart(part, "The download failed. Try again.")
                }
            }
            PackTransferFailure.Other ->
                failPart(part, "The download failed. Try again.")
        }
    }

    private fun failPart(part: PackManifest.Pending, message: String) {
        cancelPart(part)
        failures[part.region] = message
        saveManifest()
        bump()
    }

    private fun cancelPart(part: PackManifest.Pending) {
        val wasRunning = underWay.remove(part.file)
        _manifest.value = _manifest.value.copy(pending = _manifest.value.pending.filterNot { it.file == part.file })
        progress.remove(part.file)
        resumed.remove(part.file)
        busy.remove(part.file)
        assembled.remove(part.file)
        if (_manifest.value.pending.none { it.region == part.region }) {
            stopped.remove(part.region)
            finished.remove(part.region)
        }
        val partialFile = runCatching { folder.partial(part.file) }.getOrNull()
        val downloadFile = runCatching { folder.download(part.file) }.getOrNull()
        val deleteFiles = {
            worker.execute {
                partialFile?.let { runCatching { PackFolder.delete(it) } }
                downloadFile?.let { runCatching { PackFolder.delete(it) } }
            }
        }
        if (wasRunning) {
            transfers.stop(part.file, folder) { deleteFiles() }
        } else {
            deleteFiles()
        }
    }

    private fun checkPart(part: PackManifest.Pending) {
        busy[part.file] = BusyState.CHECKING
        bump()
        worker.execute {
            val flaw = checkFlaw(part, folder.download(part.file))
            scope.launch {
                if (findPending(part.file) == null) {
                    PackFolder.delete(folder.download(part.file))
                    bump()
                    return@launch
                }
                busy.remove(part.file)
                if (flaw != null) {
                    failPart(part, flaw)
                    return@launch
                }
                updatePending(part.file) { it.copy(isVerified = true) }
                saveManifest()
                installPart(findPending(part.file) ?: part.copy(isVerified = true))
            }
        }
    }

    private fun installPart(part: PackManifest.Pending) {
        busy[part.file] = BusyState.INSTALLING
        bump()
        if (part.part == PackManifest.Part.ROUTING) {
            enqueueRoutingJob { unpackRouting(part) }
            return
        }
        worker.execute {
            val moved = try {
                folder.move(folder.download(part.file), folder.map(part.file))
                true
            } catch (_: Exception) {
                false
            }
            scope.launch {
                if (findPending(part.file) == null) {
                    PackFolder.delete(folder.map(part.file))
                    bump()
                    return@launch
                }
                if (moved) adoptMap(part) else failPart(part, NOT_SAVED)
            }
        }
    }

    private fun adoptMap(part: PackManifest.Pending) {
        val map = part.source.map ?: return
        val old = _manifest.value.regions.firstOrNull { it.id == part.region }?.map?.file
        val updated = _manifest.value.updating(part.source) {
            it.copy(map = PackManifest.MapInfo(map.file, map.build, map.bytes, map.minZoom, map.maxZoom))
        }
        _manifest.value = updated
        markDone(
            part = part,
            onCommitted = if (old != null && old != map.file) {
                {
                    val file = folder.map(old)
                    if (!isMapFileOpen(file)) runCatching { PackFolder.delete(file) }
                }
            } else {
                null
            }
        )
        onMapPacksChange?.invoke()
    }

    private fun markDone(
        part: PackManifest.Pending,
        onCommitted: (() -> Unit)? = null
    ): Boolean {
        val pendingAfter = _manifest.value.pending.filterNot { it.file == part.file }
        _manifest.value = _manifest.value.copy(pending = pendingAfter)
        progress.remove(part.file)
        resumed.remove(part.file)
        busy.remove(part.file)
        assembled.remove(part.file)
        val isLast = pendingAfter.none { it.region == part.region }
        if (isLast) finished.remove(part.region) else finished[part.region] = (finished[part.region] ?: 0L) + part.bytes
        val saved = saveManifest(onCommitted = onCommitted)
        if (!saved) failures[part.region] = NOT_SAVED
        bump()
        return saved
    }

    private fun deleteMap(name: String) {
        val file = folder.map(name)
        if (!isMapFileOpen(file)) {
            worker.execute { PackFolder.delete(file) }
        }
    }

    private fun enqueueRoutingJob(job: () -> Unit) {
        routingJobs.addLast(job)
        nextRoutingJob()
    }

    private fun nextRoutingJob() {
        if (isRoutingBusy || routingJobs.isEmpty()) return
        isRoutingBusy = true
        routingJobs.removeFirst()()
    }

    private fun endRoutingJob() {
        isRoutingBusy = false
        nextRoutingJob()
    }

    private fun unpackRouting(part: PackManifest.Pending) {
        val build = part.routing?.build
        if (findPending(part.file) == null || build == null) {
            endRoutingJob()
            return
        }
        worker.execute {
            val staged = folder.staging(part.region, build)
            PackFolder.delete(staged)
            val result = try {
                folder.make(staged)
                Result.success(TileArchive.unpack(folder.download(part.file), staged))
            } catch (e: Throwable) {
                Result.failure(e)
            }
            scope.launch { onRoutingUnpacked(part, build, result) }
        }
    }

    private fun onRoutingUnpacked(
        part: PackManifest.Pending,
        build: String,
        result: Result<List<TileArchive.Tile>>
    ) {
        val routing = part.source.routing
        val routingBuild = part.routing
        if (findPending(part.file) == null || routing == null || routingBuild == null) {
            worker.execute { PackFolder.delete(folder.staging(part.region, build)) }
            endRoutingJob()
            return
        }
        val tiles = result.getOrNull()
        if (tiles == null || tiles.size != routing.tiles) {
            worker.execute { PackFolder.delete(folder.staging(part.region, build)) }
            val err = result.exceptionOrNull()
            failPart(part, if (err is TileArchive.Problem.Storage) NOT_SAVED else NOT_UNPACKED)
            endRoutingJob()
            return
        }
        val installedInfo = PackManifest.RoutingInfo(
            bytes = routing.bytes,
            tiles = tiles.size,
            largestTile = tiles.maxOfOrNull { it.bytes } ?: 0L,
            probe = routing.probe
        )
        val moveOk = AtomicBoolean(false)
        val moveTiles: () -> Boolean = {
            val ok = try {
                folder.install(tiles, part.region, build)
                true
            } catch (_: Exception) {
                false
            }
            moveOk.set(ok)
            ok
        }
        val activeRouting = _manifest.value.routing
        if (activeRouting != null && activeRouting.build != build) {
            worker.execute {
                moveTiles()
                scope.launch {
                    if (findPending(part.file) == null) {
                        removeAssembled(part.region, build)
                    } else if (moveOk.get() && folder.list(part.region, build).exists()) {
                        assembled[part.file] = installedInfo
                        busy.remove(part.file)
                        changeBuildIfComplete()
                    } else {
                        failPart(part, NOT_SAVED)
                    }
                    bump()
                    endRoutingJob()
                }
            }
            return
        }
        val target = _manifest.value.copy(routing = routingBuild).updating(part.source) {
            it.copy(routing = installedInfo)
        }
        changeRouting(target, moveTiles) {
            if (moveOk.get() && folder.list(part.region, build).exists() && findPending(part.file) != null) {
                val updated = _manifest.value.copy(routing = routingBuild).updating(part.source) {
                    it.copy(routing = installedInfo)
                }
                _manifest.value = updated
                routable = updated
                markDone(part, onCommitted = { runCatching { PackFolder.delete(folder.download(part.file)) } })
                onRoutingInstalled?.invoke()
            } else {
                routable = _manifest.value
                changeRoutingTiles({}, {})
                if (findPending(part.file) != null) {
                    failPart(part, NOT_SAVED)
                } else {
                    removeRouting(part.region, build)
                }
            }
            bump()
            endRoutingJob()
        }
    }

    private fun changeRouting(target: PackManifest, change: () -> Boolean, done: () -> Unit) {
        changeRoutingTiles({
            val ok = runCatching { change() }.getOrDefault(false)
            if (ok) routable = target
        }, done)
    }

    private fun changeBuildIfComplete() {
        val old = _manifest.value.routing ?: return
        val ready = _manifest.value.pending.filter {
            it.part == PackManifest.Part.ROUTING && it.routing?.build != old.build && it.file in assembled
        }
        val needed = _manifest.value.regions.filter { it.routing != null }.mapTo(mutableSetOf()) { it.id }
        val newBuild = ready.firstOrNull()?.routing ?: return
        val readyForBuild = ready.filter { it.routing == newBuild }
        val readyRegionIds = readyForBuild.mapTo(mutableSetOf()) { it.region }
        if (!readyRegionIds.containsAll(needed)) return

        enqueueRoutingJob {
            val currentOld = _manifest.value.routing
            val currentReady = _manifest.value.pending.filter {
                it.part == PackManifest.Part.ROUTING && it.routing == newBuild && it.file in assembled
            }
            val currentNeeded = _manifest.value.regions.filter { it.routing != null }.mapTo(mutableSetOf()) { it.id }
            if (currentOld == null || currentOld == newBuild ||
                !currentReady.mapTo(mutableSetOf()) { it.region }.containsAll(currentNeeded)
            ) {
                endRoutingJob()
                return@enqueueRoutingJob
            }
            val before = _manifest.value
            var updated = before.copy(routing = newBuild)
            for (part in currentReady) {
                val info = assembled[part.file] ?: continue
                updated = updated.updating(part.source) { it.copy(routing = info) }
            }
            val readyFiles = currentReady.mapTo(mutableSetOf()) { it.file }
            updated = updated.copy(pending = updated.pending.filterNot { it.file in readyFiles })
            _manifest.value = updated
            val archives = currentReady.map { folder.download(it.file) }
            val submitted = saveManifest(
                onResult = { ok ->
                    if (ok) {
                        changeRouting(updated, {
                            runCatching { PackFolder.delete(folder.build(currentOld.build)) }
                            archives.forEach { runCatching { PackFolder.delete(it) } }
                            true
                        }) {
                            onRoutingInstalled?.invoke()
                            bump()
                            endRoutingJob()
                        }
                    } else {
                        if (_manifest.value == updated) {
                            _manifest.value = before
                            currentReady.forEach { failures[it.region] = NOT_SAVED }
                        }
                        bump()
                        endRoutingJob()
                    }
                }
            )
            if (!submitted) {
                _manifest.value = before
                currentReady.forEach { failures[it.region] = NOT_SAVED }
                bump()
                endRoutingJob()
                return@enqueueRoutingJob
            }
            for (part in currentReady) {
                progress.remove(part.file)
                busy.remove(part.file)
                assembled.remove(part.file)
            }
            bump()
        }
    }

    private fun removeAssembled(regionId: String, buildId: String) {
        enqueueRoutingJob {
            worker.execute {
                folder.remove(regionId, buildId)
                scope.launch { endRoutingJob() }
            }
        }
    }

    private fun removeRouting(regionId: String, buildId: String) {
        enqueueRoutingJob {
            val before = routable
            changeRouting(_manifest.value, {
                folder.remove(regionId, buildId)
                !folder.list(regionId, buildId).exists()
            }) {
                if (folder.list(regionId, buildId).exists()) {
                    routable = before
                    changeRoutingTiles({}, {})
                }
                endRoutingJob()
            }
        }
    }

    private fun finishWhatWasInterrupted() {
        if (!folder.root.exists()) return
        val snapshot = _manifest.value
        worker.execute {
            sweep(folder, snapshot)
            val leftOver = snapshot.routing?.build?.let { build ->
                val inUse = snapshot.regions.filter { it.routing != null }.mapTo(mutableSetOf()) { it.id } +
                    snapshot.pending.filter { it.part == PackManifest.Part.ROUTING }.map { it.region }
                PackFolder.names(folder.build(build))
                    .filter { it.endsWith(".list") }
                    .map { it.removeSuffix(".list") }
                    .filter { it !in inUse }
            }.orEmpty()
            val pendingStates = snapshot.pending.associate { part ->
                val state = when {
                    part.part == PackManifest.Part.ROUTING && part.routing?.build != null &&
                        folder.readList(part.region, part.routing.build) != null -> "listed"
                    part.part == PackManifest.Part.MAP && part.isVerified &&
                        folder.map(part.file).length() == part.bytes -> "map"
                    folder.download(part.file).exists() -> "download"
                    else -> "missing"
                }
                part.file to state
            }
            scope.launch {
                val runningFiles = transfers.running().toSet()
                for (part in snapshot.pending) {
                    when (pendingStates[part.file]) {
                        "listed" -> {
                            val routing = part.source.routing ?: continue
                            val build = part.routing ?: continue
                            val listed = folder.readList(part.region, build.build) ?: continue
                            val info = PackManifest.RoutingInfo(routing.bytes, listed.tiles.size, listed.largest, routing.probe)
                            if (_manifest.value.routing == null || _manifest.value.routing?.build == build.build) {
                                enqueueRoutingJob {
                                    if (findPending(part.file) == null) {
                                        endRoutingJob()
                                        return@enqueueRoutingJob
                                    }
                                    val target = _manifest.value.copy(routing = build).updating(part.source) {
                                        it.copy(routing = info)
                                    }
                                    changeRouting(target, { true }) {
                                        if (findPending(part.file) != null) {
                                            val updated = _manifest.value.copy(routing = build).updating(part.source) {
                                                it.copy(routing = info)
                                            }
                                            _manifest.value = updated
                                            routable = updated
                                            markDone(part)
                                            onRoutingInstalled?.invoke()
                                            bump()
                                        }
                                        endRoutingJob()
                                    }
                                }
                            } else {
                                assembled[part.file] = info
                            }
                        }
                        "map" -> adoptMap(part)
                        "download" -> if (part.isVerified) installPart(part) else checkPart(part)
                        else -> {
                            updatePending(part.file) { it.copy(isVerified = false) }
                            if (part.file in runningFiles) {
                                underWay.add(part.file)
                            } else if (part.file !in underWay) {
                                stopped.add(part.region)
                            }
                        }
                    }
                }
                val missingPending = snapshot.pending.filter { pendingStates[it.file] == "missing" }
                if (missingPending.isNotEmpty()) {
                    transfers.reattach(missingPending, folder)
                }
                changeBuildIfComplete()
                snapshot.routing?.build?.let { b -> leftOver.forEach { removeRouting(it, b) } }
                bump()
            }
        }
    }

    private fun findPending(file: String): PackManifest.Pending? =
        _manifest.value.pending.firstOrNull { it.file == file }

    private fun updatePending(file: String, transform: (PackManifest.Pending) -> PackManifest.Pending) {
        val m = _manifest.value
        val updated = m.pending.map { if (it.file == file) transform(it) else it }
        _manifest.value = m.copy(pending = updated)
    }

    private fun bump() {
        _revision.value += 1
    }

    companion object {
        const val SPARE_BYTES = 200_000_000L
        const val UPDATE_FIRST = "Update the regions you have first. Routes only work across regions from the same build."
        const val NOT_SAVED = "Couldn't save the download on this phone."
        private const val NEEDS_NEWER_APP = "Update ClusterNav to download this map."
        private const val DAMAGED = "The download was damaged and has been deleted. Try again."
        private const val NO_MAP = "This isn't a map ClusterNav can read. It has been deleted."
        private const val NOT_UNPACKED = "The routes for this region couldn't be unpacked. Try again."
        private const val GONE = "This file is no longer on the server. Open the list again."

        fun heldBack(network: PackNetwork, mobileData: Boolean): String? = when (network) {
            PackNetwork.ONLINE -> null
            PackNetwork.OFFLINE -> "Waiting for a connection"
            PackNetwork.CONSTRAINED -> "Waiting. Data Saver is on."
            PackNetwork.EXPENSIVE -> if (mobileData) null else "Waiting for Wi-Fi"
        }

        fun checkFlaw(part: PackManifest.Pending, file: File): String? {
            if (!file.exists() || file.length() != part.bytes) return DAMAGED
            val digest = runCatching { FileDigest.sha256(file) }.getOrNull() ?: return DAMAGED
            if (digest != part.sha256) return DAMAGED
            if (part.part != PackManifest.Part.MAP) return null
            val map = part.source.map ?: return null
            val headerBytes = ByteArray(MapPackHeader.LENGTH)
            val read = runCatching {
                FileInputStream(file).use { it.read(headerBytes) }
            }.getOrNull() ?: return NO_MAP
            if (read < MapPackHeader.LENGTH) return NO_MAP
            val header = MapPackHeader.parse(headerBytes) ?: return NO_MAP
            if (header.minZoom != map.minZoom || header.maxZoom != map.maxZoom || header.dataEnd > part.bytes) {
                return NO_MAP
            }
            return null
        }

        private fun sweep(folder: PackFolder, manifest: PackManifest) {
            val activeDownloads = manifest.pending.flatMapTo(mutableSetOf()) { listOf(it.file, "${it.file}.part") }
            for (name in PackFolder.names(folder.downloads)) {
                if (name !in activeDownloads) runCatching { PackFolder.delete(folder.download(name)) }
            }
            val activeMaps = (manifest.regions.mapNotNull { it.map?.file } + manifest.pending.map { it.file }).toSet()
            for (name in PackFolder.names(folder.maps)) {
                if (name !in activeMaps) runCatching { PackFolder.delete(folder.map(name)) }
            }
            val activeBuilds = buildSet {
                manifest.routing?.build?.let(::add)
                manifest.pending.forEach { if (it.part == PackManifest.Part.ROUTING) it.routing?.build?.let(::add) }
            }
            for (build in PackFolder.names(folder.routing)) {
                if (build !in activeBuilds) {
                    runCatching { PackFolder.delete(folder.build(build)) }
                } else {
                    runCatching { PackFolder.delete(File(folder.build(build), "staging")) }
                }
            }
        }

        private const val MAX_CATALOGUE_BYTES = 2_000_000

        private val defaultCatalogueClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }

        fun fetchHttpBytes(url: String): ByteArray? = fetchHttpBytes(url, defaultCatalogueClient)

        fun fetchHttpBytes(url: String, client: OkHttpClient): ByteArray? {
            val parsedUrl = url.toHttpUrlOrNull() ?: return null
            if (!parsedUrl.isHttps) return null
            return try {
                val req = Request.Builder().url(parsedUrl).header("Cache-Control", "no-cache").build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code != 200) return null
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    resp.body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            if (read == 0) continue
                            total += read
                            if (total > MAX_CATALOGUE_BYTES) return null
                            out.write(buf, 0, read)
                        }
                    }
                    out.toByteArray()
                }
            } catch (_: Exception) {
                null
            }
        }

        fun freeSpaceBytes(dir: File): Long? = try {
            val target = if (dir.exists()) dir else dir.parentFile ?: dir
            StatFs(target.absolutePath).availableBytes
        } catch (_: Exception) {
            null
        }

        fun formatBytes(bytes: Long): String = when {
            bytes <= 0L -> "0 MB"
            bytes >= 1_000_000_000L -> String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
            bytes >= 1_000_000L -> String.format(Locale.ROOT, "%.0f MB", bytes / 1_000_000.0)
            else -> String.format(Locale.ROOT, "%.0f KB", maxOf(bytes / 1_000.0, 1.0))
        }

        private fun writeAtomic(target: File, text: String) {
            SafeFileIO.writeTextAtomic(target, text)
        }
    }
}
