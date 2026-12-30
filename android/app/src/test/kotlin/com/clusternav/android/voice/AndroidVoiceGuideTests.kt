package com.clusternav.android.voice

import android.app.Application
import android.media.AudioAttributes
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.protocol.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidVoiceGuideTests {

    private class FakeSpeechBackend(
        var externalOutput: Boolean = true,
        var onPlayChime: (() -> Unit)? = null
    ) : SpeechBackend {
        override val isReady: Boolean = true
        override val isInCallOrRingtone: Boolean = false
        val spoken = mutableListOf<Pair<String, String>>() // id to text
        var focusRequests = 0
        var focusAbandons = 0
        var stopCalls = 0
        var listener: UtteranceProgressListener? = null

        override fun hasExternalOutput(): Boolean = externalOutput
        override fun requestAudioFocus(): Boolean {
            focusRequests += 1
            return true
        }
        override fun abandonAudioFocus() {
            focusAbandons += 1
        }
        override fun playChime(isCancelled: () -> Boolean) {
            onPlayChime?.invoke()
        }
        override fun speakEngine(text: String, queueMode: Int, utteranceId: String): Boolean {
            synchronized(spoken) { spoken.add(utteranceId to text) }
            return true
        }
        override fun stopEngine() {
            stopCalls += 1
        }
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) {
            this.listener = listener
        }
        override fun voices(): Set<Voice> = emptySet()
        override fun setVoice(voice: Voice) {}
        override fun setLanguage(locale: Locale) {}
        override fun setAudioAttributes(attrs: AudioAttributes) {}
        override fun shutdown() {}
    }

    private fun turnSnapshot(clock: ManualClock, seq: Int = 1) = NavigationSnapshot(
        session = SessionId(),
        generation = RouteGeneration(0),
        observedAt = clock.now,
        measurementAt = clock.now,
        state = NavigationState.Active,
        step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 200, roadText = "MG Rd", sequence = seq),
        remainingMetres = 1_500,
        remainingSeconds = 120
    )

    @Test
    fun stopDuringWakeChimePreventsQueuedSpeech() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend = FakeSpeechBackend(onPlayChime = {
            entered.countDown()
            runCatching { release.await(2, TimeUnit.SECONDS) }
        })
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            guide.handleSnapshot(turnSnapshot(clock), eligible = true)
            assertTrue("Expected chime thread to start", entered.await(2, TimeUnit.SECONDS))
            guide.stopSpeaking()
            release.countDown()
            Thread.sleep(150)
            assertEquals("Speech queued behind wake chime must NOT play after Stop", 0, backend.spoken.size)
        } finally {
            release.countDown()
            guide.shutdown()
        }
    }

    @Test
    fun lostGpsDuringWakeChimePreventsQueuedTurnSpeech() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend = FakeSpeechBackend(onPlayChime = {
            entered.countDown()
            runCatching { release.await(2, TimeUnit.SECONDS) }
        })
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            guide.handleSnapshot(turnSnapshot(clock), eligible = true)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            guide.setEligible(false)
            release.countDown()
            Thread.sleep(150)
            assertEquals("Turn queued behind wake chime must NOT play after GPS is lost", 0, backend.spoken.size)
        } finally {
            release.countDown()
            guide.shutdown()
        }
    }

    @Test
    fun newRouteDuringWakeChimePreventsOldRouteSpeech() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend = FakeSpeechBackend(onPlayChime = {
            entered.countDown()
            runCatching { release.await(2, TimeUnit.SECONDS) }
        })
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            guide.handleSnapshot(turnSnapshot(clock), eligible = true)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            guide.newRoute()
            release.countDown()
            Thread.sleep(150)
            assertEquals("Old route speech queued behind wake chime must NOT play after newRoute()", 0, backend.spoken.size)
        } finally {
            release.countDown()
            guide.shutdown()
        }
    }

    @Test
    fun audioFocusIsNotAbandonedUntilAllQueuedUtterancesFinish() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = FakeSpeechBackend(onPlayChime = {})
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            guide.speakLine("First", "Primero", interrupt = false)
            Thread.sleep(120)
            // Within 3 s -> no chime -> immediate second QUEUE_ADD utterance.
            guide.speakLine("Second", "Segundo", interrupt = false)
            assertEquals(2, backend.spoken.size)
            val id1 = backend.spoken[0].first
            val id2 = backend.spoken[1].first
            backend.listener?.onDone(id1)
            assertEquals("Audio focus must stay held while second QUEUE_ADD utterance is pending", 0, backend.focusAbandons)
            backend.listener?.onDone(id2)
            assertEquals("Audio focus should abandon once final utterance finishes", 1, backend.focusAbandons)
        } finally {
            guide.shutdown()
        }
    }

    @Test
    fun rehearsalPreviewSpeaksEvenWhenSpeakerFallbackDisabled() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = FakeSpeechBackend(externalOutput = false, onPlayChime = {})
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            guide.configure(
                enabled = true,
                style = VoiceStyle.DETAILED,
                voiceName = null,
                languageCode = "en",
                allowSpeakerFallback = false
            )
            guide.preview("In 200 metres, turn left.")
            Thread.sleep(120)
            assertEquals("Rehearsal preview must play on speaker when requested by user", 1, backend.spoken.size)
            assertNull(guide.heldReason.value)
        } finally {
            guide.shutdown()
        }
    }
}
