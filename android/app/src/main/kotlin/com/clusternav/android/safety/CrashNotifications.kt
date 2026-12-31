package com.clusternav.android.safety

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.clusternav.android.ClusterNavApplication
import com.clusternav.android.MainActivity
import kotlinx.coroutines.CoroutineScope
import java.util.UUID

object CrashNotificationIdentity {
    const val CHANNEL_ID = "CRASH_ALERT"
    const val OKAY_ACTION = "com.clusternav.android.CRASH_IM_OK"
    const val EXTRA_INCIDENT_ID = "incident_id"
    private const val PREFIX = "crash."

    fun tag(incident: UUID): String = PREFIX + incident.toString()
}

class CrashNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CrashNotificationIdentity.OKAY_ACTION) return
        val raw = intent.getStringExtra(CrashNotificationIdentity.EXTRA_INCIDENT_ID) ?: return
        val id = runCatching { UUID.fromString(raw) }.getOrNull() ?: return
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(CrashNotificationIdentity.tag(id), SystemCrashNotifications.NOTIFICATION_ID)
        }
        val app = context.applicationContext as? ClusterNavApplication ?: return
        app.container.crashWatch.okay(id)
    }
}

class SystemCrashWakeLock(context: Context) : CrashWakeLock {
    private val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var lock: PowerManager.WakeLock? = null

    override fun acquire(timeoutMs: Long) {
        runCatching {
            val wl = lock ?: pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clusternav:crash-countdown")
                ?.apply { setReferenceCounted(false) }
                ?.also { lock = it }
            if (wl != null && !wl.isHeld) wl.acquire(timeoutMs)
        }
    }

    override fun release() {
        runCatching {
            val wl = lock
            if (wl != null && wl.isHeld) wl.release()
        }
    }
}

class SystemCrashNotifications(
    private val context: Context,
    scope: CoroutineScope,
    private val medicalLineProvider: () -> String? = { null }
) : CrashNotificationClient, CrashNotificationBackend {
    override var onOkay: ((UUID) -> Unit)? = null
    override var onFailure: ((UUID) -> Unit)? = null

    private val gate = CrashNotificationGate(this, scope).also {
        it.onFailure = { id -> onFailure?.invoke(id) }
    }

    override fun requestPermission(onResult: (Boolean) -> Unit) {
        onResult(canPost())
    }

    private fun canPost(): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun post(incident: UUID) = gate.post(incident)
    override fun postEmergency(incident: UUID) = gate.postEmergency(incident)
    override fun clear(incident: UUID) = gate.clear(incident)

    override fun register(onResult: (Boolean) -> Unit) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return onResult(false)
            val channel = NotificationChannel(
                CrashNotificationIdentity.CHANNEL_ID,
                "Crash alert",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Possible crash countdown alert"
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
            onResult(true)
        } catch (_: Exception) {
            onResult(false)
        }
    }

    override fun schedule(incident: UUID, onResult: (Boolean) -> Unit) =
        scheduleInternal(incident, emergency = false, onResult = onResult)

    override fun scheduleEmergency(incident: UUID, onResult: (Boolean) -> Unit) =
        scheduleInternal(incident, emergency = true, onResult = onResult)

    private fun scheduleInternal(incident: UUID, emergency: Boolean, onResult: (Boolean) -> Unit) {
        try {
            if (!canPost()) return onResult(false)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return onResult(false)
            val ch = nm.getNotificationChannel(CrashNotificationIdentity.CHANNEL_ID)
            if (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE) {
                return onResult(false)
            }
            val openIntent = PendingIntent.getActivity(
                context,
                incident.hashCode(),
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val okayIntent = PendingIntent.getBroadcast(
                context,
                incident.hashCode() + 1,
                Intent(context, CrashNotificationReceiver::class.java).apply {
                    action = CrashNotificationIdentity.OKAY_ACTION
                    putExtra(CrashNotificationIdentity.EXTRA_INCIDENT_ID, incident.toString())
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val medical = medicalLineProvider()?.takeIf { it.isNotBlank() }
            val body = buildString {
                if (emergency) {
                    append("Open ClusterNav for emergency options, or tap I'm OK. Nothing is sent by itself.")
                } else {
                    append("Tap I'm OK to stop the alarm, or open the app to get help. Nothing is sent by itself.")
                }
                if (medical != null) append("\nMedical: $medical")
            }
            val builder = NotificationCompat.Builder(context, CrashNotificationIdentity.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(if (emergency) "Possible crash — Emergency options" else "Possible crash")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(openIntent)
                .setOnlyAlertOnce(emergency)
                .addAction(0, "I'm OK", okayIntent)
                .setOngoing(true)
            if (!emergency) {
                builder.setFullScreenIntent(openIntent, true)
            }
            nm.notify(CrashNotificationIdentity.tag(incident), NOTIFICATION_ID, builder.build())
            onResult(true)
        } catch (_: Exception) {
            onResult(false)
        }
    }

    override fun remove(incident: UUID) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(CrashNotificationIdentity.tag(incident), NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val NOTIFICATION_ID = 9_112
    }
}
