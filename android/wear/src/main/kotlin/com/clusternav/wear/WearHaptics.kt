package com.clusternav.wear

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.clusternav.core.watch.WatchHaptic

interface WearHapticPlayer {
    fun play(haptic: WatchHaptic)
}

class AndroidWearHapticPlayer(context: Context) : WearHapticPlayer {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    override fun play(haptic: WatchHaptic) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val effect = when (haptic) {
            WatchHaptic.LEFT_TURN -> VibrationEffect.createWaveform(longArrayOf(0, 120, 60, 120), -1)
            WatchHaptic.RIGHT_TURN -> VibrationEffect.createWaveform(longArrayOf(0, 260), -1)
            WatchHaptic.MANEUVER -> VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE)
            WatchHaptic.NOTIFICATION -> VibrationEffect.createWaveform(longArrayOf(0, 80, 60, 80), -1)
            WatchHaptic.FAILURE, WatchHaptic.CRASH ->
                VibrationEffect.createWaveform(longArrayOf(0, 350, 100, 350), -1)
            WatchHaptic.SUCCESS -> VibrationEffect.createWaveform(longArrayOf(0, 100, 50, 200), -1)
        }
        try {
            vib.vibrate(effect)
        } catch (_: Exception) {
        }
    }
}
