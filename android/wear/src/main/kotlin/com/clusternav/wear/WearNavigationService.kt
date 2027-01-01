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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    private var boundSessionId: String? = null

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

        try {
            OngoingActivity.Builder(this, ONGOING_NOTIFICATION_ID, builder)
                .setStaticIcon(android.R.drawable.ic_menu_compass)
                .setTouchIntent(openIntent)
                .setStatus(Status.Builder().addTemplate("ClusterNav active").build())
                .build()
                .apply(this)
        } catch (_: Exception) {
        }
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val started = try {
            ServiceCompat.startForeground(
                this,
                ONGOING_NOTIFICATION_ID,
                builder.build(),
                fgsType
            )
            true
        } catch (_: Exception) {
            false
        }
        val nav = (application as? WearApplication)?.container?.navigation
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID)
        if (!started) {
            if (sessionId == null || nav?.activeSessionId == sessionId) {
                nav?.stop()
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP || nav?.isActive != true) {
            if (nav?.isActive != true || boundSessionId == null || sessionId == null || boundSessionId == sessionId) {
                boundSessionId = null
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (sessionId != null && nav.activeSessionId != sessionId) {
            return START_NOT_STICKY
        }
        boundSessionId = sessionId
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val nav = (application as? WearApplication)?.container?.navigation
        val currentBound = boundSessionId
        if (currentBound != null && nav?.activeSessionId == currentBound) {
            nav.stop()
        }
        boundSessionId = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        val nav = (application as? WearApplication)?.container?.navigation
        val currentBound = boundSessionId
        if (currentBound != null && nav?.activeSessionId == currentBound) {
            nav.stop()
        }
        boundSessionId = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ONGOING_CHANNEL_ID = "wear_ride_ongoing"
        const val ALERT_CHANNEL_ID = "wear_ride_alerts"
        const val ONGOING_NOTIFICATION_ID = 3001
        const val CRASH_NOTIFICATION_ID = 3002
        const val SOS_NOTIFICATION_ID = 3003
        const val ACTION_START = "com.clusternav.wear.START"
        const val ACTION_STOP = "com.clusternav.wear.STOP"
        const val ACTION_OKAY = "com.clusternav.wear.OKAY"
        const val EXTRA_INCIDENT_ID = "incident_id"
        const val EXTRA_SESSION_ID = "session_id"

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

        fun start(context: Context, sessionId: String? = null): Boolean {
            ensureChannels(context)
            return try {
                val intent = Intent(context, WearNavigationService::class.java).apply {
                    action = ACTION_START
                    if (sessionId != null) putExtra(EXTRA_SESSION_ID, sessionId)
                }
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, WearNavigationService::class.java))
            } catch (_: Exception) {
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
            val notificationId = if (cue == WatchCue.CRASH) CRASH_NOTIFICATION_ID else SOS_NOTIFICATION_ID
            try {
                nm.notify(notificationId, builder.build())
            } catch (_: Exception) {
            }
        }

        fun cancelAlert(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            try {
                nm.cancel(CRASH_NOTIFICATION_ID)
            } catch (_: Exception) {
            }
        }
    }
}

class WearOkayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WearNavigationService.ACTION_OKAY) return
        val incidentId = intent.getStringExtra(WearNavigationService.EXTRA_INCIDENT_ID) ?: return
        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val timeout = Runnable {
            if (finished.compareAndSet(false, true)) {
                reportFailure(appContext, incidentId)
                pendingResult?.finish()
            }
        }
        fun finishOnce(action: () -> Unit = {}) {
            if (!finished.compareAndSet(false, true)) return
            mainHandler.removeCallbacks(timeout)
            try {
                action()
            } finally {
                pendingResult?.finish()
            }
        }
        mainHandler.postDelayed(timeout, okTimeoutMs)

        val payload = WatchCodec.encode(
            WatchMessage.Okay(WatchOkay(incident = incidentId, sentAtMs = System.currentTimeMillis()))
        )
        val messageClient = runCatching { Wearable.getMessageClient(appContext) }.getOrNull()
        val capabilityClient = runCatching { Wearable.getCapabilityClient(appContext) }.getOrNull()
        val nodeClient = runCatching { Wearable.getNodeClient(appContext) }.getOrNull()
        if (messageClient == null || capabilityClient == null || nodeClient == null) {
            finishOnce { reportFailure(appContext, incidentId) }
            return
        }

        fun sendToNodeIds(nodeIds: List<String>) {
            if (finished.get()) return
            val targets = nodeIds.distinct()
            if (targets.isEmpty()) {
                finishOnce { reportFailure(appContext, incidentId) }
                return
            }
            val remaining = AtomicInteger(targets.size)
            val anySuccess = AtomicBoolean(false)
            fun onOneComplete(succeeded: Boolean) {
                if (succeeded) anySuccess.set(true)
                if (remaining.decrementAndGet() == 0) {
                    finishOnce {
                        if (anySuccess.get()) {
                            WearNavigationService.cancelAlert(appContext)
                        } else {
                            reportFailure(appContext, incidentId)
                        }
                    }
                }
            }
            for (nodeId in targets) {
                try {
                    messageClient.sendMessage(nodeId, WearDataListenerService.PATH_OKAY, payload)
                        .addOnCompleteListener { task ->
                            if (finished.get()) return@addOnCompleteListener
                            onOneComplete(task.isSuccessful && !task.isCanceled)
                        }
                } catch (_: Exception) {
                    onOneComplete(false)
                }
            }
        }

        fun fallbackConnectedNodes() {
            if (finished.get()) return
            try {
                nodeClient.connectedNodes
                    .addOnCompleteListener { task ->
                        if (finished.get()) return@addOnCompleteListener
                        val nodes = if (task.isSuccessful && !task.isCanceled) task.result else null
                        if (nodes != null) {
                            sendToNodeIds(nodes.map { it.id })
                        } else {
                            finishOnce { reportFailure(appContext, incidentId) }
                        }
                    }
            } catch (_: Exception) {
                finishOnce { reportFailure(appContext, incidentId) }
            }
        }

        try {
            capabilityClient.getCapability(
                WearDataListenerService.PHONE_CAPABILITY,
                CapabilityClient.FILTER_REACHABLE
            )
                .addOnCompleteListener { task ->
                    if (finished.get()) return@addOnCompleteListener
                    val info = if (task.isSuccessful && !task.isCanceled) task.result else null
                    val ids = info?.nodes?.map { it.id }.orEmpty()
                    if (ids.isNotEmpty()) sendToNodeIds(ids) else fallbackConnectedNodes()
                }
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

    companion object {
        @Volatile
        internal var okTimeoutMs: Long = 8_000L
    }
}
