package com.clusternav.android.safety

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.UUID

class SystemCrashAlarm(context: Context) : CrashAlarmClient {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()
    private var track: AudioTrack? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingAnnouncement: Pair<String, String>? = null
    private var focusRequest: AudioFocusRequest? = null
    @Volatile
    private var active = false

    private val alarmSpeechAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun start() {
        synchronized(lock) {
            if (active) return
            active = true
        }
        requestFocus()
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
        val engine: TextToSpeech
        synchronized(lock) {
            if (!active) return
            val current = tts
            if (current == null || !ttsReady) {
                pendingAnnouncement = english to spanish
                return
            }
            engine = current
        }
        speakNow(engine, english, spanish)
    }

    private fun speakNow(engine: TextToSpeech, english: String, spanish: String) {
        val isSpanish = Locale.getDefault().language.startsWith("es", ignoreCase = true)
        try {
            if (engine.isSpeaking) return
            engine.setAudioAttributes(alarmSpeechAttrs)
            engine.language = if (isSpanish) Locale.forLanguageTag("es-ES") else Locale.UK
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM)
            }
            engine.speak(
                if (isSpanish) spanish else english,
                TextToSpeech.QUEUE_FLUSH,
                params,
                "crash-${UUID.randomUUID()}"
            )
        } catch (_: Exception) {
        }
    }

    override fun stop() {
        val engineToClose: TextToSpeech?
        synchronized(lock) {
            active = false
            pendingAnnouncement = null
            ttsReady = false
            engineToClose = tts
            tts = null
        }
        try {
            engineToClose?.stop()
            engineToClose?.shutdown()
        } catch (_: Exception) {
        }
        try {
            track?.stop()
            track?.release()
        } catch (_: Exception) {
        }
        track = null
        abandonFocus()
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        synchronized(lock) {
            if (focusRequest != null) return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(alarmSpeechAttrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
            if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = req
            }
        }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        val req = synchronized(lock) {
            focusRequest.also { focusRequest = null }
        } ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    private fun ensureTts() {
        synchronized(lock) {
            if (tts != null) return
        }
        try {
            var createdRef: TextToSpeech? = null
            val created = TextToSpeech(appContext) { status ->
                val ok = status == TextToSpeech.SUCCESS
                val pending: Pair<String, String>?
                val readyEngine: TextToSpeech?
                synchronized(lock) {
                    val current = tts
                    if (!active || current == null || (createdRef != null && current !== createdRef)) {
                        pending = null
                        readyEngine = null
                    } else {
                        ttsReady = ok
                        pending = if (ok) pendingAnnouncement.also { pendingAnnouncement = null } else null
                        readyEngine = if (ok) current else null
                    }
                }
                if (readyEngine != null && pending != null) {
                    speakNow(readyEngine, pending.first, pending.second)
                }
            }
            createdRef = created
            val shutDownImmediately: Boolean
            synchronized(lock) {
                if (!active) {
                    shutDownImmediately = true
                } else {
                    tts = created
                    shutDownImmediately = false
                }
            }
            if (shutDownImmediately) {
                runCatching { created.shutdown() }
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
            } ?: return
            val effect = VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build()
                )
            } else {
                vibrator.vibrate(effect, alarmSpeechAttrs)
            }
        } catch (_: Exception) {
        }
    }
}
