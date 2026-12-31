package com.clusternav.android.garage

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.clusternav.android.MainActivity
import java.util.concurrent.TimeUnit

data class ReminderRequest(
    val id: String,
    val title: String,
    val body: String,
    val fireAtMs: Long,
    val passive: Boolean
)

interface ReminderScheduler {
    fun hasPermission(): Boolean
    fun schedule(request: ReminderRequest)
    fun cancel(ids: Collection<String>)
    fun pending(): List<String>
    fun delivered(): List<String> = emptyList()
    fun removeDelivered(ids: Collection<String>) = Unit
}

class ReminderWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.success()
        val title = inputData.getString(KEY_TITLE) ?: return Result.success()
        val body = inputData.getString(KEY_BODY).orEmpty()
        val passive = inputData.getBoolean(KEY_PASSIVE, true)
        val fireAtMs = inputData.getLong(KEY_FIRE_AT_MS, -1L)
        WorkManagerReminderScheduler.ensureChannel(applicationContext)
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return Result.success()
        val contentIntent = PendingIntent.getActivity(
            applicationContext,
            id.hashCode(),
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, WorkManagerReminderScheduler.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(if (passive) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(passive)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(id, NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
        val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(pendingLock) {
            val storedFireAt = prefs.getLong(fireAtKey(id), -1L)
            if (fireAtMs < 0L || storedFireAt < 0L || storedFireAt == fireAtMs) {
                val next = prefs.getStringSet(KEY_PENDING, emptySet())?.toMutableSet() ?: mutableSetOf()
                next.remove(id)
                prefs.edit {
                    putStringSet(KEY_PENDING, next)
                    remove(fireAtKey(id))
                }
            }
        }
        return Result.success()
    }

    companion object {
        val pendingLock = Any()
        const val KEY_ID = "id"
        const val KEY_TITLE = "title"
        const val KEY_BODY = "body"
        const val KEY_PASSIVE = "passive"
        const val KEY_FIRE_AT_MS = "fire_at_ms"
        const val NOTIFICATION_ID = 7_401
        const val PREFS_NAME = "clusternav_reminders"
        const val KEY_PENDING = "pending_ids"

        fun fireAtKey(id: String): String = "fire_at:$id"
    }
}

class WorkManagerReminderScheduler(
    private val context: Context,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) : ReminderScheduler {
    private val prefs = context.getSharedPreferences(ReminderWorker.PREFS_NAME, Context.MODE_PRIVATE)

    override fun hasPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    override fun schedule(request: ReminderRequest) {
        ensureChannel(context)
        val delayMs = (request.fireAtMs - nowMs()).coerceAtLeast(1_000L)
        val data = Data.Builder()
            .putString(ReminderWorker.KEY_ID, request.id)
            .putString(ReminderWorker.KEY_TITLE, request.title)
            .putString(ReminderWorker.KEY_BODY, request.body)
            .putBoolean(ReminderWorker.KEY_PASSIVE, request.passive)
            .putLong(ReminderWorker.KEY_FIRE_AT_MS, request.fireAtMs)
            .build()
        val work = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(data)
            .addTag(request.id)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(request.id, ExistingWorkPolicy.REPLACE, work)
        synchronized(ReminderWorker.pendingLock) {
            val ids = prefs.getStringSet(ReminderWorker.KEY_PENDING, emptySet())?.toMutableSet() ?: mutableSetOf()
            ids.add(request.id)
            prefs.edit {
                putStringSet(ReminderWorker.KEY_PENDING, ids)
                putLong(ReminderWorker.fireAtKey(request.id), request.fireAtMs)
            }
        }
    }

    override fun cancel(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val wm = WorkManager.getInstance(context)
        ids.forEach { id -> wm.cancelUniqueWork(id) }
        synchronized(ReminderWorker.pendingLock) {
            val existing = prefs.getStringSet(ReminderWorker.KEY_PENDING, emptySet())?.toMutableSet() ?: mutableSetOf()
            existing.removeAll(ids.toSet())
            prefs.edit {
                putStringSet(ReminderWorker.KEY_PENDING, existing)
                ids.forEach { remove(ReminderWorker.fireAtKey(it)) }
            }
        }
    }

    override fun pending(): List<String> = synchronized(ReminderWorker.pendingLock) {
        prefs.getStringSet(ReminderWorker.KEY_PENDING, emptySet())?.toList().orEmpty()
    }

    override fun delivered(): List<String> {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return emptyList()
        return runCatching {
            nm.activeNotifications.mapNotNull { it.tag }.filter { it.startsWith("garage.") || it.startsWith("vault.") }
        }.getOrDefault(emptyList())
    }

    override fun removeDelivered(ids: Collection<String>) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ids.forEach { tag -> runCatching { nm.cancel(tag, ReminderWorker.NOTIFICATION_ID) } }
    }

    companion object {
        const val CHANNEL_ID = "clusternav_reminders"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(CHANNEL_ID, "Service & document reminders", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Optional quiet local reminders for bike service and document expiry."
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
    }
}
