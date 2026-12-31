package com.clusternav.android.safety

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.safety.CrashMotionSample
import com.clusternav.core.safety.CrashVector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashWatchAndEmergencyTests {
    private class FakeMotion : CrashMotionClient {
        override val status = CrashMotionStatus.AUTHORIZED
        override var onSample: ((CrashMotionSample) -> Unit)? = null
        override var onAltitude: ((Double, MonotonicInstant) -> Unit)? = null
        override var onStatus: ((CrashMotionStatus) -> Unit)? = null
        var started = false
        override fun start() { started = true }
        override fun stop() { started = false }
    }

    private class FakeNotifications : CrashNotificationClient {
        override var onOkay: ((UUID) -> Unit)? = null
        override var onFailure: ((UUID) -> Unit)? = null
        val posted = mutableListOf<UUID>()
        val emergencyPosted = mutableListOf<UUID>()
        val cleared = mutableListOf<UUID>()
        override fun requestPermission(onResult: (Boolean) -> Unit) = onResult(true)
        override fun post(incident: UUID) { posted.add(incident) }
        override fun postEmergency(incident: UUID) { emergencyPosted.add(incident) }
        override fun clear(incident: UUID) { cleared.add(incident) }
    }

    private class FakeAlarm : CrashAlarmClient {
        var starts = 0
        var pulses = 0
        var stops = 0
        val spoken = mutableListOf<String>()
        override fun start() { starts += 1 }
        override fun pulse() { pulses += 1 }
        override fun announce(english: String, spanish: String) { spoken.add(english) }
        override fun stop() { stops += 1 }
    }

    @Test
    fun emergencyStoreValidatesNumbersLengthAndPreservesCorruptFile() {
        val dir = java.nio.file.Files.createTempDirectory("ce").toFile()
        try {
            val store = CrashEmergencyStore(dir)
            assertFalse(store.save(CrashEmergencyDetails(emergencyNumber = "1")))
            assertFalse(store.save(CrashEmergencyDetails(emergencyNumber = "112", medicalLine = "x".repeat(141))))
            assertTrue(store.save(CrashEmergencyDetails(emergencyNumber = "+91 (112)-0", contactNumber = "98765 43210", medicalLine = " Penicillin allergy ", showMedicalOnLockScreen = true)))
            assertEquals("+911120", store.details.value.emergencyNumber)
            assertEquals("9876543210", store.details.value.contactNumber)
            assertEquals("Penicillin allergy", store.details.value.medicalLine)

            // Corrupt file blocks loading without overwriting.
            val file = File(dir, "crash-emergency.json")
            file.writeText("{corrupt")
            val blocked = CrashEmergencyStore(dir)
            assertTrue(blocked.isBlocked)
            assertNotNull(blocked.problem.value)
            assertEquals("{corrupt", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rehearsalStaysLocalAndRealIncidentIsManualOnlyAndMembershipBound() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("cw-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val motion = FakeMotion()
        val notes = FakeNotifications()
        val alarm = FakeAlarm()
        var helps = 0
        var allGoods = mutableListOf<UUID>()
        val activeRider = UUID.randomUUID()
        val watch = CrashWatch(
            clock = clock,
            scope = scope,
            motion = motion,
            notifications = notes,
            alarm = alarm,
            prefs = prefs,
            sendHelp = { helps += 1; activeRider },
            sendAllGood = { allGoods.add(it) }
        )

        // Rehearsal never posts notification or sets companionAlert.
        assertTrue(watch.rehearse())
        assertTrue(notes.posted.isEmpty())
        assertNull(watch.companionAlert)
        val rehId = watch.incident.value!!.id
        watch.okay(rehId)
        assertNull(watch.incident.value)

        // Enable real detection + live ride.
        watch.setEnabled(true)
        watch.setRideActive(true)
        assertTrue(motion.started)
        watch.possibleCrash()
        val inc = watch.incident.value!!
        assertFalse(inc.rehearsal)
        assertEquals(listOf(inc.id), notes.posted)
        assertNotNull(watch.companionAlert)

        // Expire 30s countdown -> moves to EMERGENCY without sending help automatically!
        clock.advance(30.seconds)
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(CrashIncidentPhase.EMERGENCY, watch.incident.value!!.phase)
        assertEquals(0, helps)
        assertTrue(notes.cleared.isEmpty())
        assertEquals(listOf(inc.id), notes.emergencyPosted)

        // Rider manually asks group for help, then taps I'm OK -> sends all-clear to same rider ID.
        watch.requestHelp(inc.id)
        assertEquals(1, helps)
        assertTrue(watch.incident.value!!.helpRequested)
        watch.okay(inc.id)
        assertEquals(listOf(inc.id), notes.cleared)
        assertEquals(listOf(activeRider), allGoods)
        assertNull(watch.incident.value)
    }

    @Test
    fun alarmToneWavAndTraceExcludeCoordinatesAndRespectAdmission() {
        val wav = CrashAlarmTone.wav()
        assertEquals(44 + CrashAlarmTone.SAMPLE_COUNT * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))

        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("ct-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val trace = CrashTraceRecorder(prefs)
        trace.setEnabled(true)
        val t0 = MonotonicInstant(10.seconds)
        trace.record(CrashMotionSample(t0, CrashVector(0.0, 0.0, -1.0), CrashVector(0.0, 0.0, -1.0), CrashVector(0.0, 0.0, 0.0)), t0)
        trace.record(CrashMotionSample(t0 + 50.milliseconds, CrashVector(4.0, 0.0, -1.0), CrashVector(0.0, 0.0, -1.0), CrashVector(0.1, 0.0, 0.0)), t0 + 50.milliseconds)
        trace.peak(t0 + 50.milliseconds)
        val csv = trace.export()!!
        assertTrue(csv.contains("# samples_received=2"))
        assertTrue(csv.contains("candidate_peak"))
        assertFalse(csv.contains("latitude"))
        assertFalse(csv.contains("longitude"))

        // MotionTimestampAdmission rejects future samples beyond tolerance and keeps monotonic order.
        val admission = MotionTimestampAdmission()
        admission.begin(receivedUptimeSec = 100.0, before = t0, now = t0)
        assertNull(admission.accept(timestampSec = 100.5, receivedUptimeSec = 100.1, before = t0, now = t0 + 100.milliseconds))
        // Next sample must advance past previous receivedUptimeSec (100.1) and reference before (t0 + 100ms).
        assertNotNull(
            admission.accept(
                timestampSec = 100.12,
                receivedUptimeSec = 100.15,
                before = t0 + 100.milliseconds,
                now = t0 + 150.milliseconds
            )
        )
    }

    @Test
    fun systemCrashAlarmDrainsPendingAnnouncementWhenTtsInitializesSynchronously() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val spoken = mutableListOf<String>()
        var stopped = false
        var shutDown = false
        val fakeTts = object : AlarmTts {
            override val isSpeaking: Boolean = false
            override fun setAudioAttributes(attrs: android.media.AudioAttributes) = Unit
            override fun setLanguage(locale: java.util.Locale) = Unit
            override fun speak(text: String, queueMode: Int, params: android.os.Bundle?, utteranceId: String): Int {
                spoken.add(text)
                return android.speech.tts.TextToSpeech.SUCCESS
            }
            override fun stop() { stopped = true }
            override fun shutdown() { shutDown = true }
        }
        val alarm = SystemCrashAlarm(app) { _, listener ->
            listener.onInit(android.speech.tts.TextToSpeech.SUCCESS)
            fakeTts
        }
        alarm.start()
        alarm.announce("Rider may have crashed", "El motociclista pudo haberse caído")
        assertEquals(listOf("Rider may have crashed"), spoken)
        alarm.stop()
        assertTrue(stopped)
        assertTrue(shutDown)
    }
}
