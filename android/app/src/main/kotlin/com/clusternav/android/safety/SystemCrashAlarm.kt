package com.clusternav.android.safety

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.UUID

class SystemCrashAlarm(context: Context) : CrashAlarmClient {
    private val appContext = context.applicationContext
    private var track: AudioTrack? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var active = false

    override fun start() {
        if (active) return
        active = true
        ensureTts()
        try {
            val pcm = CrashAlarmTone.pcmSamples()
            val bytes = pcm.size * 2
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(CrashAlarmTone.SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(bytes)
                .build().apply {
                    write(pcm, 0, pcm.size)
                }
        } catch (_: Exception) {
            track = null
        }
        pulse()
    }

    override fun pulse() {
        vibrate()
        try {
            val t = track ?: return
            t.stop()
            t.reloadStaticData()
            t.play()
        } catch (_: Exception) {
        }
    }

    override fun announce(english: String, spanish: String) {
        ensureTts()
        val engine = tts ?: return
        if (!ttsReady || engine.isSpeaking) return
        val isSpanish = Locale.getDefault().language.startsWith("es", ignoreCase = true)
        try {
            engine.language = if (isSpanish) Locale.forLanguageTag("es-ES") else Locale.UK
            engine.speak(
                if (isSpanish) spanish else english,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "crash-${UUID.randomUUID()}"
            )
        } catch (_: Exception) {
        }
    }

    override fun stop() {
        active = false
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        try {
            track?.stop()
            track?.release()
        } catch (_: Exception) {
        }
        track = null
    }

    private fun ensureTts() {
        if (tts != null) return
        try {
            tts = TextToSpeech(appContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }
}
