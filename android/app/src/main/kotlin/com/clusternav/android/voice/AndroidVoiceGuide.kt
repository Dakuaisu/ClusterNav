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
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.HeadsetWake
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.guidance.SpeechLanguage
import com.clusternav.core.guidance.VoicePrompt
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.guidance.secondsDouble
import com.clusternav.core.domain.MonotonicInstant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

enum class VoiceImportance(val level: Int) {
    ROUTINE(0),
    ESSENTIAL(1),
    URGENT(2)
}

object HeadsetChime {
    const val SAMPLE_RATE = 22_050
    const val FREQUENCY_HZ = 880.0
    const val CHIME_SECONDS = 0.15
    const val CHIME_AMPLITUDE = 0.25
    const val SILENT_AMPLITUDE = 0.001

    fun pcmSamples(wake: HeadsetWake, leadMs: Int): ShortArray {
        val seconds = when (wake) {
            HeadsetWake.OFF -> return ShortArray(0)
            HeadsetWake.CHIME -> CHIME_SECONDS
            HeadsetWake.SILENT -> leadMs.coerceAtLeast(1) / 1_000.0
        }
        val amp = if (wake == HeadsetWake.CHIME) CHIME_AMPLITUDE else SILENT_AMPLITUDE
        val count = (SAMPLE_RATE * seconds).toInt().coerceAtLeast(1)
        return ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val window = sin(PI * t / seconds)
            val sample = sin(2.0 * PI * FREQUENCY_HZ * t) * window * window * amp
            (sample * 32_767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    fun wavBytes(wake: HeadsetWake, leadMs: Int): ByteArray {
        val pcm = pcmSamples(wake, leadMs)
        val dataSize = pcm.size * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(SAMPLE_RATE)
        buf.putInt(SAMPLE_RATE * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        pcm.forEach { buf.putShort(it) }
        return buf.array()
    }
}

data class InstalledVoiceInfo(
    val name: String,
    val languageTag: String,
    val displayLabel: String,
    val isSpanish: Boolean
)

internal interface SpeechBackend {
    val isReady: Boolean
    val isInCallOrRingtone: Boolean
    val isHandsFreeOutput: Boolean get() = false
    val outputName: String get() = "Phone speaker"
    fun hasExternalOutput(): Boolean
    fun requestAudioFocus(): Boolean
    fun abandonAudioFocus()
    fun playChime(isCancelled: () -> Boolean)
    fun playWake(wake: HeadsetWake, leadMs: Int, isCancelled: () -> Boolean) = playChime(isCancelled)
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val chimeExecutor = Executors.newSingleThreadExecutor()
    private var planner = VoicePromptPlanner()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var ttsInitStatus: Int? = null
    private val focusLock = Any()
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var lastSpokeAt: com.clusternav.core.domain.MonotonicInstant? = null
    private var lastBendSpokeAt: com.clusternav.core.domain.MonotonicInstant? = null
    private var lastBendAlong: Double? = null
    private var pendingResumeSnapshot: NavigationSnapshot? = null
    private var latestSnapshot: NavigationSnapshot? = null
    private var heldForCall = false

    private var enabled = true
    private var eligible = false
    private var allowSpeakerFallback = true
    private var headsetWake = HeadsetWake.CHIME
    private var headsetWakeLeadMs = HeadsetWake.DEFAULT_LEAD_MS
    private var selectedVoiceName: String? = null
    private var selectedLanguageCode: String? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val stateLock = Any()
    private var speechGeneration = 0L
    private var routeGeneration = 0L
    private var pendingChimeFuture: Future<*>? = null
    private val pendingChimeIds = HashSet<Long>()
    private var nextChimeId = 0L
    private val activeUtteranceIds = HashSet<String>()
    private var pendingSpeakClaims = 0
    private var pendingOrSpeakingTurn = false
    private var activeTurnSequence: Int? = null
    private var heldByInterruption = false
    private var isShutDown = false
    @Volatile
    private var restoreVoiceAfterUtteranceId: String? = null

    private data class QueuedAnnouncement(
        val english: String,
        val spanish: String,
        val aboutRoute: Boolean,
        val importance: VoiceImportance,
        val validUntil: MonotonicInstant?,
        val whileRelevant: (() -> Boolean)?,
        val didStart: (() -> Unit)?
    ) {
        fun isValid(now: MonotonicInstant): Boolean =
            (validUntil == null || now < validUntil) && (whileRelevant?.invoke() ?: true)
    }

    private var waitingAnnouncement: QueuedAnnouncement? = null
    private var isSpeakingAnnouncement = false

    private val _heldReason = MutableStateFlow<Pair<String, Boolean>?>(null)
    val heldReason: StateFlow<Pair<String, Boolean>?> = _heldReason.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<InstalledVoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<InstalledVoiceInfo>> = _availableVoices.asStateFlow()

    private val _outputDescription = MutableStateFlow("Phone speaker")
    val outputDescription: StateFlow<String> = _outputDescription.asStateFlow()

    var isHandsFreeOutput: Boolean = false
        private set

    val currentLanguage: SpeechLanguage
        get() = SpeechLanguage.fromCode(selectedLanguageCode ?: Locale.getDefault().language)

    init {
        if (backendOverride != null) {
            ready = backendOverride.isReady
            backendOverride.setOnUtteranceProgressListener(utteranceListener())
            refreshOutputDescription()
        } else {
            val created = try {
                TextToSpeech(context.applicationContext, this)
            } catch (_: Exception) {
                null
            }
            val completePendingInit: TextToSpeech? = synchronized(stateLock) {
                if (isShutDown) {
                    runCatching { created?.shutdown() }
                    null
                } else {
                    tts = created
                    if (created != null && ttsInitStatus == TextToSpeech.SUCCESS && !ready) {
                        created.setOnUtteranceProgressListener(utteranceListener())
                        ready = true
                        created
                    } else {
                        null
                    }
                }
            }
            if (completePendingInit != null) {
                refreshVoices()
                applyVoiceSelection()
            }
            registerAudioDeviceCallback()
            refreshOutputDescription()
        }
    }

    fun refreshOutputDescription() {
        if (backendOverride != null) {
            isHandsFreeOutput = backendOverride.isHandsFreeOutput
            val base = backendOverride.outputName
            _outputDescription.value = if (isHandsFreeOutput) "$base (call mode)" else base
            return
        }
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val sco = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val a2dp = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        val ble = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
        } else null
        val wired = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val hfpActive = sco != null && audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        isHandsFreeOutput = hfpActive
        val name = when {
            hfpActive -> sco?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth headset"
            a2dp != null -> a2dp.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth audio"
            ble != null -> ble.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth headset"
            wired != null -> "Headphones"
            else -> "Phone speaker"
        }
        _outputDescription.value = if (hfpActive) "$name (call mode)" else name
    }

    private fun utteranceListener() = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) = onUtteranceFinished(utteranceId)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = onUtteranceFinished(utteranceId)

        override fun onStop(utteranceId: String?, interrupted: Boolean) = onUtteranceFinished(utteranceId)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        val restoreVoice = utteranceId != null && utteranceId == restoreVoiceAfterUtteranceId
        if (restoreVoice) restoreVoiceAfterUtteranceId = null
        val capturedSpeechGen: Long
        val capturedRouteGen: Long
        synchronized(stateLock) {
            if (isShutDown) return
            if (utteranceId != null) {
                if (!activeUtteranceIds.remove(utteranceId)) return
            } else {
                activeUtteranceIds.clear()
            }
            lastSpokeAt = clock.now
            if (activeUtteranceIds.isEmpty() && pendingSpeakClaims == 0) {
                pendingOrSpeakingTurn = false
                activeTurnSequence = null
                isSpeakingAnnouncement = false
            }
            capturedSpeechGen = speechGeneration
            capturedRouteGen = routeGeneration
        }
        runOnMain {
            if (restoreVoice) {
                synchronized(stateLock) {
                    if (!isShutDown && tts != null) applyVoiceSelection()
                }
            }
            val candidate: QueuedAnnouncement?
            val shouldAbandon: Boolean
            synchronized(stateLock) {
                if (isShutDown || speechGeneration != capturedSpeechGen || routeGeneration != capturedRouteGen) {
                    return@runOnMain
                }
                val idle = activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                if (idle && !heldByInterruption) {
                    val queued = waitingAnnouncement
                    waitingAnnouncement = null
                    candidate = queued?.takeIf {
                        enabled && (planner.style != VoiceStyle.ESSENTIAL || it.importance != VoiceImportance.ROUTINE)
                    }
                    shouldAbandon = candidate == null
                } else {
                    candidate = null
                    shouldAbandon = false
                }
            }
            // Evaluate whileRelevant outside stateLock so Main-thread coordinators cannot deadlock.
            val nextToPlay = candidate?.takeIf { it.isValid(clock.now) }
            if (nextToPlay != null) {
                if (!playAnnouncementNow(nextToPlay)) {
                    abandonFocusIfIdle()
                }
            } else if (shouldAbandon || candidate != null) {
                abandonFocusIfIdle()
            }
        }
    }

    override fun onInit(status: Int) {
        val engineToInit: TextToSpeech? = synchronized(stateLock) {
            ttsInitStatus = status
            if (status != TextToSpeech.SUCCESS) {
                ready = false
                return
            }
            if (isShutDown || ready) return
            val engine = tts ?: return
            engine.setOnUtteranceProgressListener(utteranceListener())
            ready = true
            engine
        }
        if (engineToInit != null) {
            refreshVoices()
            applyVoiceSelection()
        }
    }

    fun configure(
        enabled: Boolean,
        style: VoiceStyle,
        voiceName: String?,
        languageCode: String?,
        allowSpeakerFallback: Boolean,
        headsetWake: HeadsetWake = this.headsetWake,
        headsetWakeLeadMs: Int = this.headsetWakeLeadMs
    ) {
        synchronized(stateLock) {
            this.enabled = enabled
            this.planner.style = style
            this.headsetWake = headsetWake
            this.headsetWakeLeadMs = headsetWakeLeadMs.takeIf { it in HeadsetWake.ALLOWED_LEAD_MS }
                ?: HeadsetWake.DEFAULT_LEAD_MS
            this.selectedVoiceName = voiceName
            this.selectedLanguageCode = languageCode
            this.planner.language = SpeechLanguage.fromCode(languageCode ?: Locale.getDefault().language)
            this.allowSpeakerFallback = allowSpeakerFallback
            if (style == VoiceStyle.ESSENTIAL && waitingAnnouncement?.importance == VoiceImportance.ROUTINE) {
                waitingAnnouncement = null
            }
            if (!enabled) {
                waitingAnnouncement = null
                heldForCall = false
                heldByInterruption = false
            }
        }
        if (ready) {
            synchronized(stateLock) {
                if (!isShutDown && tts != null) applyVoiceSelection()
            }
        }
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
        val shouldStop: Boolean
        val droppedSeq: Int?
        synchronized(stateLock) {
            eligible = on
            if (!on) {
                pendingResumeSnapshot = null
                heldForCall = false
                shouldStop = pendingOrSpeakingTurn
                droppedSeq = if (pendingOrSpeakingTurn) activeTurnSequence else null
            } else {
                shouldStop = false
                droppedSeq = null
            }
        }
        if (shouldStop) {
            if (droppedSeq != null) planner.unheard(droppedSeq)
            stopSpeaking()
        }
    }

    fun handleSnapshot(snapshot: NavigationSnapshot, eligible: Boolean = this.eligible) {
        val shouldStop: Boolean
        val droppedSeq: Int?
        synchronized(stateLock) {
            this.eligible = eligible
            this.latestSnapshot = snapshot
            if (!eligible && snapshot.state == com.clusternav.core.domain.NavigationState.Active) {
                pendingResumeSnapshot = null
                shouldStop = pendingOrSpeakingTurn
                droppedSeq = if (pendingOrSpeakingTurn) activeTurnSequence else null
            } else {
                shouldStop = false
                droppedSeq = null
            }
        }
        if (!eligible && snapshot.state == com.clusternav.core.domain.NavigationState.Active) {
            if (shouldStop) {
                if (droppedSeq != null) planner.unheard(droppedSeq)
                stopSpeaking()
            }
            return
        }
        if (!enabled) return
        val prompt = planner.next(snapshot) ?: return
        val inCall = backendOverride?.isInCallOrRingtone
            ?: (audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_RINGTONE)
        if (inCall) {
            pendingResumeSnapshot = snapshot
            heldForCall = true
            _heldReason.value = "Voice paused during a call." to false
            return
        }
        heldForCall = false
        pendingResumeSnapshot = null
        if (!speakPrompt(prompt) && _heldReason.value?.second == true) {
            pendingResumeSnapshot = snapshot
        }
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

    fun announce(
        english: String,
        spanish: String,
        aboutRoute: Boolean = false,
        importance: VoiceImportance = VoiceImportance.ESSENTIAL,
        validUntil: MonotonicInstant? = null,
        whileRelevant: (() -> Boolean)? = null,
        didStart: (() -> Unit)? = null
    ): Boolean {
        if (!enabled) return false
        if (planner.style == VoiceStyle.ESSENTIAL && importance == VoiceImportance.ROUTINE) return false
        val item = QueuedAnnouncement(english, spanish, aboutRoute, importance, validUntil, whileRelevant, didStart)
        val now = clock.now
        if (!item.isValid(now)) return false

        val existingToCheck = synchronized(stateLock) {
            val busy = pendingOrSpeakingTurn || isSpeakingAnnouncement ||
                activeUtteranceIds.isNotEmpty() || pendingChimeIds.isNotEmpty() || pendingSpeakClaims > 0
            if (!busy) return@synchronized null to true
            waitingAnnouncement to false
        }
        if (existingToCheck.second) {
            return playAnnouncementNow(item)
        }
        val existing = existingToCheck.first
        val existingStillValid = existing?.isValid(now) == true
        val playNow = synchronized(stateLock) {
            val busy = pendingOrSpeakingTurn || isSpeakingAnnouncement ||
                activeUtteranceIds.isNotEmpty() || pendingChimeIds.isNotEmpty() || pendingSpeakClaims > 0
            if (!busy) return@synchronized true
            val current = waitingAnnouncement
            if (current === existing && existingStillValid && current != null &&
                current.importance.level > item.importance.level
            ) {
                return false
            }
            waitingAnnouncement = item
            false
        }
        if (playNow) {
            return playAnnouncementNow(item)
        }
        return false
    }

    private fun playAnnouncementNow(item: QueuedAnnouncement): Boolean {
        if (!enabled) return false
        if (planner.style == VoiceStyle.ESSENTIAL && item.importance == VoiceImportance.ROUTINE) return false
        if (!item.isValid(clock.now)) return false
        val text = if (currentLanguage == SpeechLanguage.SPANISH) item.spanish else item.english
        return speak(text, interrupt = false, isTurn = false, isAnnouncement = true, didStart = item.didStart)
    }

    fun retryIfAudible(): Boolean {
        val wasHeld = synchronized(stateLock) { !isShutDown && heldByInterruption }
        if (!wasHeld) return false
        val ok = backendOverride?.requestAudioFocus() ?: requestFocus()
        if (!ok) return false
        val queued = synchronized(stateLock) {
            if (isShutDown) return false
            heldByInterruption = false
            val idle = activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
            if (idle) waitingAnnouncement.also { waitingAnnouncement = null } else null
        }
        val next = queued?.takeIf {
            enabled &&
                (planner.style != VoiceStyle.ESSENTIAL || it.importance != VoiceImportance.ROUTINE) &&
                it.isValid(clock.now)
        }
        if (next != null) {
            if (!playAnnouncementNow(next)) {
                abandonFocusIfIdle()
            }
        } else {
            abandonFocusIfIdle()
        }
        return true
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
        val started = synchronized(stateLock) {
            if (isShutDown) return@synchronized false
            activeUtteranceIds.add(utteranceId)
            val ok = try {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId) == TextToSpeech.SUCCESS
            } catch (_: Exception) {
                false
            }
            if (!ok) {
                activeUtteranceIds.remove(utteranceId)
            }
            ok
        }
        if (!started) {
            restoreVoiceAfterUtteranceId = null
            applyVoiceSelection()
            abandonFocusIfIdle()
        }
    }

    internal fun setAvailableVoicesForTest(voices: List<InstalledVoiceInfo>) {
        _availableVoices.value = voices
    }

    fun allowSpeakerNow(latestSnapshot: NavigationSnapshot? = this.latestSnapshot) {
        allowSpeakerFallback = true
        heldForCall = false
        _heldReason.value = null
        val hadPending = pendingResumeSnapshot != null
        pendingResumeSnapshot = null
        if (!hadPending || !enabled || !eligible || latestSnapshot == null) return
        planner.resumePrompt(latestSnapshot)?.let {
            speak(it, interrupt = true, isTurn = true)
        }
    }

    fun checkCallEnded(latestSnapshot: NavigationSnapshot?, eligible: Boolean = this.eligible) {
        if (!heldForCall || pendingResumeSnapshot == null) return
        val inCall = backendOverride?.isInCallOrRingtone
            ?: (audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_RINGTONE)
        if (!inCall) {
            heldForCall = false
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
        latestSnapshot = null
        heldForCall = false
        lastBendAlong = null
        synchronized(stateLock) {
            if (waitingAnnouncement?.aboutRoute == true) {
                waitingAnnouncement = null
            }
            routeGeneration += 1L
        }
        stopSpeaking()
    }

    fun stopSpeaking(abandonAudioFocus: Boolean = true) {
        val futureToCancel: Future<*>?
        val sink = stopSink
        synchronized(stateLock) {
            speechGeneration += 1L
            futureToCancel = pendingChimeFuture
            pendingChimeFuture = null
            pendingChimeIds.clear()
            activeUtteranceIds.clear()
            pendingOrSpeakingTurn = false
            activeTurnSequence = null
            isSpeakingAnnouncement = false
            waitingAnnouncement = null
            lastSpokeAt = clock.now
            if (sink == null) {
                try {
                    backendOverride?.stopEngine() ?: tts?.stop()
                } catch (_: Exception) {
                }
            }
        }
        futureToCancel?.cancel(true)
        if (sink != null) {
            sink()
            return
        }
        if (abandonAudioFocus) {
            abandonFocus()
        }
    }

    fun shutdown() {
        val engineToShutdown: TextToSpeech? = synchronized(stateLock) {
            isShutDown = true
            ready = false
            heldByInterruption = false
            tts.also { tts = null }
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
                engineToShutdown?.shutdown()
            } catch (_: Exception) {
            }
        }
        chimeExecutor.shutdownNow()
    }

    private fun speakPrompt(prompt: VoicePrompt): Boolean {
        val isTurn = prompt.priority == VoicePrompt.Priority.TURN
        return speak(
            prompt.text,
            interrupt = prompt.priority == VoicePrompt.Priority.STATUS,
            isTurn = isTurn,
            turnSequence = prompt.step
        )
    }

    private fun speak(
        text: String,
        interrupt: Boolean,
        isTurn: Boolean = false,
        isPreview: Boolean = false,
        isAnnouncement: Boolean = false,
        turnSequence: Int? = null,
        didStart: (() -> Unit)? = null
    ): Boolean {
        val sink = speechSink
        if (sink != null) {
            didStart?.invoke()
            sink(text, interrupt)
            return true
        }
        if (!ready) return false
        if (restoreVoiceAfterUtteranceId != null) {
            restoreVoiceAfterUtteranceId = null
            applyVoiceSelection()
        }
        val hasHeadset = backendOverride?.hasExternalOutput() ?: hasExternalAudioOutput()
        if (!isPreview) {
            if (!hasHeadset && !allowSpeakerFallback) {
                _heldReason.value = "Voice paused because no headset is connected." to true
                return false
            }
            _heldReason.value = null
        }
        if (backendOverride == null && tts == null) return false
        val futureToCancel: Future<*>?
        val gen: Long
        val routeGen: Long
        val alreadyActive: Boolean
        synchronized(stateLock) {
            if (isShutDown) return false
            alreadyActive = activeUtteranceIds.isNotEmpty() || pendingChimeIds.isNotEmpty()
            val shouldInterrupt = interrupt || (isTurn && isSpeakingAnnouncement)
            if (shouldInterrupt) {
                speechGeneration += 1L
                futureToCancel = pendingChimeFuture
                pendingChimeFuture = null
                pendingChimeIds.clear()
                activeUtteranceIds.clear()
                pendingOrSpeakingTurn = isTurn
                activeTurnSequence = if (isTurn) turnSequence else null
                isSpeakingAnnouncement = isAnnouncement
                runCatching { backendOverride?.stopEngine() ?: tts?.stop() }
            } else {
                futureToCancel = null
                if (isTurn) {
                    pendingOrSpeakingTurn = true
                    activeTurnSequence = turnSequence
                }
                if (isAnnouncement) isSpeakingAnnouncement = true
            }
            pendingSpeakClaims += 1
            gen = speechGeneration
            routeGen = routeGeneration
        }
        futureToCancel?.cancel(true)
        if (!(backendOverride?.requestAudioFocus() ?: requestFocus())) {
            val abandonNow = synchronized(stateLock) {
                pendingSpeakClaims = (pendingSpeakClaims - 1).coerceAtLeast(0)
                if (activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0) {
                    pendingOrSpeakingTurn = false
                    activeTurnSequence = null
                    isSpeakingAnnouncement = false
                    true
                } else {
                    false
                }
            }
            if (abandonNow) abandonFocusIfIdle()
            return false
        }
        val now = clock.now
        val asleep: Boolean
        val effectiveWake: HeadsetWake
        val leadMs: Int
        synchronized(stateLock) {
            heldByInterruption = false
            asleep = !alreadyActive && (lastSpokeAt == null || (now - lastSpokeAt!!).secondsDouble > 3.0)
            effectiveWake = if (asleep && hasHeadset) headsetWake else HeadsetWake.OFF
            leadMs = headsetWakeLeadMs
            lastSpokeAt = now
        }
        val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val utteranceId = UUID.randomUUID().toString()

        fun isStillValid(): Boolean = synchronized(stateLock) {
            !isShutDown &&
                speechGeneration == gen &&
                (isPreview || (enabled && routeGeneration == routeGen)) &&
                (!isTurn || eligible)
        }

        if (effectiveWake != HeadsetWake.OFF) {
            val (chimeId, abandonEarly) = synchronized(stateLock) {
                pendingSpeakClaims = (pendingSpeakClaims - 1).coerceAtLeast(0)
                val stillOk = !isShutDown &&
                    speechGeneration == gen &&
                    (isPreview || (enabled && routeGeneration == routeGen)) &&
                    (!isTurn || eligible)
                if (!stillOk) {
                    if (activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0) {
                        pendingOrSpeakingTurn = false
                        activeTurnSequence = null
                        isSpeakingAnnouncement = false
                        null to true
                    } else {
                        null to false
                    }
                } else {
                    (++nextChimeId).also { pendingChimeIds.add(it) } to false
                }
            }
            if (chimeId == null) {
                if (abandonEarly) abandonFocusIfIdle()
                return false
            }
            val submitted = try {
                chimeExecutor.submit {
                    try {
                        if (backendOverride != null) {
                            backendOverride.playWake(effectiveWake, leadMs) { !isStillValid() }
                        } else {
                            playWakeTone(effectiveWake, leadMs) { !isStillValid() }
                        }
                        var notifyStarted = false
                        val shouldAbandon = synchronized(stateLock) {
                            pendingChimeIds.remove(chimeId)
                            val ok = !isShutDown &&
                                speechGeneration == gen &&
                                (isPreview || (enabled && routeGeneration == routeGen)) &&
                                (!isTurn || eligible)
                            if (ok) {
                                activeUtteranceIds.add(utteranceId)
                                if (isTurn) {
                                    pendingOrSpeakingTurn = true
                                    activeTurnSequence = turnSequence
                                }
                                if (isAnnouncement) isSpeakingAnnouncement = true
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
                                    activeUtteranceIds.remove(utteranceId)
                                    if (activeUtteranceIds.isEmpty()) {
                                        pendingOrSpeakingTurn = false
                                        activeTurnSequence = null
                                        isSpeakingAnnouncement = false
                                    }
                                    activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                                } else {
                                    notifyStarted = true
                                    false
                                }
                            } else {
                                activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                            }
                        }
                        if (notifyStarted && didStart != null) runOnMain(didStart)
                        if (shouldAbandon) abandonFocusIfIdle()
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
                    pendingChimeIds.remove(chimeId)
                    activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                }
                if (abandonNow) abandonFocusIfIdle()
                null
            }
            if (submitted != null) {
                synchronized(stateLock) {
                    if (speechGeneration == gen) pendingChimeFuture = submitted
                }
            }
            return submitted != null
        } else {
            var started = false
            val abandonNow = synchronized(stateLock) {
                pendingSpeakClaims = (pendingSpeakClaims - 1).coerceAtLeast(0)
                val ok = !isShutDown &&
                    speechGeneration == gen &&
                    (isPreview || (enabled && routeGeneration == routeGen)) &&
                    (!isTurn || eligible)
                if (!ok) {
                    activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                } else {
                    activeUtteranceIds.add(utteranceId)
                    if (isTurn) {
                        pendingOrSpeakingTurn = true
                        activeTurnSequence = turnSequence
                    }
                    if (isAnnouncement) isSpeakingAnnouncement = true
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
                        activeUtteranceIds.remove(utteranceId)
                        if (activeUtteranceIds.isEmpty()) {
                            pendingOrSpeakingTurn = false
                            activeTurnSequence = null
                            isSpeakingAnnouncement = false
                        }
                        activeUtteranceIds.isEmpty() && pendingChimeIds.isEmpty() && pendingSpeakClaims == 0
                    } else {
                        started = true
                        false
                    }
                }
            }
            if (started && didStart != null) runOnMain(didStart)
            if (abandonNow) abandonFocusIfIdle()
            return started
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
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val scoActive = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        return devices.any { info ->
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (scoActive && info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                info.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private fun registerAudioDeviceCallback() {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshOutputDescription()
                if (!hasExternalAudioOutput() && !allowSpeakerFallback) {
                    _heldReason.value = "Headset disconnected. Allow speaker to keep hearing turns." to true
                    stopSpeaking()
                }
            }

            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshOutputDescription()
                if (hasExternalAudioOutput()) {
                    _heldReason.value = null
                }
            }
        }
        audioDeviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
    }

    private fun requestFocus(): Boolean = synchronized(focusLock) {
        if (focusRequest != null && hasAudioFocus) return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        synchronized(focusLock) { hasAudioFocus = false }
                        synchronized(stateLock) { heldByInterruption = true }
                        stopSpeaking(abandonAudioFocus = true)
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        synchronized(focusLock) { hasAudioFocus = false }
                        synchronized(stateLock) { heldByInterruption = true }
                        stopSpeaking(abandonAudioFocus = false)
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        synchronized(focusLock) { hasAudioFocus = true }
                        retryIfAudible()
                    }
                }
            }, mainHandler)
            .build()
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            focusRequest = req
            hasAudioFocus = true
        }
        granted
    }

    private fun abandonFocusIfIdle() {
        val idle = synchronized(stateLock) {
            !heldByInterruption &&
                activeUtteranceIds.isEmpty() &&
                pendingChimeIds.isEmpty() &&
                pendingSpeakClaims == 0
        }
        if (idle) abandonFocus()
    }

    private fun abandonFocus() {
        if (backendOverride != null) {
            backendOverride.abandonAudioFocus()
            return
        }
        val toAbandon = synchronized(focusLock) {
            hasAudioFocus = false
            focusRequest.also { focusRequest = null }
        }
        toAbandon?.let { audioManager.abandonAudioFocusRequest(it) }
    }

    private fun playWakeTone(wake: HeadsetWake, leadMs: Int, isCancelled: () -> Boolean = { false }) {
        if (wake == HeadsetWake.OFF || isCancelled()) return
        val pcm = HeadsetChime.pcmSamples(wake, leadMs)
        if (pcm.isEmpty()) return
        val totalWaitMs = ((pcm.size.toDouble() / HeadsetChime.SAMPLE_RATE.toDouble()) * 1000.0).toLong().coerceAtLeast(15L)
        val extraLeadMs = (leadMs - totalWaitMs).coerceAtLeast(0L)
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(HeadsetChime.SAMPLE_RATE)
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
            val targetMs = totalWaitMs + extraLeadMs
            while (slept < targetMs && !isCancelled()) {
                Thread.sleep(15L)
                slept += 15L
            }
        } catch (_: Exception) {
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }
}
