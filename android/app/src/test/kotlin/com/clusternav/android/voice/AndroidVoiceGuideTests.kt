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
        var onSpeakEngine: ((String) -> Unit)? = null
        var onStopEngine: (() -> Unit)? = null
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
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
            onSpeakEngine?.invoke(text)
            events.add("speak:$text")
            synchronized(spoken) { spoken.add(utteranceId to text) }
            return true
        }
        override fun stopEngine() {
            onStopEngine?.invoke()
            events.add("stop")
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

    @Test
    fun stopSpeakingIsAtomicAgainstChimeWorkerSpeakEngineAcrossAllStopPaths() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val stopPaths: List<Pair<String, (AndroidVoiceGuide) -> Unit>> = listOf(
            "stopSpeaking" to { it.stopSpeaking() },
            "newRoute" to { it.newRoute() },
            "setEligible(false)" to { it.setEligible(false) },
            "configure(disabled)" to { it.configure(enabled = false, style = VoiceStyle.DETAILED, voiceName = null, languageCode = "en", allowSpeakerFallback = true) }
        )
        for ((name, stopAction) in stopPaths) {
            val entered = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            var speakInsideStopWindow = false
            val backend = FakeSpeechBackend(onPlayChime = {
                entered.countDown()
                proceed.await(2, TimeUnit.SECONDS)
            })
            val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
            try {
                guide.setEligible(true)
                val snap = turnSnapshot(clock)
                guide.handleSnapshot(snap, eligible = true)
                assertTrue("$name: chime started", entered.await(2, TimeUnit.SECONDS))
                val stopper = Thread { stopAction(guide) }
                backend.onSpeakEngine = {
                    // If stopAction already entered stopEngine before speakEngine, this is a race violation!
                    if (backend.stopCalls > 0) speakInsideStopWindow = true
                }
                proceed.countDown()
                stopper.start()
                stopper.join(2_000)
                Thread.sleep(60)
                val ev = backend.events.toList()
                val lastSpeak = ev.indexOfLast { it.startsWith("speak:") }
                val lastStop = ev.indexOfLast { it == "stop" }
                assertTrue(
                    "$name: speak must never finish after stop (events=$ev, violation=$speakInsideStopWindow)",
                    !speakInsideStopWindow && (lastSpeak < 0 || lastStop > lastSpeak)
                )
            } finally {
                proceed.countDown()
                guide.shutdown()
            }
        }
    }

    @Test
    fun endingChimeFromCancelledUtteranceDoesNotLeaveSpeakUnguardedWithStopLock() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = FakeSpeechBackend(onPlayChime = {})
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        var speakSawStopAfterCall = false
        try {
            // Queue a second utterance after chime: stopSpeaking called inside onSpeakEngine
            // proves stopEngine cannot interleave inside the check+speak critical section.
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            backend.onPlayChime = {
                entered.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
            val stopperFinished = java.util.concurrent.atomic.AtomicBoolean(false)
            val stopperThread = Thread {
                guide.stopSpeaking()
                stopperFinished.set(true)
            }
            backend.onSpeakEngine = {
                // Start stopSpeaking from another thread while inside speakEngine;
                // if speakEngine holds stateLock, stopSpeaking must wait until speakEngine returns!
                stopperThread.start()
                Thread.sleep(150)
                speakSawStopAfterCall = stopperFinished.get()
            }
            guide.speakLine("Hello group", "Hola grupo", interrupt = false)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            release.countDown()
            Thread.sleep(300)
            if (stopperThread.state != Thread.State.NEW) stopperThread.join(2_000)
            assertTrue("stopSpeaking must wait for in-progress speakEngine critical section (finishedEarly=$speakSawStopAfterCall)", !speakSawStopAfterCall)
        } finally {
            guide.shutdown()
        }
    }

    @Test
    fun allowSpeakerNowUsesLatestSnapshotInsteadOfPassedHeldTurn() {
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
            // Turn 1 held because there is no headset and speaker fallback is off.
            val turn1 = turnSnapshot(clock, seq = 1)
            guide.handleSnapshot(turn1, eligible = true)
            assertEquals(0, backend.spoken.size)

            // Rider passes turn 1 and is now 1500 m from turn 2 (right turn) — planner.next returns null.
            val turn2 = NavigationSnapshot(
                session = turn1.session,
                generation = turn1.generation,
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(maneuver = Maneuver.TURN_RIGHT, distanceMetres = 1_500, roadText = "Ring Rd", sequence = 2),
                remainingMetres = 3_000,
                remainingSeconds = 240
            )
            guide.handleSnapshot(turn2, eligible = true)
            guide.allowSpeakerNow()
            Thread.sleep(150)

            val allSpoken = backend.spoken.joinToString(" | ") { it.second }.lowercase()
            assertTrue("Passed left turn must never be spoken (spoken=$allSpoken)", !allSpoken.contains("left"))
        } finally {
            guide.shutdown()
        }
    }

    @Test
    fun stopSpeakingClearsQueuedNonRouteAnnouncement() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = FakeSpeechBackend(onPlayChime = {})
        val guide = AndroidVoiceGuide(ctx, clock, backendOverride = backend)
        try {
            // Speak first announcement so the guide is busy.
            assertTrue(guide.announce("First notice", "Primer aviso", aboutRoute = false))
            Thread.sleep(150)
            assertEquals(1, backend.spoken.size)

            // Queue a non-route group announcement while the first one is still active.
            guide.announce("Ravi joined the group.", "Ravi se unió al grupo.", aboutRoute = false)

            // Ending Just ride calls stopSpeaking().
            guide.stopSpeaking()

            // Later speech finishes; the stale group announcement must NOT play.
            guide.speakLine("Next ride started", "Siguiente ruta", interrupt = false)
            Thread.sleep(150)
            assertEquals(2, backend.spoken.size)
            val nextId = backend.spoken.last().first
            backend.listener?.onDone(nextId)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(150)

            val allSpoken = backend.spoken.map { it.second }
            assertTrue("Queued group message must be dropped by stopSpeaking (spoken=$allSpoken)", allSpoken.none { it.contains("Ravi joined") })
        } finally {
            guide.shutdown()
        }
    }
}
