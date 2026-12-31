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
import java.util.concurrent.Future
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

internal interface SpeechBackend {
    val isReady: Boolean
    val isInCallOrRingtone: Boolean
    fun hasExternalOutput(): Boolean
    fun requestAudioFocus(): Boolean
    fun abandonAudioFocus()
    fun playChime(isCancelled: () -> Boolean)
    fun speakEngine(text: String, queueMode: Int, utteranceId: String): Boolean
    fun stopEngine()
    fun setOnUtteranceProgressListener(listener: UtteranceProgressListener)
    fun voices(): Set<Voice>
    fun setVoice(voice: Voice)
    fun setLanguage(locale: Locale)
    fun setAudioAttributes(attrs: AudioAttributes)
    fun shutdown()
}

class AndroidVoiceGuide internal constructor(
    private val context: Context,
    private val clock: RideClock,
    var speechSink: ((text: String, interrupt: Boolean) -> Unit)? = null,
    var stopSink: (() -> Unit)? = null,
    private val backendOverride: SpeechBackend? = null
) : TextToSpeech.OnInitListener {
    constructor(
        context: Context,
        clock: RideClock,
        speechSink: ((text: String, interrupt: Boolean) -> Unit)? = null,
        stopSink: (() -> Unit)? = null
    ) : this(context, clock, speechSink, stopSink, null)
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
    private val stateLock = Any()
    private var speechGeneration = 0L
    private var routeGeneration = 0L
    private var pendingChimeFuture: Future<*>? = null
    private var pendingChimeCount = 0
    private val activeUtteranceIds = HashSet<String>()
    private var pendingOrSpeakingTurn = false
    private var isShutDown = false
    @Volatile
    private var restoreVoiceAfterUtteranceId: String? = null

    private val _heldReason = MutableStateFlow<Pair<String, Boolean>?>(null)
    val heldReason: StateFlow<Pair<String, Boolean>?> = _heldReason.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<InstalledVoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<InstalledVoiceInfo>> = _availableVoices.asStateFlow()

    val currentLanguage: SpeechLanguage
        get() = SpeechLanguage.fromCode(selectedLanguageCode ?: Locale.getDefault().language)

    init {
        if (backendOverride != null) {
            ready = backendOverride.isReady
            backendOverride.setOnUtteranceProgressListener(utteranceListener())
        } else {
            tts = try {
                TextToSpeech(context.applicationContext, this)
            } catch (_: Exception) {
                null
            }
            registerAudioDeviceCallback()
        }
    }

    private fun utteranceListener() = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) = onUtteranceFinished(utteranceId)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = onUtteranceFinished(utteranceId)

        override fun onStop(utteranceId: String?, interrupted: Boolean) = onUtteranceFinished(utteranceId)
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        if (utteranceId != null && utteranceId == restoreVoiceAfterUtteranceId) {
            restoreVoiceAfterUtteranceId = null
            applyVoiceSelection()
        }
        val shouldAbandon = synchronized(stateLock) {
            if (utteranceId != null) {
                activeUtteranceIds.remove(utteranceId)
            } else {
                activeUtteranceIds.clear()
            }
            if (activeUtteranceIds.isEmpty()) pendingOrSpeakingTurn = false
            activeUtteranceIds.isEmpty() && pendingChimeCount == 0
        }
        if (shouldAbandon) {
            abandonFocus()
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }
        ready = true
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(utteranceListener())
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
        val sorted = voices
            .filter { v ->
                val lang = v.locale.language.lowercase(Locale.ROOT)
                (lang == "en" || lang == "es") && !v.isNetworkConnectionRequired
            }
            .sortedWith(compareBy<Voice> { it.locale.language }.thenBy { it.locale.country }.thenBy { it.name })
        val seenCounts = HashMap<String, Int>()
        _availableVoices.value = sorted.map { v ->
            val country = v.locale.displayCountry.ifBlank { v.locale.language.uppercase(Locale.ROOT) }
            val base = "${v.locale.displayLanguage} ($country)"
            val index = (seenCounts[base] ?: 0) + 1
            seenCounts[base] = index
            val quality = if (v.quality >= Voice.QUALITY_HIGH) "High quality" else "Standard"
            val display = if (index == 1) "$base · $quality" else "$base · Voice $index ($quality)"
            InstalledVoiceInfo(
                name = v.name,
                languageTag = v.locale.toLanguageTag(),
                displayLabel = display,
                isSpanish = v.locale.language.equals("es", ignoreCase = true)
            )
        }
    }

    fun setEligible(on: Boolean) {
        val shouldStop = synchronized(stateLock) {
            eligible = on
            if (!on) {
                pendingResumeSnapshot = null
                pendingOrSpeakingTurn
            } else {
                false
            }
        }
        if (shouldStop) {
            stopSpeaking()
        }
    }

    fun handleSnapshot(snapshot: NavigationSnapshot, eligible: Boolean = this.eligible) {
        val shouldStop = synchronized(stateLock) {
            this.eligible = eligible
            if (!eligible && snapshot.state == com.clusternav.core.domain.NavigationState.Active) {
                pendingResumeSnapshot = null
                pendingOrSpeakingTurn
            } else {
                false
            }
        }
        if (!eligible && snapshot.state == com.clusternav.core.domain.NavigationState.Active) {
            if (shouldStop) stopSpeaking()
            return
        }
        if (!enabled) return
        val prompt = planner.next(snapshot) ?: return
        val inCall = backendOverride?.isInCallOrRingtone
            ?: (audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_RINGTONE)
        if (inCall) {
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
        speak(text, interrupt = true, isTurn = true)
        return true
    }

    fun preview(text: String) {
        speak(text, interrupt = true, isTurn = false, isPreview = true)
    }

    fun previewVoice(voiceName: String?, languageCode: String, text: String) {
        synchronized(stateLock) { pendingOrSpeakingTurn = false }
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
                speak(it, interrupt = true, isTurn = true)
            }
        }
    }

    fun checkCallEnded(latestSnapshot: NavigationSnapshot?, eligible: Boolean = this.eligible) {
        if (pendingResumeSnapshot == null) return
        val inCall = backendOverride?.isInCallOrRingtone
            ?: (audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_RINGTONE)
        if (!inCall) {
            pendingResumeSnapshot = null
            _heldReason.value = null
            if (enabled && eligible && latestSnapshot != null) {
                planner.resumePrompt(latestSnapshot)?.let {
                    speak(it, interrupt = true, isTurn = true)
                }
            }
        }
    }

    fun newRoute() {
        planner = VoicePromptPlanner(style = planner.style, language = planner.language)
        pendingResumeSnapshot = null
        lastBendAlong = null
        lastBendSpokeAt = null
        synchronized(stateLock) {
            routeGeneration += 1L
        }
        stopSpeaking()
    }

    fun stopSpeaking() {
        val futureToCancel: Future<*>?
        synchronized(stateLock) {
            speechGeneration += 1L
            futureToCancel = pendingChimeFuture
            pendingChimeFuture = null
            pendingChimeCount = 0
            activeUtteranceIds.clear()
            pendingOrSpeakingTurn = false
        }
        futureToCancel?.cancel(true)
        val sink = stopSink
        if (sink != null) {
            sink()
            return
        }
        try {
            backendOverride?.stopEngine() ?: tts?.stop()
        } catch (_: Exception) {
        }
        abandonFocus()
    }

    fun shutdown() {
        synchronized(stateLock) {
            isShutDown = true
        }
        stopSpeaking()
        audioDeviceCallback?.let {
            try {
                audioManager.unregisterAudioDeviceCallback(it)
            } catch (_: Exception) {
            }
        }
        audioDeviceCallback = null
        if (backendOverride != null) {
            backendOverride.shutdown()
        } else {
            try {
                tts?.shutdown()
            } catch (_: Exception) {
            }
            tts = null
        }
        chimeExecutor.shutdownNow()
    }

    private fun speakPrompt(prompt: VoicePrompt) {
        val isTurn = prompt.priority == VoicePrompt.Priority.TURN
        speak(prompt.text, interrupt = prompt.priority == VoicePrompt.Priority.STATUS, isTurn = isTurn)
    }

    private fun speak(text: String, interrupt: Boolean, isTurn: Boolean = false, isPreview: Boolean = false) {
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
        if (!isPreview) {
            val hasHeadset = backendOverride?.hasExternalOutput() ?: hasExternalAudioOutput()
            if (!hasHeadset && !allowSpeakerFallback) {
                _heldReason.value = "Voice paused because no headset is connected." to true
                return
            }
            _heldReason.value = null
        }
        if (backendOverride == null && tts == null) return
        val futureToCancel: Future<*>?
        val gen: Long
        val routeGen: Long
        synchronized(stateLock) {
            if (isShutDown) return
            if (interrupt) {
                speechGeneration += 1L
                futureToCancel = pendingChimeFuture
                pendingChimeFuture = null
                pendingChimeCount = 0
                activeUtteranceIds.clear()
                pendingOrSpeakingTurn = isTurn
            } else {
                futureToCancel = null
                if (isTurn) pendingOrSpeakingTurn = true
            }
            gen = speechGeneration
            routeGen = routeGeneration
        }
        futureToCancel?.cancel(true)
        if (interrupt) {
            runCatching { backendOverride?.stopEngine() ?: tts?.stop() }
        }
        if (!(backendOverride?.requestAudioFocus() ?: requestFocus())) return
        val now = clock.now
        val needsChime = lastSpokeAt == null || (now - lastSpokeAt!!).secondsDouble >= 3.0
        lastSpokeAt = now
        val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val utteranceId = UUID.randomUUID().toString()

        fun isStillValid(): Boolean = synchronized(stateLock) {
            !isShutDown &&
                speechGeneration == gen &&
                (isPreview || (enabled && routeGeneration == routeGen)) &&
                (!isTurn || eligible)
        }

        if (needsChime) {
            synchronized(stateLock) {
                pendingChimeCount += 1
            }
            val submitted = try {
                chimeExecutor.submit {
                    try {
                        if (backendOverride != null) {
                            backendOverride.playChime { !isStillValid() }
                        } else {
                            playWakeChime { !isStillValid() }
                        }
                        val shouldAbandon: Boolean
                        val proceed = synchronized(stateLock) {
                            pendingChimeCount = (pendingChimeCount - 1).coerceAtLeast(0)
                            val ok = !isShutDown &&
                                speechGeneration == gen &&
                                (isPreview || (enabled && routeGeneration == routeGen)) &&
                                (!isTurn || eligible)
                            if (ok) {
                                activeUtteranceIds.add(utteranceId)
                                if (isTurn) pendingOrSpeakingTurn = true
                            }
                            shouldAbandon = !ok && activeUtteranceIds.isEmpty() && pendingChimeCount == 0
                            ok
                        }
                        if (!proceed) {
                            if (shouldAbandon) abandonFocus()
                            return@submit
                        }
                        val okSpeak = try {
                            if (backendOverride != null) {
                                backendOverride.speakEngine(text, queueMode, utteranceId)
                            } else {
                                tts?.speak(text, queueMode, null, utteranceId) == TextToSpeech.SUCCESS
                            }
                        } catch (_: Exception) {
                            false
                        }
                        if (!okSpeak) {
                            val abandonNow = synchronized(stateLock) {
                                activeUtteranceIds.remove(utteranceId)
                                if (activeUtteranceIds.isEmpty()) pendingOrSpeakingTurn = false
                                activeUtteranceIds.isEmpty() && pendingChimeCount == 0
                            }
                            if (abandonNow) abandonFocus()
                        }
                    } finally {
                        synchronized(stateLock) {
                            if (pendingChimeFuture != null && speechGeneration == gen) {
                                pendingChimeFuture = null
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                val abandonNow = synchronized(stateLock) {
                    pendingChimeCount = (pendingChimeCount - 1).coerceAtLeast(0)
                    activeUtteranceIds.isEmpty() && pendingChimeCount == 0
                }
                if (abandonNow) abandonFocus()
                null
            }
            if (submitted != null) {
                synchronized(stateLock) {
                    if (speechGeneration == gen) pendingChimeFuture = submitted
                }
            }
        } else {
            val proceed = synchronized(stateLock) {
                val ok = !isShutDown &&
                    speechGeneration == gen &&
                    (isPreview || (enabled && routeGeneration == routeGen)) &&
                    (!isTurn || eligible)
                if (ok) {
                    activeUtteranceIds.add(utteranceId)
                    if (isTurn) pendingOrSpeakingTurn = true
                }
                ok
            }
            if (!proceed) return
            val okSpeak = try {
                if (backendOverride != null) {
                    backendOverride.speakEngine(text, queueMode, utteranceId)
                } else {
                    tts?.speak(text, queueMode, null, utteranceId) == TextToSpeech.SUCCESS
                }
            } catch (_: Exception) {
                false
            }
            if (!okSpeak) {
                val abandonNow = synchronized(stateLock) {
                    activeUtteranceIds.remove(utteranceId)
                    if (activeUtteranceIds.isEmpty()) pendingOrSpeakingTurn = false
                    activeUtteranceIds.isEmpty() && pendingChimeCount == 0
                }
                if (abandonNow) abandonFocus()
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
        if (backendOverride != null) {
            backendOverride.abandonAudioFocus()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
        focusRequest = null
    }

    private fun playWakeChime(isCancelled: () -> Boolean = { false }) {
        if (isCancelled()) return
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
            var slept = 0L
            while (slept < 95L && !isCancelled()) {
                Thread.sleep(15L)
                slept += 15L
            }
            track.stop()
            track.release()
        } catch (_: Exception) {
        }
    }
}
