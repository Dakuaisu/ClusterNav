package com.clusternav.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.media.AudioFormat
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.guidance.SpeechLanguage
import com.clusternav.core.guidance.VoicePrompt
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.guidance.secondsDouble
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

data class InstalledVoiceInfo(
    val name: String,
    val languageTag: String,
    val displayLabel: String,
    val isSpanish: Boolean
)

class AndroidVoiceGuide(
    private val context: Context,
    private val clock: RideClock,
    var speechSink: ((text: String, interrupt: Boolean) -> Unit)? = null,
    var stopSink: (() -> Unit)? = null
) : TextToSpeech.OnInitListener {
    var previewVoiceSink: ((voiceName: String?, languageCode: String, text: String) -> Unit)? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val chimeExecutor = Executors.newSingleThreadExecutor()
    private var planner = VoicePromptPlanner()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var focusRequest: AudioFocusRequest? = null
    private var lastSpokeAt: com.clusternav.core.domain.MonotonicInstant? = null
    private var lastBendSpokeAt: com.clusternav.core.domain.MonotonicInstant? = null
    private var lastBendAlong: Double? = null
    private var pendingResumeSnapshot: NavigationSnapshot? = null

    private var enabled = true
    private var eligible = false
    private var allowSpeakerFallback = true
    private var selectedVoiceName: String? = null
    private var selectedLanguageCode: String? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var speakingTurn = false
    @Volatile
    private var restoreVoiceAfterUtteranceId: String? = null

    private val _heldReason = MutableStateFlow<Pair<String, Boolean>?>(null)
    val heldReason: StateFlow<Pair<String, Boolean>?> = _heldReason.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<InstalledVoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<InstalledVoiceInfo>> = _availableVoices.asStateFlow()

    val currentLanguage: SpeechLanguage
        get() = SpeechLanguage.fromCode(selectedLanguageCode ?: Locale.getDefault().language)

    init {
        tts = try {
            TextToSpeech(context.applicationContext, this)
        } catch (_: Exception) {
            null
        }
        registerAudioDeviceCallback()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }
        ready = true
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && utteranceId == restoreVoiceAfterUtteranceId) {
                    restoreVoiceAfterUtteranceId = null
                    applyVoiceSelection()
                }
                abandonFocus()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null && utteranceId == restoreVoiceAfterUtteranceId) {
                    restoreVoiceAfterUtteranceId = null
                    applyVoiceSelection()
                }
                abandonFocus()
            }
        })
        refreshVoices()
        applyVoiceSelection()
    }

    fun configure(
        enabled: Boolean,
        style: VoiceStyle,
        voiceName: String?,
        languageCode: String?,
        allowSpeakerFallback: Boolean
    ) {
        this.enabled = enabled
        this.planner.style = style
        this.selectedVoiceName = voiceName
        this.selectedLanguageCode = languageCode
        this.planner.language = SpeechLanguage.fromCode(languageCode ?: Locale.getDefault().language)
        this.allowSpeakerFallback = allowSpeakerFallback
        if (ready) applyVoiceSelection()
        if (!enabled) {
            _heldReason.value = null
            stopSpeaking()
        }
    }

    fun refreshVoices() {
        if (!ready) return
        val engine = tts ?: return
        val voices = try {
            engine.voices.orEmpty()
        } catch (_: Exception) {
            emptySet()
        }
        _availableVoices.value = voices
            .filter { v ->
                val lang = v.locale.language.lowercase(Locale.ROOT)
                (lang == "en" || lang == "es") && !v.isNetworkConnectionRequired
            }
            .sortedWith(compareBy<Voice> { it.locale.language }.thenBy { it.locale.country }.thenBy { it.name })
            .map { v ->
                val display = "${v.locale.displayLanguage} (${v.locale.displayCountry.ifBlank { v.locale.language }}) · ${v.name}"
                InstalledVoiceInfo(
                    name = v.name,
                    languageTag = v.locale.toLanguageTag(),
                    displayLabel = display,
                    isSpanish = v.locale.language.equals("es", ignoreCase = true)
                )
            }
    }

    fun setEligible(on: Boolean) {
        eligible = on
        if (!on) {
            pendingResumeSnapshot = null
            if (speakingTurn) {
                speakingTurn = false
                stopSpeaking()
            }
        }
    }

    fun handleSnapshot(snapshot: NavigationSnapshot, eligible: Boolean = this.eligible) {
        this.eligible = eligible
        if (!eligible && snapshot.state == com.clusternav.core.domain.NavigationState.Active) {
            pendingResumeSnapshot = null
            if (speakingTurn) {
                speakingTurn = false
                stopSpeaking()
            }
            return
        }
        if (!enabled) return
        val prompt = planner.next(snapshot) ?: return
        if (audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_RINGTONE) {
            pendingResumeSnapshot = snapshot
            _heldReason.value = "Voice paused during a call." to false
            return
        }
        pendingResumeSnapshot = null
        speakPrompt(prompt)
    }

    fun handleSharpBend(bend: SharpBend) {
        if (!enabled || !bend.isHeavy) return
        val now = clock.now
        if (lastBendAlong == bend.along) return
        val prev = lastBendSpokeAt
        if (prev != null && (now - prev) < 20.seconds) return
        lastBendAlong = bend.along
        lastBendSpokeAt = now
        val text = if (currentLanguage == SpeechLanguage.SPANISH) {
            when {
                bend.isHairpin && bend.isLeft -> "Curva cerrada a la izquierda adelante."
                bend.isHairpin -> "Curva cerrada a la derecha adelante."
                bend.isLeft -> "Curva pronunciada a la izquierda adelante."
                else -> "Curva pronunciada a la derecha adelante."
            }
        } else {
            when {
                bend.isHairpin && bend.isLeft -> "Hairpin left ahead."
                bend.isHairpin -> "Hairpin right ahead."
                bend.isLeft -> "Sharp left bend ahead."
                else -> "Sharp right bend ahead."
            }
        }
        speak(text, interrupt = false)
    }

    fun speakLine(english: String, spanish: String, interrupt: Boolean = false) {
        if (!enabled) return
        speak(if (currentLanguage == SpeechLanguage.SPANISH) spanish else english, interrupt = interrupt)
    }

    fun repeat(snapshot: NavigationSnapshot, eligible: Boolean = this.eligible): Boolean {
        if (!enabled || !eligible || _heldReason.value?.second == true) return false
        val text = planner.repeatPrompt(snapshot) ?: return false
        speakingTurn = true
        speak(text, interrupt = true)
        return true
    }

    fun preview(text: String) {
        speakingTurn = false
        speak(text, interrupt = true)
    }

    fun previewVoice(voiceName: String?, languageCode: String, text: String) {
        speakingTurn = false
        val sink = previewVoiceSink
        if (sink != null) {
            sink(voiceName, languageCode, text)
            return
        }
        val speech = speechSink
        if (speech != null) {
            speech(text, true)
            return
        }
        if (!ready) return
        val engine = tts ?: return
        if (!requestFocus()) return
        val chosen = voiceName?.let { wanted ->
            try {
                engine.voices?.firstOrNull { it.name == wanted }
            } catch (_: Exception) {
                null
            }
        }
        if (chosen != null) {
            engine.voice = chosen
        } else {
            val locale = Locale.forLanguageTag(languageCode)
            engine.language = if (locale.language.equals("es", ignoreCase = true)) locale else Locale.UK
        }
        val utteranceId = UUID.randomUUID().toString()
        restoreVoiceAfterUtteranceId = utteranceId
        try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (_: Exception) {
            restoreVoiceAfterUtteranceId = null
            applyVoiceSelection()
            abandonFocus()
        }
    }

    internal fun setAvailableVoicesForTest(voices: List<InstalledVoiceInfo>) {
        _availableVoices.value = voices
    }

    fun allowSpeakerNow() {
        allowSpeakerFallback = true
        _heldReason.value = null
        if (!eligible) {
            pendingResumeSnapshot = null
            return
        }
        pendingResumeSnapshot?.let { snap ->
            pendingResumeSnapshot = null
            planner.resumePrompt(snap)?.let {
                speakingTurn = true
                speak(it, interrupt = true)
            }
        }
    }

    fun checkCallEnded(latestSnapshot: NavigationSnapshot?, eligible: Boolean = this.eligible) {
        if (pendingResumeSnapshot == null) return
        if (audioManager.mode != AudioManager.MODE_IN_CALL && audioManager.mode != AudioManager.MODE_RINGTONE) {
            pendingResumeSnapshot = null
            _heldReason.value = null
            if (enabled && eligible && latestSnapshot != null) {
                planner.resumePrompt(latestSnapshot)?.let {
                    speakingTurn = true
                    speak(it, interrupt = true)
                }
            }
        }
    }

    fun newRoute() {
        planner = VoicePromptPlanner(style = planner.style, language = planner.language)
        pendingResumeSnapshot = null
        lastBendAlong = null
        lastBendSpokeAt = null
        speakingTurn = false
        stopSpeaking()
    }

    fun stopSpeaking() {
        speakingTurn = false
        val sink = stopSink
        if (sink != null) {
            sink()
            return
        }
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        abandonFocus()
    }

    fun shutdown() {
        stopSpeaking()
        audioDeviceCallback?.let {
            try {
                audioManager.unregisterAudioDeviceCallback(it)
            } catch (_: Exception) {
            }
        }
        audioDeviceCallback = null
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        chimeExecutor.shutdownNow()
    }

    private fun speakPrompt(prompt: VoicePrompt) {
        speakingTurn = prompt.priority == VoicePrompt.Priority.TURN
        speak(prompt.text, interrupt = prompt.priority == VoicePrompt.Priority.STATUS)
    }

    private fun speak(text: String, interrupt: Boolean) {
        val sink = speechSink
        if (sink != null) {
            sink(text, interrupt)
            return
        }
        if (!ready) return
        if (restoreVoiceAfterUtteranceId != null) {
            restoreVoiceAfterUtteranceId = null
            applyVoiceSelection()
        }
        val hasHeadset = hasExternalAudioOutput()
        if (!hasHeadset && !allowSpeakerFallback) {
            _heldReason.value = "Voice paused because no headset is connected." to true
            return
        }
        _heldReason.value = null
        val engine = tts ?: return
        if (!requestFocus()) return
        val now = clock.now
        val needsChime = lastSpokeAt == null || (now - lastSpokeAt!!).secondsDouble >= 3.0
        lastSpokeAt = now
        if (needsChime) {
            chimeExecutor.execute {
                playWakeChime()
                try {
                    engine.speak(
                        text,
                        if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                        null,
                        UUID.randomUUID().toString()
                    )
                } catch (_: Exception) {
                    abandonFocus()
                }
            }
        } else {
            try {
                engine.speak(
                    text,
                    if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                    null,
                    UUID.randomUUID().toString()
                )
            } catch (_: Exception) {
                abandonFocus()
            }
        }
    }

    private fun applyVoiceSelection() {
        val engine = tts ?: return
        val voice = selectedVoiceName?.let { wanted ->
            try {
                engine.voices?.firstOrNull { it.name == wanted }
            } catch (_: Exception) {
                null
            }
        }
        if (voice != null) {
            engine.voice = voice
            planner.language = SpeechLanguage.fromCode(voice.locale.language)
        } else {
            val locale = selectedLanguageCode?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
            engine.language = if (locale.language.equals("es", ignoreCase = true)) locale else Locale.UK
            planner.language = SpeechLanguage.fromCode(locale.language)
        }
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    private fun hasExternalAudioOutput(): Boolean {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any { info ->
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                info.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private fun registerAudioDeviceCallback() {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (!hasExternalAudioOutput() && !allowSpeakerFallback) {
                    _heldReason.value = "Headset disconnected. Allow speaker to keep hearing turns." to true
                }
            }

            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (hasExternalAudioOutput()) {
                    _heldReason.value = null
                }
            }
        }
        audioDeviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, null)
    }

    private fun requestFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        stopSpeaking()
                    }
                }
                .build()
        } else {
            null
        }
        focusRequest = req
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            true
        }
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
        focusRequest = null
    }

    private fun playWakeChime() {
        val sampleRate = 24_000
        val durationSec = 0.085
        val count = (sampleRate * durationSec).toInt()
        val pcm = ShortArray(count)
        for (i in 0 until count) {
            val env = 0.5 * (1.0 - cos(2.0 * PI * i / (count - 1).coerceAtLeast(1)))
            val sample = sin(2.0 * PI * 880.0 * i / sampleRate) * env * 0.25
            pcm[i] = (sample * Short.MAX_VALUE).toInt().toShort()
        }
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(95L)
            track.stop()
            track.release()
        } catch (_: Exception) {
        }
    }
}
