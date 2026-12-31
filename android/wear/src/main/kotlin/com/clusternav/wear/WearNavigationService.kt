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
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable

class WearNavigationService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        val started = try {
            ServiceCompat.startForeground(
                this,
                ONGOING_NOTIFICATION_ID,
                builder.build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
            true
        } catch (_: Exception) {
            false
        }
        val app = application as? WearApplication
        if (!started) {
            app?.container?.navigation?.stop()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP || app?.container?.navigation?.isActive != true) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as? WearApplication)?.container?.navigation?.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        val nav = (application as? WearApplication)?.container?.navigation
        if (nav?.isActive == true) {
            nav.stop()
        }
        super.onDestroy()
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

        fun postBackgroundAlert(
            context: Context,
            cue: WatchCue,
            snapshot: WatchSnapshot,
            detailOverride: String? = null
        ) {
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
            val text = detailOverride ?: if (cue == WatchCue.CRASH) {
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
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val payload = WatchCodec.encode(
            WatchMessage.Okay(WatchOkay(incident = incidentId, sentAtMs = System.currentTimeMillis()))
        )
        val messageClient = runCatching { Wearable.getMessageClient(appContext) }.getOrNull()
        val capabilityClient = runCatching { Wearable.getCapabilityClient(appContext) }.getOrNull()
        val nodeClient = runCatching { Wearable.getNodeClient(appContext) }.getOrNull()
        if (messageClient == null || capabilityClient == null || nodeClient == null) {
            reportFailure(appContext, incidentId)
            pendingResult.finish()
            return
        }

        fun sendToNodeIds(nodeIds: List<String>) {
            val targets = nodeIds.distinct()
            if (targets.isEmpty()) {
                reportFailure(appContext, incidentId)
                pendingResult.finish()
                return
            }
            var remaining = targets.size
            var anySuccess = false
            for (nodeId in targets) {
                try {
                    messageClient.sendMessage(nodeId, WearDataListenerService.PATH_OKAY, payload)
                        .addOnSuccessListener {
                            anySuccess = true
                            remaining -= 1
                            if (remaining == 0) {
                                WearNavigationService.cancelAlert(appContext)
                                pendingResult.finish()
                            }
                        }
                        .addOnFailureListener {
                            remaining -= 1
                            if (remaining == 0) {
                                if (anySuccess) {
                                    WearNavigationService.cancelAlert(appContext)
                                } else {
                                    reportFailure(appContext, incidentId)
                                }
                                pendingResult.finish()
                            }
                        }
                } catch (_: Exception) {
                    remaining -= 1
                    if (remaining == 0) {
                        if (anySuccess) {
                            WearNavigationService.cancelAlert(appContext)
                        } else {
                            reportFailure(appContext, incidentId)
                        }
                        pendingResult.finish()
                    }
                }
            }
        }

        fun fallbackConnectedNodes() {
            try {
                nodeClient.connectedNodes
                    .addOnSuccessListener { nodes -> sendToNodeIds(nodes.map { it.id }) }
                    .addOnFailureListener {
                        reportFailure(appContext, incidentId)
                        pendingResult.finish()
                    }
            } catch (_: Exception) {
                reportFailure(appContext, incidentId)
                pendingResult.finish()
            }
        }

        try {
            capabilityClient.getCapability(
                WearDataListenerService.PHONE_CAPABILITY,
                CapabilityClient.FILTER_REACHABLE
            )
                .addOnSuccessListener { info ->
                    val ids = info.nodes.map { it.id }
                    if (ids.isNotEmpty()) sendToNodeIds(ids) else fallbackConnectedNodes()
                }
                .addOnFailureListener { fallbackConnectedNodes() }
        } catch (_: Exception) {
            fallbackConnectedNodes()
        }
    }

    private fun reportFailure(context: Context, incidentId: String) {
        val snap = WatchSnapshot(
            stream = "retry",
            revision = 0L,
            capturedAtMs = System.currentTimeMillis(),
            crash = com.clusternav.core.watch.WatchCrash(id = incidentId)
        )
        WearNavigationService.postBackgroundAlert(
            context = context,
            cue = WatchCue.CRASH,
            snapshot = snap,
            detailOverride = "Couldn't reach phone. Check the phone or tap I'm OK."
        )
    }
}
