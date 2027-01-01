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

internal interface AlarmTts {
    val isSpeaking: Boolean
    fun setAudioAttributes(attrs: AudioAttributes)
    fun setLanguage(locale: Locale)
    fun speak(text: String, queueMode: Int, params: Bundle?, utteranceId: String): Int
    fun stop()
    fun shutdown()
}

private class AndroidAlarmTts(private val tts: TextToSpeech) : AlarmTts {
    override val isSpeaking: Boolean get() = tts.isSpeaking
    override fun setAudioAttributes(attrs: AudioAttributes) { tts.setAudioAttributes(attrs) }
    override fun setLanguage(locale: Locale) { tts.language = locale }
    override fun speak(text: String, queueMode: Int, params: Bundle?, utteranceId: String): Int =
        tts.speak(text, queueMode, params, utteranceId)
    override fun stop() { tts.stop() }
    override fun shutdown() { tts.shutdown() }
}

class SystemCrashAlarm internal constructor(
    context: Context,
    private val ttsFactory: (Context, TextToSpeech.OnInitListener) -> AlarmTts
) : CrashAlarmClient {
    constructor(context: Context) : this(
        context = context,
        ttsFactory = { ctx, listener -> AndroidAlarmTts(TextToSpeech(ctx, listener)) }
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()
    private var track: AudioTrack? = null
    private var tts: AlarmTts? = null
    private var ttsReady = false
    private var pendingAnnouncement: Pair<String, String>? = null
    private var focusRequest: AudioFocusRequest? = null
    private var alarmGeneration = 0L
    @Volatile
    private var active = false

    private val alarmSpeechAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun start() {
        val gen = synchronized(lock) {
            if (active) return
            active = true
            alarmGeneration += 1
            alarmGeneration
        }
        requestFocus()
        ensureTts()
        val createdTrack = try {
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
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(bytes)
                .build().apply {
                    write(pcm, 0, pcm.size)
                }
        } catch (_: Exception) {
            null
        }
        val shouldRelease = synchronized(lock) {
            if (!active || alarmGeneration != gen) {
                true
            } else {
                track = createdTrack
                false
            }
        }
        if (shouldRelease) {
            runCatching { createdTrack?.release() }
            return
        }
        pulse()
    }

    override fun pulse() {
        vibrate()
        try {
            val t = synchronized(lock) { track } ?: return
            t.stop()
            t.reloadStaticData()
            t.play()
        } catch (_: Exception) {
        }
    }

    override fun announce(english: String, spanish: String) {
        ensureTts()
        val engine: AlarmTts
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

    private fun speakNow(engine: AlarmTts, english: String, spanish: String) {
        val isSpanish = Locale.getDefault().language.startsWith("es", ignoreCase = true)
        try {
            if (engine.isSpeaking) return
            engine.setAudioAttributes(alarmSpeechAttrs)
            engine.setLanguage(if (isSpanish) Locale.forLanguageTag("es-ES") else Locale.UK)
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
        val engineToClose: AlarmTts?
        val trackToClose: AudioTrack?
        synchronized(lock) {
            active = false
            alarmGeneration += 1
            pendingAnnouncement = null
            ttsReady = false
            engineToClose = tts
            tts = null
            trackToClose = track
            track = null
        }
        try {
            engineToClose?.stop()
            engineToClose?.shutdown()
        } catch (_: Exception) {
        }
        try {
            trackToClose?.stop()
            trackToClose?.release()
        } catch (_: Exception) {
        }
        abandonFocus()
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        val (gen, req) = synchronized(lock) {
            if (!active || focusRequest != null) return
            val built = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(alarmSpeechAttrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
            alarmGeneration to built
        }
        val granted = try {
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: Exception) {
            false
        }
        if (!granted) return
        val keep = synchronized(lock) {
            if (active && alarmGeneration == gen && focusRequest == null) {
                focusRequest = req
                true
            } else {
                false
            }
        }
        if (!keep) {
            try {
                am.abandonAudioFocusRequest(req)
            } catch (_: Exception) {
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
        val gen = synchronized(lock) {
            if (!active || tts != null) return
            alarmGeneration
        }
        try {
            var createdRef: AlarmTts? = null
            var earlyInitStatus: Int? = null
            val created = ttsFactory(appContext) { status ->
                val ok = status == TextToSpeech.SUCCESS
                val pending: Pair<String, String>?
                val readyEngine: AlarmTts?
                synchronized(lock) {
                    val local = createdRef
                    if (local == null) {
                        // Callback fired synchronously before ttsFactory returned.
                        earlyInitStatus = status
                        pending = null
                        readyEngine = null
                    } else {
                        val current = tts
                        if (!active || alarmGeneration != gen || current == null || current !== local) {
                            pending = null
                            readyEngine = null
                        } else {
                            ttsReady = ok
                            pending = if (ok) pendingAnnouncement.also { pendingAnnouncement = null } else null
                            readyEngine = if (ok) current else null
                        }
                    }
                }
                if (readyEngine != null && pending != null) {
                    speakNow(readyEngine, pending.first, pending.second)
                }
            }
            val shutDownImmediately: Boolean
            val pending: Pair<String, String>?
            synchronized(lock) {
                createdRef = created
                if (!active || alarmGeneration != gen || tts != null) {
                    shutDownImmediately = true
                    pending = null
                } else {
                    tts = created
                    shutDownImmediately = false
                    val early = earlyInitStatus
                    if (early != null) {
                        val ok = early == TextToSpeech.SUCCESS
                        ttsReady = ok
                        pending = if (ok) pendingAnnouncement.also { pendingAnnouncement = null } else null
                    } else {
                        pending = null
                    }
                }
            }
            if (shutDownImmediately) {
                runCatching { created.shutdown() }
            } else if (pending != null) {
                speakNow(created, pending.first, pending.second)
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
