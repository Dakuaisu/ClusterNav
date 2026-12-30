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
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = if (intent?.action == ACTION_UPDATE_RIDE) {
            val app = applicationContext as? ClusterNavApplication
            val ui = app?.container?.ownNavigation?.ui?.value
            val bikeReady = app?.container?.bikeLink?.state?.value is BikeLinkState.Ready
            RideNotificationBuilder.build(
                context = this,
                snapshot = ui?.snapshot,
                health = ui?.health,
                bikeConnected = bikeReady,
                hasStop = ui?.activeContext?.itinerary?.stop != null
            )
        } else if (intent?.action == ACTION_START_FREE_RIDE) {
            val startedAt = intent.getLongExtra(EXTRA_STARTED_AT_MS, System.currentTimeMillis())
            val recording = intent.getBooleanExtra(EXTRA_RECORDING, false)
            buildFreeRideNotification(startedAt, recording)
        } else {
            val title = intent?.getStringExtra(EXTRA_TITLE) ?: "ClusterNav active"
            val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: "Keeping dashboard link open"
            buildNotification(title, detail)
        }
        val fgsType = computeAllowedForegroundServiceType(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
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

    private fun buildFreeRideNotification(startedAtMs: Long, recording: Boolean) =
        NotificationCompat.Builder(this, RideNotificationBuilder.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Just ride")
            .setContentText(if (recording) "Recording your ride" else "Not recording")
            .setWhen(startedAtMs)
            .setUsesChronometer(true)
            .setShowWhen(true)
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

        fun start(context: Context, title: String, detail: String) {
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startFreeRide(context: Context, startedAtMs: Long, recording: Boolean) {
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START_FREE_RIDE
                putExtra(EXTRA_STARTED_AT_MS, startedAtMs)
                putExtra(EXTRA_RECORDING, recording)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun updateRideNotification(context: Context) {
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_UPDATE_RIDE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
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
            return if (type != 0) type else ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
    }
}
