package com.clusternav.android.packs

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed class PackTransferFailure {
    data object Connection : PackTransferFailure()
    data object Gone : PackTransferFailure()
    data class Refused(val code: Int) : PackTransferFailure()
    data object NoSpace : PackTransferFailure()
    data object Other : PackTransferFailure()
}

interface PackTransfers {
    var onProgress: ((file: String, received: Long, expected: Long) -> Unit)?
    var onFinished: ((file: String, location: File) -> Unit)?
    var onFailed: ((file: String, failure: PackTransferFailure) -> Unit)?

    fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder)
    fun stop(file: String, folder: PackFolder, onStopped: (received: Long) -> Unit)
    fun running(): List<String>
}

class NoPackTransfers : PackTransfers {
    override var onProgress: ((String, Long, Long) -> Unit)? = null
    override var onFinished: ((String, File) -> Unit)? = null
    override var onFailed: ((String, PackTransferFailure) -> Unit)? = null

    override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) = Unit
    override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
    override fun running(): List<String> = emptyList()
}

class OkHttpPackDownloader(
    private val client: OkHttpClient = defaultClient(),
    private val networkCheck: (() -> PackNetwork)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val context: Context? = null
) : PackTransfers {
    override var onProgress: ((String, Long, Long) -> Unit)? = null
    override var onFinished: ((String, File) -> Unit)? = null
    override var onFailed: ((String, PackTransferFailure) -> Unit)? = null

    private val jobs = ConcurrentHashMap<String, Job>()
    private val stopping = ConcurrentHashMap.newKeySet<String>()

    override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {
        stopping.remove(file)
        if (jobs[file]?.isActive == true) return
        context?.let { scheduleBackgroundKeepAlive(it, file, mobileData) }
        val job = scope.launch {
            runDownload(file, url, expectedBytes, mobileData, folder)
        }
        jobs[file] = job
    }

    override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) {
        stopping.add(file)
        val job = jobs.remove(file)
        job?.cancel()
        context?.let {
            try {
                WorkManager.getInstance(it).cancelUniqueWork("pack-$file")
            } catch (_: Exception) {
            }
        }
        val part = folder.partial(file)
        onStopped(if (part.exists()) part.length() else 0L)
    }

    override fun running(): List<String> = jobs.entries.filter { it.value.isActive }.map { it.key }.sorted()

    private fun scheduleBackgroundKeepAlive(ctx: Context, file: String, mobileData: Boolean) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (mobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .build()
        val req = OneTimeWorkRequestBuilder<PackKeepAliveWorker>()
            .setConstraints(constraints)
            .setInputData(Data.Builder().putString("file", file).build())
            .build()
        try {
            WorkManager.getInstance(ctx).enqueueUniqueWork("pack-$file", ExistingWorkPolicy.KEEP, req)
        } catch (_: Exception) {
        }
    }

    private fun runDownload(
        file: String,
        url: String,
        expectedBytes: Long,
        mobileData: Boolean,
        folder: PackFolder,
        allowRestartFromZero: Boolean = true
    ) {
        try {
            val network = networkCheck?.invoke() ?: PackNetwork.ONLINE
            if (OfflinePackStore.heldBack(network, mobileData) != null) {
                jobs.remove(file)
                onFailed?.invoke(file, PackTransferFailure.Connection)
                return
            }
            folder.make(folder.downloads)
            val part = folder.partial(file)
            val existing = if (part.exists()) part.length() else 0L
            val resumeOffset = if (existing in 1 until expectedBytes) existing else 0L
            if (resumeOffset == 0L && part.exists()) {
                part.delete()
            }

            val reqBuilder = Request.Builder().url(url).header("Cache-Control", "no-cache")
            if (resumeOffset > 0L) {
                reqBuilder.header("Range", "bytes=$resumeOffset-")
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                val code = response.code
                if (code == 404 || code == 410) {
                    jobs.remove(file)
                    part.delete()
                    onFailed?.invoke(file, PackTransferFailure.Gone)
                    return
                }
                if ((code == 403 || code == 416) && resumeOffset > 0L && allowRestartFromZero) {
                    // Signed download URLs expire; restart once from byte 0 with a clean partial file.
                    part.delete()
                    runDownload(file, url, expectedBytes, mobileData, folder, allowRestartFromZero = false)
                    return
                }
                if (code != 200 && code != 206) {
                    jobs.remove(file)
                    onFailed?.invoke(file, PackTransferFailure.Refused(code))
                    return
                }
                val append = code == 206 && resumeOffset > 0L
                val startOffset = if (append) resumeOffset else 0L
                val body = response.body
                val buffer = ByteArray(1 shl 16)
                var received = startOffset
                onProgress?.invoke(file, received, expectedBytes)
                FileOutputStream(part, append).use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            if (stopping.contains(file)) throw CancellationException("Stopped")
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            out.write(buffer, 0, read)
                            received += read.toLong()
                            onProgress?.invoke(file, received, expectedBytes)
                        }
                    }
                }
                val done = folder.download(file)
                folder.move(part, done)
                jobs.remove(file)
                onFinished?.invoke(file, done)
            }
        } catch (_: CancellationException) {
            jobs.remove(file)
        } catch (io: IOException) {
            jobs.remove(file)
            if (stopping.remove(file)) return
            val msg = io.message?.lowercase().orEmpty()
            val failure = if ("no space" in msg || "enospc" in msg) {
                PackTransferFailure.NoSpace
            } else {
                PackTransferFailure.Connection
            }
            onFailed?.invoke(file, failure)
        } catch (_: Exception) {
            jobs.remove(file)
            if (stopping.remove(file)) return
            onFailed?.invoke(file, PackTransferFailure.Other)
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun currentNetwork(context: Context): PackNetwork {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return PackNetwork.ONLINE
            val active = cm.activeNetwork ?: return PackNetwork.OFFLINE
            val caps = cm.getNetworkCapabilities(active) ?: return PackNetwork.OFFLINE
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return PackNetwork.OFFLINE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            ) {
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

class PackKeepAliveWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}
