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
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.clusternav.android.ClusterNavApplication
import com.clusternav.android.MainActivity
import com.clusternav.core.domain.BikeLinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RideForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastNotificationSignature = null
        val action = intent?.action
        if (action == null) {
            isRunning = false
            cancelNotification(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_STOP) {
            isRunning = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            cancelNotification(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val fgsType = computeAllowedForegroundServiceType(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && fgsType == 0) {
            isRunning = false
            _refusalReason.value = "Grant Bluetooth or turn on Location and location permission to keep ClusterNav running in the background."
            cancelNotification(this)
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
                isRunning = false
                cancelNotification(this)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isRunning = true
            _refusalReason.value = null
        } catch (_: SecurityException) {
            isRunning = false
            _refusalReason.value = "Android denied starting the background ride service."
            cancelNotification(this)
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            isRunning = false
            _refusalReason.value = "Open ClusterNav to start the background ride service."
            cancelNotification(this)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        isRunning = false
        lastNotificationSignature = null
        _refusalReason.value = "Android stopped the background ride service after its time limit."
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        cancelNotification(this)
        stopSelf(startId)
    }

    override fun onDestroy() {
        isRunning = false
        lastNotificationSignature = null
        cancelNotification(this)
        super.onDestroy()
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

        @Volatile
        var isRunning: Boolean = false
            private set

        private val channelCreated = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile
        private var lastNotificationSignature: List<Any?>? = null

        private val _refusalReason = MutableStateFlow<String?>(null)
        val refusalReason: StateFlow<String?> = _refusalReason.asStateFlow()

        var isAppInForegroundProvider: (Context) -> Boolean = { ctx ->
            (ctx.applicationContext as? ClusterNavApplication)?.container?.isAppInForeground == true
        }

        fun clearRefusalReason() {
            _refusalReason.value = null
        }

        private fun cancelNotification(context: Context) {
            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                manager.cancel(NOTIFICATION_ID)
            } catch (_: Exception) {
            }
        }

        private fun ensureChannel(context: Context) {
            if (channelCreated.get()) return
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
            channelCreated.set(true)
        }

        private fun buildCurrentRideNotification(context: Context): android.app.Notification {
            val app = context.applicationContext as? ClusterNavApplication
            val ui = app?.container?.ownNavigation?.ui?.value
            val bikeReady = app?.container?.bikeLink?.state?.value is BikeLinkState.Ready
            val fr = ui?.freeRide
            val inc = app?.container?.crashWatch?.incident?.value
            val emergency = app?.container?.crashEmergencyStore?.details?.value
            val medical = if (inc != null && !inc.rehearsal && emergency?.showMedicalOnLockScreen == true) {
                emergency.medicalLine.takeIf { it.isNotBlank() }
            } else {
                null
            }
            return RideNotificationBuilder.build(
                context = context,
                snapshot = ui?.snapshot,
                health = ui?.health,
                bikeConnected = bikeReady,
                hasStop = ui?.activeContext?.itinerary?.stop != null,
                freeRideStartedAtMs = fr?.startedAtMs,
                freeRideRecording = fr?.recording,
                medicalLine = medical
            )
        }

        fun canStartFromCurrentState(context: Context): String? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                computeAllowedForegroundServiceType(context) == 0
            ) {
                return "Grant Bluetooth or turn on Location and location permission to keep ClusterNav running in the background."
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isRunning && !isAppInForegroundProvider(context)) {
                return "Open ClusterNav to start the background ride service."
            }
            return null
        }

        fun start(context: Context, title: String, detail: String): Boolean {
            val refusal = canStartFromCurrentState(context)
            if (refusal != null) {
                _refusalReason.value = refusal
                cancelNotification(context)
                return false
            }
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                _refusalReason.value = null
                true
            } catch (_: Exception) {
                _refusalReason.value = "Android refused to start the background ride service."
                cancelNotification(context)
                false
            }
        }

        fun startFreeRide(context: Context, startedAtMs: Long, recording: Boolean): Boolean {
            val refusal = canStartFromCurrentState(context)
            if (refusal != null) {
                _refusalReason.value = refusal
                cancelNotification(context)
                return false
            }
            val intent = Intent(context, RideForegroundService::class.java).apply {
                action = ACTION_START_FREE_RIDE
                putExtra(EXTRA_STARTED_AT_MS, startedAtMs)
                putExtra(EXTRA_RECORDING, recording)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                _refusalReason.value = null
                true
            } catch (_: Exception) {
                _refusalReason.value = "Android refused to start the background ride service."
                cancelNotification(context)
                false
            }
        }

        fun updateRideNotification(context: Context) {
            if (!isRunning) return
            try {
                ensureChannel(context)
                val app = context.applicationContext as? ClusterNavApplication
                val ui = app?.container?.ownNavigation?.ui?.value
                val bikeReady = app?.container?.bikeLink?.state?.value is BikeLinkState.Ready
                val fr = ui?.freeRide
                val inc = app?.container?.crashWatch?.incident?.value
                val emergency = app?.container?.crashEmergencyStore?.details?.value
                val medical = if (inc != null && !inc.rehearsal && emergency?.showMedicalOnLockScreen == true) {
                    emergency.medicalLine.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                val sig: List<Any?> = listOf(
                    ui?.snapshot?.state,
                    ui?.snapshot?.step?.maneuver,
                    ui?.snapshot?.step?.roundaboutExit,
                    ui?.snapshot?.step?.distanceMetres,
                    ui?.snapshot?.step?.roadText,
                    ui?.snapshot?.remainingMetres,
                    ui?.health?.directionEligible,
                    ui?.health?.estimating,
                    ui?.health?.items?.any { it.kind == com.clusternav.core.session.RideHealth.Kind.POSITION } == true,
                    ui?.health?.primary?.message,
                    bikeReady,
                    ui?.activeContext?.itinerary?.stop != null,
                    fr?.startedAtMs,
                    fr?.recording,
                    medical
                )
                if (sig == lastNotificationSignature) return
                lastNotificationSignature = sig
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                manager.notify(
                    NOTIFICATION_ID,
                    RideNotificationBuilder.build(
                        context = context,
                        snapshot = ui?.snapshot,
                        health = ui?.health,
                        bikeConnected = bikeReady,
                        hasStop = ui?.activeContext?.itinerary?.stop != null,
                        freeRideStartedAtMs = fr?.startedAtMs,
                        freeRideRecording = fr?.recording,
                        medicalLine = medical
                    )
                )
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            isRunning = false
            lastNotificationSignature = null
            cancelNotification(context)
            try {
                context.stopService(Intent(context, RideForegroundService::class.java))
            } catch (_: Exception) {
            }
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
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val locationOn = lm != null && LocationManagerCompat.isLocationEnabled(lm)
            if (hasBt) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if ((hasFine || hasCoarse) && locationOn) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            return type
        }
    }
}
