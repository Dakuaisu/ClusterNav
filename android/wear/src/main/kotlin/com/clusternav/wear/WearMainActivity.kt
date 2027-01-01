package com.clusternav.wear

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import com.clusternav.core.watch.WatchSnapshot
import kotlinx.coroutines.launch

internal class AmbientExpiryScheduler(
    private val alarmManager: AlarmManager?,
    private val handler: Handler,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onExpired: () -> Unit
) {
    private val listener = AlarmManager.OnAlarmListener {
        onExpired()
    }

    fun update(isAmbient: Boolean, snapshot: WatchSnapshot?) {
        cancel()
        if (!isAmbient) return
        val now = nowMs()
        val expiryAt = nextAmbientExpiryAtMs(snapshot, now) ?: return
        val triggerAtMs = maxOf(expiryAt, now + 1L)
        alarmManager?.set(
            AlarmManager.RTC_WAKEUP,
            triggerAtMs,
            "clusternav.ambient.expiry",
            listener,
            handler
        )
    }

    fun cancel() {
        alarmManager?.cancel(listener)
    }
}

class WearMainActivity : ComponentActivity() {
    private lateinit var model: WearCompanionModel
    private var isAmbient by mutableStateOf(false)
    private var burnInProtection by mutableStateOf(false)
    private var ambientTick by mutableIntStateOf(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val expiryScheduler by lazy {
        AmbientExpiryScheduler(
            alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager,
            handler = mainHandler,
            onExpired = {
                if (isAmbient) {
                    ambientTick += 1
                    scheduleAmbientExpiryAlarm()
                }
            }
        )
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    private val ambientObserver = AmbientLifecycleObserver(
        this,
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                enterAmbient(ambientDetails.burnInProtectionRequired)
            }

            override fun onUpdateAmbient() {
                ambientTick += 1
                scheduleAmbientExpiryAlarm()
            }

            override fun onExitAmbient() {
                exitAmbient()
            }
        }
    )

    private fun enterAmbient(burnIn: Boolean) {
        isAmbient = true
        burnInProtection = burnIn
        scheduleAmbientExpiryAlarm()
    }

    private fun exitAmbient() {
        isAmbient = false
        burnInProtection = false
        expiryScheduler.cancel()
    }

    private fun scheduleAmbientExpiryAlarm() {
        if (!::model.isInitialized) return
        expiryScheduler.update(isAmbient = isAmbient, snapshot = model.snapshot.value)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = (application as WearApplication).container.model
        lifecycle.addObserver(ambientObserver)
        lifecycleScope.launch {
            model.snapshot.collect {
                if (isAmbient) scheduleAmbientExpiryAlarm()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            WearRideScreen(
                model = model,
                isAmbient = isAmbient,
                burnInProtection = burnInProtection,
                ambientTick = ambientTick
            )
        }
    }

    override fun onStart() {
        super.onStart()
        model.navigation.setForeground(true)
    }

    override fun onStop() {
        model.navigation.setForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        expiryScheduler.cancel()
        super.onDestroy()
    }
}
