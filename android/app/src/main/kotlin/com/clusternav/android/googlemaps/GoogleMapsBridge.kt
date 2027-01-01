package com.clusternav.android.googlemaps

import android.content.Context
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.diagnostics.NotificationCaptureBuffer
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.googlemaps.GoogleMapsClearCause
import com.clusternav.core.googlemaps.GoogleMapsFreshnessGuard
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.googlemaps.TurnIconGlyph
import com.clusternav.core.googlemaps.TurnIconLabel
import com.clusternav.core.googlemaps.TurnIconMatcher
import com.clusternav.core.googlemaps.TurnIconTemplate
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.LocationAdmission
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.navigation.NavigationSource
import com.clusternav.core.navigation.NavigationSourceState
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.milliseconds

sealed class ImportLabelsResult {
    data class Success(val added: Int, val updated: Int, val total: Int) : ImportLabelsResult()
    data class Failure(val reason: String) : ImportLabelsResult()
}

@Serializable
data class CapturedTurnIcon(
    val hash: String,
    val bitsHex: String,
    val pngPath: String,
    val sampleTitle: String? = null,
    val sampleText: String? = null,
    val sampleSubText: String? = null,
    val seenCount: Int = 1,
    val lastSeenMs: Long = 0L,
    val label: TurnIconLabel? = null
)

class GoogleMapsBridge(
    private val context: Context,
    private val clock: RideClock,
    private val coordinator: SessionCoordinator,
    private val drivingSideProvider: () -> DrivingSide,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val activeNotificationsProvider: () -> List<ExtractedNotification>? = {
        ClusterNotificationListener.activeNotificationsProvider?.invoke()
    },
    private val accessCheckProvider: () -> Boolean = {
        NotificationAccessHelper.isGranted(context)
    },
    private val locationSource: AndroidLocationSource? = null,
    private val pollIntervalMs: Long = 2_000L
) : NavigationSource {
    override val mode: NavigationMode = NavigationMode.GOOGLE_MAPS

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(
        NavigationSourceState(mode = NavigationMode.GOOGLE_MAPS, statusDetail = "Waiting for Google Maps")
    )
    override val state: StateFlow<NavigationSourceState> = _state.asStateFlow()

    private val _captureEnabled = MutableStateFlow(false)
    val captureEnabled: StateFlow<Boolean> = _captureEnabled.asStateFlow()

    private val _captureCount = MutableStateFlow(0)
    val captureCount: StateFlow<Int> = _captureCount.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    var isOtherModeActive: () -> Boolean = { false }
    var onDiagnosticsEvent: ((DiagnosticsLog.Event) -> Unit)? = null

    private val captureLock = Any()
    @Volatile
    private var captureGeneration = 0L
    private val captureBuffer = NotificationCaptureBuffer(capacity = 200)
    private val captureDir = File(context.noBackupFilesDir, "google-maps-capture")
    private val captureIconsDir = File(captureDir, "icons")
    private val captureFile = File(captureDir, "capture.jsonl")
    private val captureIndexFile = File(captureDir, "icons-index.json")
    private val labelsFile = File(context.noBackupFilesDir, "google-maps-icon-labels.json")
    private val captureShareDir = File(context.cacheDir, "shares")
    private val captureShareZip = File(captureShareDir, "google-maps-capture.zip")
    private val captureShareTmp = File(captureShareDir, "google-maps-capture.zip.tmp")

    @Volatile
    private var persistedCaptureCount: Int = loadPersistedCaptureCount()

    init {
        _captureCount.value = persistedCaptureCount
    }

    private var userTemplates: MutableList<TurnIconTemplate> = loadUserTemplates().toMutableList()
    @Volatile
    private var iconMatcher: TurnIconMatcher = TurnIconMatcher.withUserTemplates(userTemplates)
    private val iconsMap = LinkedHashMap<String, CapturedTurnIcon>().apply {
        loadCapturedIcons().forEach { put(it.hash, applyLabel(it)) }
    }

    private val _capturedIcons = MutableStateFlow(iconsMap.values.sortedByDescending { it.lastSeenMs })
    val capturedIcons: StateFlow<List<CapturedTurnIcon>> = _capturedIcons.asStateFlow()

    private val _knownTurnCount = MutableStateFlow(userTemplates.size)
    val knownTurnCount: StateFlow<Int> = _knownTurnCount.asStateFlow()

    private val freshnessGuard = GoogleMapsFreshnessGuard()
    private var pollJob: Job? = null
    private var captureFlushJob: Job? = null
    @Volatile
    private var captureDirty = false
    private var active = false
    private var session: SessionId? = null
    private var generation = RouteGeneration(0)
    private var activeNavNotificationKey: String? = null
    private var lastRawNotification: RawNavigationNotification? = null
    private var lastClearCause: GoogleMapsClearCause? = null
    private var listenerInterrupted = false

    override fun start() {
        if (active) return
        if (isOtherModeActive()) {
            _state.value = NavigationSourceState(
                mode = NavigationMode.GOOGLE_MAPS,
                state = NavigationState.Stopped,
                statusDetail = "End the active ClusterNav ride first"
            )
            return
        }
        active = true
        lastClearCause = null
        _isRunning.value = true
        coordinator.phoneStatus = coordinator.phoneStatus.copy(rawOverrides = emptyMap())
        val newSession = SessionId()
        session = newSession
        generation = RouteGeneration(0)
        coordinator.beginSession(newSession)
        locationSource?.acquire(LocationOwner.GOOGLE_MAPS)
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = NavigationState.Idle,
            statusDetail = "Waiting for Google Maps navigation"
        )
        pollActiveOnce()
        pollJob?.cancel()
        pollJob = scope.launch {
            while (active) {
                delay(pollIntervalMs)
                pollActiveOnce()
            }
        }
    }

    override fun stop() {
        setCaptureEnabled(false)
        if (!active) return
        active = false
        _isRunning.value = false
        pollJob?.cancel()
        pollJob = null
        locationSource?.release(LocationOwner.GOOGLE_MAPS)
        lastRawNotification = null
        lastClearCause = null
        val ownedSession = session
        session = null
        if (ownedSession != null && coordinator.session == ownedSession) {
            coordinator.endSession()
        }
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = NavigationState.Stopped,
            statusDetail = "Google Maps mode stopped"
        )
    }

    fun pollActiveOnce() {
        if (!active) return
        if (!accessCheckProvider() || listenerInterrupted) {
            if (lastClearCause != GoogleMapsClearCause.LISTENER_DISCONNECTED) {
                clearDashboard(GoogleMapsClearCause.LISTENER_DISCONNECTED)
            }
            return
        }
        val activeItems = activeNotificationsProvider() ?: run {
            if (lastClearCause != GoogleMapsClearCause.LISTENER_DISCONNECTED) {
                clearDashboard(GoogleMapsClearCause.LISTENER_DISCONNECTED)
            }
            return
        }
        var turnMatch: Pair<ExtractedNotification, GoogleMapsParseResult.Turn>? = null
        var firstClear: Pair<ExtractedNotification, GoogleMapsParseResult.Clear>? = null
        for (item in activeItems) {
            val parsed = GoogleMapsNotificationParser.parse(
                notification = item.raw,
                drivingSide = drivingSideProvider(),
                timeZone = TimeZone.getDefault(),
                iconMatcher = iconMatcher
            )
            when (parsed) {
                is GoogleMapsParseResult.Turn -> {
                    turnMatch = item to parsed
                    break
                }
                is GoogleMapsParseResult.Clear -> {
                    if (firstClear == null) firstClear = item to parsed
                }
                GoogleMapsParseResult.Ignored -> Unit
            }
        }
        if (turnMatch != null) {
            val (item, turnResult) = turnMatch
            lastRawNotification = item.raw
            activeNavNotificationKey = item.raw.notificationKey
            publishTurn(item.raw.notificationKey, item.raw.postedAtWallMs, turnResult)
            return
        }
        if (firstClear != null) {
            // Preserve freshnessGuard on transient Clear so stale turns cannot revive later.
            val (item, clearResult) = firstClear
            lastRawNotification = item.raw
            if (lastClearCause != clearResult.cause) {
                clearDashboard(clearResult.cause)
            }
            return
        }
        if (lastRawNotification != null || freshnessGuard.hasActiveTurn || activeNavNotificationKey != null) {
            freshnessGuard.markRemoved()
            activeNavNotificationKey = null
            lastRawNotification = null
            clearDashboard(GoogleMapsClearCause.REMOVED)
        }
    }

    fun setCaptureEnabled(enabled: Boolean) {
        captureBuffer.enabled = enabled
        _captureEnabled.value = enabled
        if (!enabled) {
            _captureCount.value = effectiveCaptureCount()
        }
    }

    private fun effectiveCaptureCount(): Int =
        captureBuffer.snapshot().size.takeIf { it > 0 } ?: persistedCaptureCount

    fun assignIconLabel(hash: String, label: TurnIconLabel) {
        synchronized(captureLock) {
            val existingIcon = iconsMap[hash]
            val bitsHex = existingIcon?.bitsHex
                ?: userTemplates.firstOrNull { it.hash == hash }?.bitsHex
                ?: return
            userTemplates.removeAll { it.hash == hash }
            userTemplates.add(
                TurnIconTemplate(
                    hash = hash,
                    bitsHex = bitsHex,
                    label = label,
                    createdAtMs = clock.wallNowMs
                )
            )
            persistUserTemplates()
            iconMatcher = TurnIconMatcher.withUserTemplates(userTemplates.toList())
            _knownTurnCount.value = userTemplates.size
            if (existingIcon != null) {
                iconsMap[hash] = existingIcon.copy(label = label)
                persistCapturedIcons()
                _capturedIcons.value = iconsMap.values.sortedByDescending { it.lastSeenMs }
            }
        }
        scope.launch {
            lastRawNotification?.let { raw ->
                if (active) {
                    evaluateAndPublish(raw)
                }
            }
        }
    }

    fun removeIconLabel(hash: String) {
        val changed = synchronized(captureLock) {
            val removed = userTemplates.removeAll { it.hash == hash }
            if (!removed) return@synchronized false
            persistUserTemplates()
            iconMatcher = TurnIconMatcher.withUserTemplates(userTemplates.toList())
            _knownTurnCount.value = userTemplates.size
            iconsMap[hash]?.let {
                iconsMap[hash] = it.copy(label = null)
                persistCapturedIcons()
                _capturedIcons.value = iconsMap.values.sortedByDescending { item -> item.lastSeenMs }
            }
            true
        }
        if (!changed) return
        scope.launch {
            lastRawNotification?.let { raw ->
                if (active) {
                    evaluateAndPublish(raw)
                }
            }
        }
    }

    fun currentCaptureGeneration(): Long = synchronized(captureLock) { captureGeneration }

    fun importIconLabels(bytes: ByteArray, expectedGeneration: Long? = null): ImportLabelsResult {
        val startGen = synchronized(captureLock) { captureGeneration }
        val reqGen = expectedGeneration ?: startGen
        if (startGen != reqGen) {
            return ImportLabelsResult.Failure("Capture was cleared before the import finished.")
        }
        if (bytes.isEmpty()) return ImportLabelsResult.Failure("That file is empty.")
        if (bytes.size > MAX_IMPORT_BYTES) {
            return ImportLabelsResult.Failure("That file is too large to import.")
        }
        val jsonBytes = if (bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        ) {
            extractLabelsJsonFromZip(bytes)
                ?: return ImportLabelsResult.Failure("That zip doesn't contain a valid icon-labels.json file.")
        } else {
            bytes
        }
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(TurnIconTemplate.serializer()), jsonBytes.toString(Charsets.UTF_8))
        }.getOrNull() ?: return ImportLabelsResult.Failure("That file couldn't be read as turn names.")

        val valid = parsed.filter { entry ->
            val glyph = TurnIconGlyph.fromHexBits(entry.bitsHex) ?: return@filter false
            if (glyph.hash != entry.hash) return@filter false
            val exit = entry.label.roundaboutExit
            if (exit != null) {
                val isRoundabout = entry.label.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE ||
                    entry.label.maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
                if (!isRoundabout || exit !in 1..8) return@filter false
            }
            true
        }
        if (valid.isEmpty()) {
            return ImportLabelsResult.Failure("No valid turn names were found in that file.")
        }
        var added = 0
        var updated = 0
        val total = synchronized(captureLock) {
            if (captureGeneration != reqGen) {
                return ImportLabelsResult.Failure("Capture was cleared before the import finished.")
            }
            for (entry in valid) {
                val idx = userTemplates.indexOfFirst { it.hash == entry.hash }
                if (idx >= 0) {
                    userTemplates[idx] = entry
                    updated++
                } else {
                    userTemplates.add(entry)
                    added++
                }
            }
            persistUserTemplates()
            iconMatcher = TurnIconMatcher.withUserTemplates(userTemplates.toList())
            _knownTurnCount.value = userTemplates.size
            var touchedIcons = false
            for (entry in valid) {
                iconsMap[entry.hash]?.let { existing ->
                    iconsMap[entry.hash] = existing.copy(label = entry.label)
                    touchedIcons = true
                }
            }
            if (touchedIcons) {
                persistCapturedIcons()
                _capturedIcons.value = iconsMap.values.sortedByDescending { it.lastSeenMs }
            }
            userTemplates.size
        }
        scope.launch {
            lastRawNotification?.let { raw ->
                if (active) {
                    evaluateAndPublish(raw)
                }
            }
        }
        return ImportLabelsResult.Success(added = added, updated = updated, total = total)
    }

    private fun extractLabelsJsonFromZip(zipBytes: ByteArray): ByteArray? = runCatching {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.substringAfterLast('/')
                if (!entry.isDirectory && name == "icon-labels.json") {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = zis.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_IMPORT_BYTES) return null
                        out.write(buf, 0, read)
                    }
                    return out.toByteArray()
                }
                entry = zis.nextEntry
            }
            null
        }
    }.getOrNull()

    fun exportCaptureFile(): File? = synchronized(captureLock) {
        flushCaptureNowLocked(captureGeneration)
        captureFile.takeIf { it.exists() && it.length() > 0L }
    }

    private fun scheduleCaptureFlush(expectedGeneration: Long) {
        captureDirty = true
        if (captureFlushJob?.isActive == true) return
        captureFlushJob = scope.launch(Dispatchers.IO) {
            delay(1_000L)
            synchronized(captureLock) {
                flushCaptureNowLocked(expectedGeneration)
            }
        }
    }

    private fun flushCaptureNowLocked(expectedGeneration: Long) {
        if (expectedGeneration != captureGeneration) return
        if (!captureDirty && captureFile.exists()) return
        val text = captureBuffer.exportJsonLines()
        captureDirty = false
        if (text.isNotEmpty()) {
            writeAtomicText(captureFile, text)
        }
    }

    fun exportCaptureBundle(): File? = synchronized(captureLock) {
        val pendingFlushText = if (captureDirty || !captureFile.exists()) {
            captureDirty = false
            captureBuffer.exportJsonLines()
        } else {
            null
        }
        if (!pendingFlushText.isNullOrEmpty()) {
            writeAtomicText(captureFile, pendingFlushText)
        }
        val labelsSnapshot = json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), userTemplates.toList())
        val pngFiles = captureIconsDir.listFiles { f -> f.isFile && f.extension == "png" }.orEmpty().toList()
        val jsonl = captureFile.takeIf { it.exists() && it.length() > 0L }
        val hasLabels = labelsFile.exists() && labelsFile.length() > 0L
        if (jsonl == null && !hasLabels && pngFiles.isEmpty()) return@synchronized null

        captureShareDir.mkdirs()
        ZipOutputStream(FileOutputStream(captureShareTmp)).use { zip ->
            if (jsonl != null && jsonl.exists()) {
                zip.putNextEntry(ZipEntry("capture.jsonl"))
                jsonl.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("icon-labels.json"))
            val effectiveLabels = if (labelsFile.exists()) {
                labelsFile.readText()
            } else {
                labelsSnapshot
            }
            zip.write(effectiveLabels.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (png in pngFiles) {
                if (!png.exists()) continue
                zip.putNextEntry(ZipEntry("icons/${png.name}"))
                png.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        moveReplace(captureShareTmp, captureShareZip)
        captureShareZip
    }

    fun clearCapture() {
        synchronized(captureLock) {
            captureGeneration += 1L
            captureFlushJob?.cancel()
            captureFlushJob = null
            captureDirty = false
            captureBuffer.clear()
            iconsMap.clear()
            userTemplates.clear()
            iconMatcher = TurnIconMatcher.default()
            _knownTurnCount.value = 0
            _capturedIcons.value = emptyList()
            if (labelsFile.exists()) labelsFile.delete()
            if (captureDir.exists()) captureDir.deleteRecursively()
            if (captureShareZip.exists()) captureShareZip.delete()
            if (captureShareTmp.exists()) captureShareTmp.delete()
            persistedCaptureCount = 0
            _captureCount.value = 0
        }
        scope.launch {
            lastRawNotification?.let { raw ->
                if (active) {
                    evaluateAndPublish(raw)
                }
            }
        }
    }

    fun onNotificationPosted(raw: RawNavigationNotification, iconPngBytes: ByteArray? = null) {
        scope.launch {
            handleNotificationPosted(raw, iconPngBytes)
        }
    }

    private fun handleNotificationPosted(raw: RawNavigationNotification, iconPngBytes: ByteArray? = null) {
        if (!active) return
        listenerInterrupted = false
        val result = GoogleMapsNotificationParser.parse(
            notification = raw,
            drivingSide = drivingSideProvider(),
            timeZone = TimeZone.getDefault(),
            iconMatcher = iconMatcher
        )
        if (result == GoogleMapsParseResult.Ignored) return
        if (raw.notificationKey != null &&
            activeNavNotificationKey != null &&
            raw.notificationKey != activeNavNotificationKey &&
            result is GoogleMapsParseResult.Clear
        ) {
            return
        }

        lastRawNotification = raw
        if (captureBuffer.enabled) {
            synchronized(captureLock) {
                if (!captureBuffer.enabled) return@synchronized
                val gen = captureGeneration
                captureBuffer.record(raw, result)
                _captureCount.value = captureBuffer.snapshot().size
                scheduleCaptureFlush(gen)
                val glyph = raw.iconGlyph
                if (glyph != null && iconPngBytes != null && iconPngBytes.isNotEmpty()) {
                    val pngFile = File(captureIconsDir, "${glyph.hash}.png")
                    if (!pngFile.exists()) {
                        writeAtomicBytes(pngFile, iconPngBytes)
                    }
                    val prev = iconsMap[glyph.hash]
                    val next = CapturedTurnIcon(
                        hash = glyph.hash,
                        bitsHex = glyph.toHexBits(),
                        pngPath = pngFile.absolutePath,
                        sampleTitle = raw.title ?: prev?.sampleTitle,
                        sampleText = raw.text ?: prev?.sampleText,
                        sampleSubText = raw.subText ?: prev?.sampleSubText,
                        seenCount = (prev?.seenCount ?: 0) + 1,
                        lastSeenMs = clock.wallNowMs,
                        label = userTemplates.firstOrNull { it.hash == glyph.hash }?.label
                    )
                    iconsMap[glyph.hash] = next
                    persistCapturedIcons()
                    _capturedIcons.value = iconsMap.values.sortedByDescending { it.lastSeenMs }
                }
            }
        }

        publishResult(result, raw.notificationKey, raw.postedAtWallMs)
    }

    private fun evaluateAndPublish(raw: RawNavigationNotification) {
        val result = GoogleMapsNotificationParser.parse(
            notification = raw,
            drivingSide = drivingSideProvider(),
            timeZone = TimeZone.getDefault(),
            iconMatcher = iconMatcher
        )
        if (result != GoogleMapsParseResult.Ignored) {
            publishResult(result, raw.notificationKey, raw.postedAtWallMs)
        }
    }

    private fun publishResult(result: GoogleMapsParseResult, notificationKey: String?, postedAtWallMs: Long) {
        when (result) {
            GoogleMapsParseResult.Ignored -> Unit
            is GoogleMapsParseResult.Clear -> {
                clearDashboard(result.cause)
            }
            is GoogleMapsParseResult.Turn -> publishTurn(notificationKey, postedAtWallMs, result)
        }
    }

    private fun publishTurn(notificationKey: String?, postedAtWallMs: Long, result: GoogleMapsParseResult.Turn) {
        val currentSession = session ?: return
        val now = clock.now
        val fix = locationSource?.latestFix?.value
        val freshFix = fix?.takeIf { now < it.expiresAt && (now - it.measuredAt) <= LocationAdmission.MAX_AGE }
        val fixCoord = freshFix?.sample?.coordinate
        val fixAcc = freshFix?.sample?.horizontalAccuracy
        val postedAge = if (postedAtWallMs > 0L) {
            (clock.wallNowMs - postedAtWallMs).coerceAtLeast(0L).milliseconds
        } else {
            0L.milliseconds
        }
        freshnessGuard.onTurn(notificationKey, result.parsed, now, fixCoord, fixAcc, postedAge = postedAge)
        val staleCause = freshnessGuard.check(now, fixCoord, fixAcc)
        if (staleCause != null) {
            clearDashboard(staleCause)
            return
        }
        lastClearCause = null
        val snapshot = result.parsed.toSnapshot(currentSession, generation, now, now)
        activeNavNotificationKey = notificationKey
        coordinator.receive(snapshot)
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.NavState(snapshot.state))
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = snapshot.state,
            snapshot = snapshot,
            statusDetail = snapshot.step?.let { step ->
                "${com.clusternav.android.ui.ride.formatDistance(step.distanceMetres)} · ${com.clusternav.android.ui.ride.maneuverLabel(step.maneuver, step.roundaboutExit)}"
            } ?: snapshot.state::class.simpleName
        )
    }

    fun onNotificationRemoved(packageName: String, key: String? = null) {
        scope.launch {
            if (packageName != GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE) return@launch
            if (key != null && activeNavNotificationKey != null && key != activeNavNotificationKey) return@launch
            freshnessGuard.markRemoved()
            activeNavNotificationKey = null
            lastRawNotification = null
            if (!active) return@launch
            clearDashboard(GoogleMapsClearCause.REMOVED)
        }
    }

    fun onListenerConnected() {
        scope.launch {
            listenerInterrupted = false
        }
    }

    fun onListenerDisconnected() {
        scope.launch {
            listenerInterrupted = true
            if (!active) return@launch
            clearDashboard(GoogleMapsClearCause.LISTENER_DISCONNECTED)
        }
    }

    private fun clearDashboard(cause: GoogleMapsClearCause) {
        val currentSession = session ?: return
        lastClearCause = cause
        val now = clock.now
        val clearState = if (cause == GoogleMapsClearCause.REMOVED || cause == GoogleMapsClearCause.NOT_ONGOING) {
            NavigationState.Idle
        } else {
            NavigationState.NoLocation
        }
        val snapshot = com.clusternav.core.domain.NavigationSnapshot(
            session = currentSession,
            generation = generation,
            observedAt = now,
            measurementAt = now,
            state = clearState
        )
        coordinator.receive(snapshot)
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.NavState(clearState))
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = clearState,
            snapshot = null,
            statusDetail = clearMessage(cause)
        )
    }

    private fun clearMessage(cause: GoogleMapsClearCause): String = when (cause) {
        GoogleMapsClearCause.REMOVED -> "Google Maps navigation ended"
        GoogleMapsClearCause.NOT_ONGOING -> "Ignored non-navigation alert"
        GoogleMapsClearCause.EMPTY_TEXT -> "Notification empty; dashboard cleared"
        GoogleMapsClearCause.MISSING_DISTANCE -> "No distance in notification; dashboard cleared"
        GoogleMapsClearCause.UNRECOGNIZED_MANEUVER -> "Unrecognised turn; dashboard cleared"
        GoogleMapsClearCause.LISTENER_DISCONNECTED -> "Notification access paused; dashboard cleared"
        GoogleMapsClearCause.STALE_UNCHANGED -> "Google Maps notification unchanged for 3 minutes; dashboard cleared"
        GoogleMapsClearCause.MOVED_PAST_TURN -> "Moved past turn distance; dashboard cleared"
    }

    private fun applyLabel(icon: CapturedTurnIcon): CapturedTurnIcon =
        icon.copy(label = userTemplates.firstOrNull { it.hash == icon.hash }?.label)

    private fun loadUserTemplates(): List<TurnIconTemplate> = runCatching {
        if (!labelsFile.exists()) return emptyList()
        json.decodeFromString(ListSerializer(TurnIconTemplate.serializer()), labelsFile.readText())
    }.getOrDefault(emptyList())

    private fun persistUserTemplates() {
        runCatching {
            writeAtomicText(labelsFile, json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), userTemplates))
        }
    }

    private fun loadPersistedCaptureCount(): Int = runCatching {
        if (!captureFile.exists()) return 0
        captureFile.useLines { lines -> lines.count { it.isNotBlank() } }
    }.getOrDefault(0)

    private fun loadCapturedIcons(): List<CapturedTurnIcon> = runCatching {
        if (!captureIndexFile.exists()) return emptyList()
        json.decodeFromString(ListSerializer(CapturedTurnIcon.serializer()), captureIndexFile.readText())
    }.getOrDefault(emptyList())

    private fun persistCapturedIcons() {
        runCatching {
            writeAtomicText(
                captureIndexFile,
                json.encodeToString(ListSerializer(CapturedTurnIcon.serializer()), iconsMap.values.toList())
            )
        }
    }

    private fun writeAtomicText(target: File, text: String) {
        writeAtomicBytes(target, text.toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomicBytes(target: File, bytes: ByteArray) {
        try {
            SafeFileIO.writeWithTempReplace(target) { tmp -> tmp.writeBytes(bytes) }
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save Google Maps capture data on this phone."
        }
    }

    private fun moveReplace(tmp: File, target: File) {
        SafeFileIO.moveReplaceAtomic(tmp, target)
    }

    companion object {
        const val MAX_IMPORT_BYTES = 1_048_576
    }
}
