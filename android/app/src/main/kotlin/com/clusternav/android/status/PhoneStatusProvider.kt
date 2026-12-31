package com.clusternav.android.status

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import com.clusternav.core.domain.RideClock
import com.clusternav.core.protocol.GeneralStatusFields
import com.clusternav.core.session.PhoneStatus
import com.clusternav.core.session.SessionCoordinator
import kotlin.time.Duration.Companion.seconds

class PhoneStatusProvider(
    private val context: Context,
    private val clock: RideClock,
    private val coordinator: SessionCoordinator
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var firstRingAt: com.clusternav.core.domain.MonotonicInstant? = null

    fun refresh() {
        val batteryBars = readBatteryBars()
        val volume = readVolumeNibble()
        val signal = readNetworkBars()
        val phoneModel = Build.MODEL?.take(24) ?: "Android"
        coordinator.phoneStatus = PhoneStatus(
            volume = volume,
            batteryBars = batteryBars,
            signal = signal,
            phoneModel = phoneModel,
            rawOverrides = coordinator.phoneStatus.rawOverrides
        )

        // Uses AudioManager mode so no sensitive phone-state permission is needed.
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        val inCallOrRing = mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
        if (inCallOrRing) {
            if (firstRingAt == null) firstRingAt = clock.now
            coordinator.setStatusPaused("call", true)
        } else {
            val ringStart = firstRingAt
            if (ringStart != null && (clock.now - ringStart) < 15.seconds) {
                coordinator.setStatusPaused("call", true)
            } else {
                firstRingAt = null
                coordinator.setStatusPaused("call", false)
            }
        }
    }

    private fun readBatteryBars(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 3
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return 3
        return GeneralStatusFields.batteryBars(level.toDouble() / scale.toDouble())
    }

    private fun readVolumeNibble(): Int {
        val am = audioManager ?: return 5
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return ((current * 15) / max).coerceIn(0, 15)
    }

    private fun readNetworkBars(): Int {
        val cm = connectivityManager ?: return 0
        val network = cm.activeNetwork ?: return 0
        val caps = cm.getNetworkCapabilities(network) ?: return 0
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 4
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 4
            else -> 2
        }
    }
}
