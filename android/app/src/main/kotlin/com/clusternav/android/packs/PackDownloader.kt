package com.clusternav.android.packs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.clusternav.android.ClusterNavApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

sealed class PackTransferFailure {
    data object Connection : PackTransferFailure()
    data object Gone : PackTransferFailure()
    data class Refused(val code: Int) : PackTransferFailure()
    data object NoSpace : PackTransferFailure()
    data object TimeLimit : PackTransferFailure()
    data object Other : PackTransferFailure()
}

sealed class PackDownloadOutcome {
    data class Finished(val location: File) : PackDownloadOutcome()
    data object Cancelled : PackDownloadOutcome()
    data class Failed(val failure: PackTransferFailure) : PackDownloadOutcome()
}

interface PackTransfers {
    var onProgress: ((file: String, received: Long, expected: Long) -> Unit)?
    var onFinished: ((file: String, location: File) -> Unit)?
    var onFailed: ((file: String, failure: PackTransferFailure) -> Unit)?
    var onReattached: ((file: String) -> Unit)?

    fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder)
    fun stop(file: String, folder: PackFolder, onStopped: (received: Long) -> Unit)
    fun running(): List<String>
    fun reattach(pending: List<PackManifest.Pending>, folder: PackFolder) {}
}

class NoPackTransfers : PackTransfers {
    override var onProgress: ((String, Long, Long) -> Unit)? = null
    override var onFinished: ((String, File) -> Unit)? = null
    override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
    override var onReattached: ((String) -> Unit)? = null

    override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) = Unit
    override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
    override fun running(): List<String> = emptyList()
}

class OkHttpPackDownloader(
    private val client: OkHttpClient = defaultClient(),
    private val networkCheck: (() -> PackNetwork)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val context: Context? = null,
    private val useWorkManager: Boolean = context != null
) : PackTransfers {
    override var onProgress: ((String, Long, Long) -> Unit)? = null
    override var onFinished: ((String, File) -> Unit)? = null
    override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
    override var onReattached: ((String) -> Unit)? = null

    private class ActiveJob(val job: Job, val cancelled: AtomicBoolean = AtomicBoolean(false))
    private class ObserverEntry(val workId: UUID, val job: Job)

    private val jobs = ConcurrentHashMap<String, ActiveJob>()
    private val observers = ConcurrentHashMap<String, ObserverEntry>()
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val stopping = ConcurrentHashMap.newKeySet<String>()
    private val fileGen = ConcurrentHashMap<String, AtomicLong>()

    private fun nextGen(file: String): Long =
        fileGen.computeIfAbsent(file) { AtomicLong(0L) }.incrementAndGet()

    private fun currentGen(file: String): Long =
        fileGen[file]?.get() ?: 0L

    override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
        nextGen(file)
        stopping.remove(file)
        val ctx = context
        if (ctx != null && useWorkManager) {
            val workId = enqueueWorker(ctx, file, url, expectedBytes, mobileData, folder)
            if (workId != null) {
                observeWorker(ctx, file, workId, expectedBytes, folder)
                return
            }
        }
        var createdToStart: ActiveJob? = null
        jobs.compute(file) { _, existing ->
            if (existing != null && existing.job.isActive) {
                existing
            } else {
                val cancelledFlag = AtomicBoolean(false)
                lateinit var active: ActiveJob
                val launched = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        val outcome = PackDownloadWorker.executeDownload(
                            client = client,
                            file = file,
                            url = url,
                            expectedBytes = expectedBytes,
                            mobileData = mobileData,
                            folder = folder,
                            networkCheck = networkCheck ?: { PackNetwork.ONLINE },
                            isCancelled = { cancelledFlag.get() || stopping.contains(file) },
                            onCallCreated = { call ->
                                activeCalls[file] = call
                                if (cancelledFlag.get() || stopping.contains(file)) call.cancel()
                            },
                            onProgress = { received, total -> onProgress?.invoke(file, received, total) }
                        )
                        when (outcome) {
                            is PackDownloadOutcome.Finished -> onFinished?.invoke(file, outcome.location)
                            PackDownloadOutcome.Cancelled -> Unit
                            is PackDownloadOutcome.Failed -> {
                                if (!cancelledFlag.get() && !stopping.remove(file)) {
                                    onFailed?.invoke(file, outcome.failure)
                                }
                            }
                        }
                    } finally {
                        activeCalls.remove(file)
                        jobs.remove(file, active)
                    }
                }
                active = ActiveJob(launched, cancelledFlag)
                createdToStart = active
                active
            }
        }
        createdToStart?.job?.start()
    }

    override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) {
        val stopGen = nextGen(file)
        stopping.add(file)
        activeCalls.remove(file)?.cancel()
        val activeJob = jobs.remove(file)
        activeJob?.cancelled?.set(true)
        activeJob?.job?.cancel()
        val observer = observers.remove(file)
        observer?.job?.cancel()
        val ctx = context
        val wm = if (ctx != null && useWorkManager) {
            try {
                WorkManager.getInstance(ctx)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val cancelOp = if (wm != null) {
            try {
                if (observer != null) wm.cancelWorkById(observer.workId) else wm.cancelUniqueWork(workName(file))
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (activeJob != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    activeJob.job.join()
                } catch (_: Exception) {
                }
                val part = folder.partial(file)
                val len = if (part.exists()) part.length() else 0L
                if (currentGen(file) == stopGen) stopping.remove(file)
                withContext(Dispatchers.Main.immediate) { onStopped(len) }
            }
        } else if (wm != null) {
            scope.launch(Dispatchers.IO) {
                withTimeoutOrNull(10_000L) {
                    try {
                        cancelOp?.result?.get(5_000L, TimeUnit.MILLISECONDS)
                    } catch (_: Exception) {
                    }
                    try {
                        if (observer != null) {
                            wm.getWorkInfoByIdFlow(observer.workId).first { it == null || it.state.isFinished }
                        } else {
                            wm.getWorkInfosForUniqueWorkFlow(workName(file)).first { infos ->
                                infos.isEmpty() || infos.all { it.state.isFinished }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                val part = folder.partial(file)
                val len = if (part.exists()) part.length() else 0L
                if (currentGen(file) == stopGen) stopping.remove(file)
                withContext(Dispatchers.Main.immediate) { onStopped(len) }
            }
        } else {
            val part = folder.partial(file)
            val len = if (part.exists()) part.length() else 0L
            if (currentGen(file) == stopGen) stopping.remove(file)
            onStopped(len)
        }
    }

    override fun running(): List<String> =
        (jobs.entries.filter { it.value.job.isActive }.map { it.key } +
            observers.entries.filter { it.value.job.isActive }.map { it.key })
            .distinct()
            .sorted()

    override fun reattach(pending: List<PackManifest.Pending>, folder: PackFolder) {
        val ctx = context ?: return
        if (!useWorkManager || pending.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val wm = try {
                WorkManager.getInstance(ctx)
            } catch (_: Exception) {
                return@launch
            }
            for (item in pending) {
                if (observers.containsKey(item.file) || jobs.containsKey(item.file) || stopping.contains(item.file)) {
                    continue
                }
                val genBefore = currentGen(item.file)
                val infos = try {
                    wm.getWorkInfosForUniqueWork(workName(item.file)).get()
                } catch (_: Exception) {
                    emptyList()
                }
                if (currentGen(item.file) != genBefore ||
                    observers.containsKey(item.file) ||
                    jobs.containsKey(item.file) ||
                    stopping.contains(item.file)
                ) {
                    continue
                }
                val info = selectBestWorkInfo(infos) ?: continue
                when (info.state) {
                    WorkInfo.State.ENQUEUED -> {
                        if (isForegroundTimeoutStop(info)) {
                            try {
                                wm.cancelWorkById(info.id)
                            } catch (_: Exception) {
                            }
                            if (!stopping.contains(item.file) && currentGen(item.file) == genBefore) {
                                onFailed?.invoke(item.file, PackTransferFailure.TimeLimit)
                            }
                        } else if (!stopping.contains(item.file) && currentGen(item.file) == genBefore) {
                            observeWorker(ctx, item.file, info.id, item.bytes, folder)
                            onReattached?.invoke(item.file)
                        }
                    }
                    WorkInfo.State.RUNNING,
                    WorkInfo.State.BLOCKED -> {
                        if (!stopping.contains(item.file) && currentGen(item.file) == genBefore) {
                            observeWorker(ctx, item.file, info.id, item.bytes, folder)
                            onReattached?.invoke(item.file)
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        if (!stopping.contains(item.file) && currentGen(item.file) == genBefore) {
                            val loc = info.outputData.getString(PackDownloadWorker.KEY_LOCATION)
                                ?.let(::File) ?: folder.download(item.file)
                            if (loc.exists()) {
                                onFinished?.invoke(item.file, loc)
                            }
                        }
                    }
                    WorkInfo.State.FAILED -> {
                        if (!stopping.contains(item.file) && currentGen(item.file) == genBefore) {
                            val failure = decodeFailure(info.outputData.getString(PackDownloadWorker.KEY_FAILURE))
                            onFailed?.invoke(item.file, failure)
                        }
                    }
                    WorkInfo.State.CANCELLED -> {
                        if (!stopping.contains(item.file) && currentGen(item.file) == genBefore && isForegroundTimeoutStop(info)) {
                            onFailed?.invoke(item.file, PackTransferFailure.TimeLimit)
                        }
                    }
                }
            }
        }
    }

    private fun enqueueWorker(
        ctx: Context,
        file: String,
        url: String,
        expectedBytes: Long,
        mobileData: Boolean,
        folder: PackFolder
    ): UUID? = try {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (mobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .build()
        val input = Data.Builder()
            .putString(PackDownloadWorker.KEY_FILE, file)
            .putString(PackDownloadWorker.KEY_URL, url)
            .putLong(PackDownloadWorker.KEY_EXPECTED_BYTES, expectedBytes)
            .putBoolean(PackDownloadWorker.KEY_MOBILE_DATA, mobileData)
            .putString(PackDownloadWorker.KEY_ROOT_DIR, folder.root.parentFile?.absolutePath ?: folder.root.absolutePath)
            .build()
        val req = OneTimeWorkRequestBuilder<PackDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(input)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(workName(file), ExistingWorkPolicy.REPLACE, req)
        req.id
    } catch (_: Exception) {
        null
    }

    private fun isForegroundTimeoutStop(info: WorkInfo): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            isForegroundTimeoutStopReason(info.stopReason)

    private fun observeWorker(ctx: Context, file: String, workId: UUID, expectedBytes: Long, folder: PackFolder) {
        var entryToStart: ObserverEntry? = null
        observers.compute(file) { _, existing ->
            if (existing != null && existing.workId == workId && existing.job.isActive) {
                existing
            } else {
                existing?.job?.cancel()
                lateinit var entry: ObserverEntry
                val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        val wm = WorkManager.getInstance(ctx)
                        wm.getWorkInfoByIdFlow(workId).collect { info ->
                            if (info == null) return@collect
                            when (info.state) {
                                WorkInfo.State.ENQUEUED -> {
                                    if (isForegroundTimeoutStop(info)) {
                                        if (observers.remove(file, entry)) {
                                            try {
                                                wm.cancelWorkById(workId)
                                            } catch (_: Exception) {
                                            }
                                            if (!stopping.remove(file)) {
                                                onFailed?.invoke(file, PackTransferFailure.TimeLimit)
                                            }
                                        }
                                        cancel()
                                    }
                                }
                                WorkInfo.State.RUNNING -> {
                                    val received = info.progress.getLong(PackDownloadWorker.KEY_RECEIVED, -1L)
                                    if (received >= 0L) {
                                        val total = info.progress.getLong(PackDownloadWorker.KEY_TOTAL, expectedBytes)
                                        onProgress?.invoke(file, received, total)
                                    }
                                }
                                WorkInfo.State.SUCCEEDED -> {
                                    val loc = info.outputData.getString(PackDownloadWorker.KEY_LOCATION)
                                        ?.let(::File) ?: folder.download(file)
                                    if (observers.remove(file, entry)) {
                                        onFinished?.invoke(file, loc)
                                    }
                                    cancel()
                                }
                                WorkInfo.State.FAILED -> {
                                    if (observers.remove(file, entry) && !stopping.remove(file)) {
                                        val failure = if (isForegroundTimeoutStop(info)) {
                                            PackTransferFailure.TimeLimit
                                        } else {
                                            decodeFailure(info.outputData.getString(PackDownloadWorker.KEY_FAILURE))
                                        }
                                        onFailed?.invoke(file, failure)
                                    }
                                    cancel()
                                }
                                WorkInfo.State.CANCELLED -> {
                                    if (observers.remove(file, entry) && !stopping.remove(file) && isForegroundTimeoutStop(info)) {
                                        onFailed?.invoke(file, PackTransferFailure.TimeLimit)
                                    }
                                    cancel()
                                }
                                else -> Unit
                            }
                        }
                    } catch (_: CancellationException) {
                    } catch (_: Exception) {
                    } finally {
                        observers.remove(file, entry)
                    }
                }
                entry = ObserverEntry(workId, job)
                entryToStart = entry
                entry
            }
        }
        entryToStart?.job?.start()
    }

    companion object {
        internal fun selectBestWorkInfo(infos: List<WorkInfo>): WorkInfo? =
            infos.firstOrNull {
                it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.BLOCKED
            } ?: infos.firstOrNull()

        internal fun isForegroundTimeoutStopReason(stopReason: Int): Boolean =
            stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT || stopReason == -128

        fun workName(file: String): String = "pack-$file"

        fun encodeFailure(failure: PackTransferFailure): String = when (failure) {
            PackTransferFailure.Connection -> "connection"
            PackTransferFailure.Gone -> "gone"
            is PackTransferFailure.Refused -> "refused:${failure.code}"
            PackTransferFailure.NoSpace -> "nospace"
            PackTransferFailure.TimeLimit -> "timelimit"
            PackTransferFailure.Other -> "other"
        }

        fun decodeFailure(raw: String?): PackTransferFailure = when {
            raw == "connection" -> PackTransferFailure.Connection
            raw == "gone" -> PackTransferFailure.Gone
            raw == "nospace" -> PackTransferFailure.NoSpace
            raw == "timelimit" -> PackTransferFailure.TimeLimit
            raw?.startsWith("refused:") == true -> PackTransferFailure.Refused(raw.removePrefix("refused:").toIntOrNull() ?: 500)
            else -> PackTransferFailure.Other
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()

        fun currentNetwork(context: Context): PackNetwork {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return PackNetwork.ONLINE
            val active = cm.activeNetwork ?: return PackNetwork.OFFLINE
            val caps = cm.getNetworkCapabilities(active) ?: return PackNetwork.OFFLINE
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return PackNetwork.OFFLINE
            }
            if (cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) {
                return PackNetwork.CONSTRAINED
            }
            return if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || cm.isActiveNetworkMetered) {
                PackNetwork.EXPENSIVE
            } else {
                PackNetwork.ONLINE
            }
        }
    }
}

class PackDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val file = inputData.getString(KEY_FILE) ?: return Result.failure()
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val expectedBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        val mobileData = inputData.getBoolean(KEY_MOBILE_DATA, false)
        val rootDir = inputData.getString(KEY_ROOT_DIR)?.let(::File) ?: applicationContext.noBackupFilesDir
        val folder = PackFolder(rootDir)

        val existing = folder.download(file)
        if (existing.exists()) {
            return Result.success(Data.Builder().putString(KEY_LOCATION, existing.absolutePath).build())
        }

        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = notificationIdFor(file)
        val foregroundGranted = try {
            setForeground(buildForegroundInfo(applicationContext, file, folder.partial(file).length(), expectedBytes))
            true
        } catch (_: Exception) {
            false
        }
        val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
        val completionHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                activeCall.get()?.cancel()
            }
        }
        var lastReportMs = 0L
        val workerClient = (applicationContext as? ClusterNavApplication)?.container?.httpClient
            ?.newBuilder()
            ?.cookieJar(CookieJar.NO_COOKIES)
            ?.followRedirects(true)
            ?.followSslRedirects(false)
            ?.connectTimeout(20, TimeUnit.SECONDS)
            ?.readTimeout(60, TimeUnit.SECONDS)
            ?.build()
            ?: OkHttpPackDownloader.defaultClient()
        return try {
            val outcome = withContext(Dispatchers.IO) {
                executeDownload(
                    client = workerClient,
                    file = file,
                    url = url,
                    expectedBytes = expectedBytes,
                    mobileData = mobileData,
                    folder = folder,
                    networkCheck = { OkHttpPackDownloader.currentNetwork(applicationContext) },
                    isCancelled = { isStopped },
                    onCallCreated = { call ->
                        activeCall.set(call)
                        if (isStopped) call.cancel()
                    },
                    onProgress = { received, total ->
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 500L || received >= total) {
                            lastReportMs = now
                            setProgressAsync(
                                Data.Builder()
                                    .putLong(KEY_RECEIVED, received)
                                    .putLong(KEY_TOTAL, total)
                                    .build()
                            )
                            if (foregroundGranted && !isStopped) {
                                try {
                                    nm.notify(notifId, buildForegroundInfo(applicationContext, file, received, total).notification)
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                )
            }
            val isFgsTimeout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT
            resultForOutcome(outcome, isFgsTimeout = isFgsTimeout)
        } finally {
            completionHandle?.dispose()
            activeCall.getAndSet(null)?.cancel()
            try {
                nm.cancel(notifId)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        internal fun resultForOutcome(outcome: PackDownloadOutcome, isFgsTimeout: Boolean): Result = when (outcome) {
            is PackDownloadOutcome.Finished -> Result.success(
                Data.Builder().putString(KEY_LOCATION, outcome.location.absolutePath).build()
            )
            PackDownloadOutcome.Cancelled -> if (isFgsTimeout) {
                Result.failure(
                    Data.Builder().putString(KEY_FAILURE, OkHttpPackDownloader.encodeFailure(PackTransferFailure.TimeLimit)).build()
                )
            } else {
                Result.retry()
            }
            is PackDownloadOutcome.Failed -> when (outcome.failure) {
                PackTransferFailure.Connection -> Result.retry()
                else -> Result.failure(
                    Data.Builder().putString(KEY_FAILURE, OkHttpPackDownloader.encodeFailure(outcome.failure)).build()
                )
            }
        }
        const val CHANNEL_ID = "pack_downloads"
        const val KEY_FILE = "file"
        const val KEY_URL = "url"
        const val KEY_EXPECTED_BYTES = "expected_bytes"
        const val KEY_MOBILE_DATA = "mobile_data"
        const val KEY_ROOT_DIR = "root_dir"
        const val KEY_RECEIVED = "received"
        const val KEY_TOTAL = "total"
        const val KEY_LOCATION = "location"
        const val KEY_FAILURE = "failure"

        fun notificationIdFor(file: String): Int = 20_000 + (file.hashCode() and 0x7FFF_FFFF) % 100_000

        private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        fun buildForegroundInfo(
            context: Context,
            file: String,
            received: Long,
            expectedBytes: Long
        ): ForegroundInfo {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Offline map downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { setShowBadge(false) }
            )
            val pct = if (expectedBytes > 0L) ((received * 100L) / expectedBytes).toInt().coerceIn(0, 100) else 0
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Downloading offline map")
                .setContentText("$file · $pct%")
                .setProgress(100, pct, expectedBytes <= 0L)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            return ForegroundInfo(notificationIdFor(file), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }

        fun executeDownload(
            client: OkHttpClient,
            file: String,
            url: String,
            expectedBytes: Long,
            mobileData: Boolean,
            folder: PackFolder,
            networkCheck: () -> PackNetwork,
            isCancelled: () -> Boolean,
            onProgress: (received: Long, expected: Long) -> Unit,
            allowRestartFromZero: Boolean = true,
            onCallCreated: ((okhttp3.Call) -> Unit)? = null
        ): PackDownloadOutcome {
            return try {
                val network = networkCheck()
                if (OfflinePackStore.heldBack(network, mobileData) != null) {
                    return PackDownloadOutcome.Failed(PackTransferFailure.Connection)
                }
                folder.make(folder.downloads)
                val part = folder.partial(file)
                val existing = if (part.exists()) part.length() else 0L
                if (expectedBytes > 0L && existing == expectedBytes) {
                    val done = folder.download(file)
                    folder.move(part, done)
                    onProgress(expectedBytes, expectedBytes)
                    return PackDownloadOutcome.Finished(done)
                }
                val resumeOffset = if (expectedBytes > 0L && existing in 1 until expectedBytes) existing else 0L
                if (resumeOffset == 0L && part.exists()) {
                    part.delete()
                }

                val reqBuilder = Request.Builder().url(url).header("Cache-Control", "no-cache")
                if (resumeOffset > 0L) {
                    reqBuilder.header("Range", "bytes=$resumeOffset-")
                }
                val call = client.newCall(reqBuilder.build())
                onCallCreated?.invoke(call)
                call.execute().use { response ->
                    val code = response.code
                    if (code == 404 || code == 410) {
                        part.delete()
                        return PackDownloadOutcome.Failed(PackTransferFailure.Gone)
                    }
                    if ((code == 403 || code == 416) && resumeOffset > 0L && allowRestartFromZero) {
                        part.delete()
                        return executeDownload(
                            client, file, url, expectedBytes, mobileData, folder,
                            networkCheck, isCancelled, onProgress, allowRestartFromZero = false,
                            onCallCreated = onCallCreated
                        )
                    }
                    if (code != 200 && code != 206) {
                        return PackDownloadOutcome.Failed(PackTransferFailure.Refused(code))
                    }
                    val append = if (code == 206) {
                        val rangeHeader = response.header("Content-Range")?.trim()
                        val match = rangeHeader?.let { CONTENT_RANGE_REGEX.matchEntire(it) }
                        val rangeStart = match?.groupValues?.get(1)?.toLongOrNull()
                        val rangeTotal = match?.groupValues?.get(3)?.takeIf { it != "*" }?.toLongOrNull()
                        val validRange = resumeOffset > 0L &&
                            rangeStart == resumeOffset &&
                            (expectedBytes <= 0L || rangeTotal == null || rangeTotal == expectedBytes)
                        if (!validRange) {
                            part.delete()
                            return if (allowRestartFromZero) {
                                executeDownload(
                                    client, file, url, expectedBytes, mobileData, folder,
                                    networkCheck, isCancelled, onProgress, allowRestartFromZero = false,
                                    onCallCreated = onCallCreated
                                )
                            } else {
                                PackDownloadOutcome.Failed(PackTransferFailure.Other)
                            }
                        }
                        true
                    } else {
                        false
                    }
                    val startOffset = if (append) resumeOffset else 0L
                    val body = response.body
                    val buffer = ByteArray(1 shl 16)
                    var received = startOffset
                    var exceededExpected = false
                    onProgress(received, expectedBytes)
                    FileOutputStream(part, append).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                if (isCancelled()) return PackDownloadOutcome.Cancelled
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                if (expectedBytes > 0L && received + read.toLong() > expectedBytes) {
                                    exceededExpected = true
                                    break
                                }
                                out.write(buffer, 0, read)
                                received += read.toLong()
                                onProgress(received, expectedBytes)
                            }
                        }
                    }
                    if (exceededExpected) {
                        part.delete()
                        return PackDownloadOutcome.Failed(PackTransferFailure.Other)
                    }
                    if (expectedBytes > 0L && received < expectedBytes) {
                        return PackDownloadOutcome.Failed(PackTransferFailure.Connection)
                    }
                    val done = folder.download(file)
                    folder.move(part, done)
                    PackDownloadOutcome.Finished(done)
                }
            } catch (_: CancellationException) {
                PackDownloadOutcome.Cancelled
            } catch (io: IOException) {
                if (isCancelled()) return PackDownloadOutcome.Cancelled
                val msg = io.message?.lowercase().orEmpty()
                val failure = if ("no space" in msg || "enospc" in msg) {
                    PackTransferFailure.NoSpace
                } else {
                    PackTransferFailure.Connection
                }
                PackDownloadOutcome.Failed(failure)
            } catch (_: Exception) {
                if (isCancelled()) PackDownloadOutcome.Cancelled else PackDownloadOutcome.Failed(PackTransferFailure.Other)
            }
        }
    }
}
