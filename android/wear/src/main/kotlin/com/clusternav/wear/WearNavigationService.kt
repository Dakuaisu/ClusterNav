package com.clusternav.wear

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchSnapshot

class WearNavigationService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, WearMainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, ONGOING_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("ClusterNav")
            .setContentText("Watch directions active")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openIntent)

        runCatching {
            OngoingActivity.Builder(this, ONGOING_NOTIFICATION_ID, builder)
                .setStaticIcon(android.R.drawable.ic_menu_compass)
                .setTouchIntent(openIntent)
                .setStatus(Status.Builder().addTemplate("ClusterNav active").build())
                .build()
                .apply(this)
        }
        try {
            ServiceCompat.startForeground(
                this,
                ONGOING_NOTIFICATION_ID,
                builder.build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ONGOING_CHANNEL_ID = "wear_ride_ongoing"
        const val ALERT_CHANNEL_ID = "wear_ride_alerts"
        const val ONGOING_NOTIFICATION_ID = 3001
        const val ALERT_NOTIFICATION_ID = 3002
        const val ACTION_START = "com.clusternav.wear.START"
        const val ACTION_STOP = "com.clusternav.wear.STOP"
        const val ACTION_OKAY = "com.clusternav.wear.OKAY"
        const val EXTRA_INCIDENT_ID = "incident_id"

        private fun ensureChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    ONGOING_CHANNEL_ID,
                    "Active watch ride",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { setShowBadge(false) }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Crash & SOS alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    enableVibration(true)
                    setShowBadge(true)
                }
            )
        }

        fun start(context: Context) {
            ensureChannels(context)
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, WearNavigationService::class.java).apply { action = ACTION_START }
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, WearNavigationService::class.java))
            }
        }

        fun postBackgroundAlert(context: Context, cue: WatchCue, snapshot: WatchSnapshot) {
            if (cue != WatchCue.CRASH && cue != WatchCue.GROUP_SOS) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            ensureChannels(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val openIntent = PendingIntent.getActivity(
                context,
                1,
                Intent(context, WearMainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = if (cue == WatchCue.CRASH) "Possible crash" else "Group SOS"
            val text = if (cue == WatchCue.CRASH) {
                "Check the phone or tap I'm OK."
            } else {
                "A rider in your group needs help."
            }
            val builder = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(cue != WatchCue.CRASH)
                .setOngoing(cue == WatchCue.CRASH)
                .setContentIntent(openIntent)
            val crashId = snapshot.crash?.id
            if (cue == WatchCue.CRASH && crashId != null) {
                val okayIntent = PendingIntent.getBroadcast(
                    context,
                    2,
                    Intent(context, WearOkayReceiver::class.java).apply {
                        action = ACTION_OKAY
                        putExtra(EXTRA_INCIDENT_ID, crashId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(0, "I'm OK", okayIntent)
            }
            runCatching { nm.notify(ALERT_NOTIFICATION_ID, builder.build()) }
        }

        fun cancelAlert(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.cancel(ALERT_NOTIFICATION_ID) }
        }
    }
}

class WearOkayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WearNavigationService.ACTION_OKAY) return
        val incidentId = intent.getStringExtra(WearNavigationService.EXTRA_INCIDENT_ID) ?: return
        val app = context.applicationContext as? WearApplication ?: return
        app.container.model.okay(incidentId)
        WearNavigationService.cancelAlert(context)
    }
}
