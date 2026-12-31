package com.clusternav.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.HeadsetWake
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.protocol.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
class HeadsetWakeAndPriorityTests {
    private class FakeClock : RideClock {
        var elapsed: Duration = 10.seconds
        override val now: MonotonicInstant get() = MonotonicInstant(elapsed)
        override val wallNowMs: Long get() = 1_700_000_000_000L + elapsed.inWholeMilliseconds
    }

    private class FakeBackend(
        var external: Boolean = true,
        override var isHandsFreeOutput: Boolean = false,
        override var outputName: String = "Sena 50S"
    ) : SpeechBackend {
        override val isReady: Boolean = true
        override val isInCallOrRingtone: Boolean = false
        var listener: UtteranceProgressListener? = null
        val spoken = CopyOnWriteArrayList<Pair<String, String>>()
        val wakes = CopyOnWriteArrayList<Pair<HeadsetWake, Int>>()
        var focusCount = 0
        var abandonCount = 0

        override fun hasExternalOutput(): Boolean = external
        override fun requestAudioFocus(): Boolean {
            focusCount += 1
            return true
        }
        override fun abandonAudioFocus() { abandonCount += 1 }
        override fun playChime(isCancelled: () -> Boolean) {}
        override fun playWake(wake: HeadsetWake, leadMs: Int, isCancelled: () -> Boolean) {
            wakes.add(wake to leadMs)
        }
        override fun speakEngine(text: String, queueMode: Int, utteranceId: String): Boolean {
            spoken.add(utteranceId to text)
            return true
        }
        override fun stopEngine() {}
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) { this.listener = listener }
        override fun voices(): Set<Voice> = emptySet()
        override fun setVoice(voice: Voice) {}
        override fun setLanguage(locale: Locale) {}
        override fun setAudioAttributes(attrs: AudioAttributes) {}
        override fun shutdown() {}
    }

    @Test
    fun headsetChimeWaveformsMatchExactSpecs() {
        val chime = HeadsetChime.pcmSamples(HeadsetWake.CHIME, 600)
        assertEquals((22_050 * 0.15).toInt(), chime.size)
        val chimePeak = chime.maxOf { abs(it.toInt()) }
        assertTrue("Chime peak should be audible, got $chimePeak", chimePeak > 5_000)

        val silent = HeadsetChime.pcmSamples(HeadsetWake.SILENT, 300)
        assertEquals((22_050 * 0.3).toInt(), silent.size)
        val silentPeak = silent.maxOf { abs(it.toInt()) }
        assertTrue("Silent peak must be > 0 and <= 33, got $silentPeak", silentPeak in 1..33)

        val wav = HeadsetChime.wavBytes(HeadsetWake.CHIME, 600)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    }

    @Test
    fun callModeSuffixUpdatesAndPriorityDropsRoutineInEssential() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val backend = FakeBackend(external = true, isHandsFreeOutput = true, outputName = "Cardo")
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        assertEquals("Cardo (call mode)", guide.outputDescription.value)

        guide.configure(
            enabled = true,
            style = VoiceStyle.ESSENTIAL,
            voiceName = null,
            languageCode = "en",
            allowSpeakerFallback = true,
            headsetWake = HeadsetWake.OFF,
            headsetWakeLeadMs = 200
        )
        var routineStarted = false
        assertFalse(
            guide.announce("Rain ahead.", "Lluvia.", importance = VoiceImportance.ROUTINE, didStart = { routineStarted = true })
        )
        assertFalse(routineStarted)

        var hazardStarted = false
        assertTrue(
            guide.announce("Speed bump ahead.", "Reductor.", importance = VoiceImportance.ESSENTIAL, didStart = { hazardStarted = true })
        )
        assertTrue(hazardStarted)
        guide.shutdown()
    }

    @Test
    fun urgentWaitingAnnouncementCannotBeOverwrittenByLowerImportanceAndExpiredIsSkipped() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val backend = FakeBackend(external = false)
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        guide.configure(
            enabled = true,
            style = VoiceStyle.DETAILED,
            voiceName = null,
            languageCode = "en",
            allowSpeakerFallback = true,
            headsetWake = HeadsetWake.OFF
        )
        val sid = SessionId(UUID.randomUUID())
        val snap = NavigationSnapshot(
            session = sid,
            generation = RouteGeneration(1),
            state = NavigationState.Active,
            step = GuidanceStep(Maneuver.TURN_LEFT, distanceMetres = 200, sequence = 1),
            observedAt = clock.now,
            measurementAt = clock.now
        )
        guide.handleSnapshot(snap, eligible = true)
        assertEquals(1, backend.spoken.size)
        val firstId = backend.spoken.first().first

        guide.announce("Ravi needs help.", "Ravi necesita ayuda.", importance = VoiceImportance.URGENT)
        guide.announce("Speed bump ahead.", "Reductor.", importance = VoiceImportance.ESSENTIAL)
        guide.announce("Rain ahead.", "Lluvia.", importance = VoiceImportance.ROUTINE)

        backend.listener?.onDone(firstId)
        assertEquals(2, backend.spoken.size)
        assertEquals("Ravi needs help.", backend.spoken[1].second)
        guide.shutdown()
    }
}
