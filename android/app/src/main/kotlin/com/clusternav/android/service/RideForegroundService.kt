package com.clusternav.android.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.clusternav.android.ClusterNavApplication
import com.clusternav.android.MainActivity
import com.clusternav.core.domain.BikeLinkState

class RideForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val fgsType = computeAllowedForegroundServiceType(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && fgsType == 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = when (action) {
            ACTION_UPDATE_RIDE -> buildCurrentRideNotification(this)
            ACTION_START_FREE_RIDE -> {
                val startedAt = intent.getLongExtra(EXTRA_STARTED_AT_MS, System.currentTimeMillis())
                val recording = intent.getBooleanExtra(EXTRA_RECORDING, false)
                val app = applicationContext as? ClusterNavApplication
                val bikeReady = app?.container?.bikeLink?.state?.value is BikeLinkState.Ready
                RideNotificationBuilder.build(
                    context = this,
                    snapshot = null,
                    health = null,
                    bikeConnected = bikeReady,
                    hasStop = false,
                    freeRideStartedAtMs = startedAt,
                    freeRideRecording = recording
                )
            }
            ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "ClusterNav active"
                val detail = intent.getStringExtra(EXTRA_DETAIL) ?: "Keeping dashboard link open"
                buildNotification(title, detail)
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        ensureChannel(this)
    }

    private fun buildNotification(title: String, detail: String) =
        NotificationCompat.Builder(this, RideNotificationBuilder.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        const val CHANNEL_ID = RideNotificationBuilder.CHANNEL_ID
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.clusternav.android.action.START_RIDE_SERVICE"
        const val ACTION_START_FREE_RIDE = "com.clusternav.android.action.START_FREE_RIDE_SERVICE"
        const val ACTION_UPDATE_RIDE = "com.clusternav.android.action.UPDATE_RIDE_NOTIFICATION"
        const val ACTION_STOP = "com.clusternav.android.action.STOP_RIDE_SERVICE"
        const val EXTRA_TITLE = "title"
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_STARTED_AT_MS = "started_at_ms"
        const val EXTRA_RECORDING = "recording"

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                RideNotificationBuilder.CHANNEL_ID,
                "Active ride & dashboard link",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps turn-by-turn directions and the Bluetooth dashboard link active while the screen is locked."
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        private fun buildCurrentRideNotification(context: Context): android.app.Notification {
            val app = context.applicationContext as? ClusterNavApplication
            val ui = app?.container?.ownNavigation?.ui?.value
            val bikeReady = app?.container?.bikeLink?.state?.value is BikeLinkState.Ready
            val fr = ui?.freeRide
            return RideNotificationBuilder.build(
                context = context,
                snapshot = ui?.snapshot,
                health = ui?.health,
                bikeConnected = bikeReady,
                hasStop = ui?.activeContext?.itinerary?.stop != null,
                freeRideStartedAtMs = fr?.startedAtMs,
                freeRideRecording = fr?.recording
            )
        }

        fun start(context: Context, title: String, detail: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                computeAllowedForegroundServiceType(context) == 0
            ) {
                return
            }
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun startFreeRide(context: Context, startedAtMs: Long, recording: Boolean) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                computeAllowedForegroundServiceType(context) == 0
            ) {
                return
            }
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START_FREE_RIDE
                putExtra(EXTRA_STARTED_AT_MS, startedAtMs)
                putExtra(EXTRA_RECORDING, recording)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun updateRideNotification(context: Context) {
            runCatching {
                ensureChannel(context)
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                manager.notify(NOTIFICATION_ID, buildCurrentRideNotification(context))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, RideForegroundService::class.java)) }
        }

        fun computeAllowedForegroundServiceType(context: Context): Int {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                return ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            var type = 0
            val hasBt = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            val hasFine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (hasBt) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (hasFine || hasCoarse) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            return type
        }
    }
}
