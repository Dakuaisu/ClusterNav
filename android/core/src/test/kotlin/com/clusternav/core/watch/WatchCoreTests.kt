package com.clusternav.core.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WatchCoreTests {
    @Test
    fun timingBoundariesAreInclusive() {
        val now = 100_000L
        assertTrue(WatchTiming.isFresh(now + 1_000L, now))
        assertFalse(WatchTiming.isFresh(now + 1_001L, now))
        assertTrue(WatchTiming.isFresh(now - 5_000L, now))
        assertFalse(WatchTiming.isFresh(now - 5_001L, now))
        assertFalse(WatchTiming.isFresh(Long.MIN_VALUE, Long.MAX_VALUE))
    }

    @Test
    fun inboxHandlesStreamRevisionDedupAndFreshPosition() {
        val inbox = WatchInbox()
        val s1 = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = 10_000L,
            scope = WatchScope("ride-1", 1),
            symbol = "arrow.turn.up.left",
            distance = "200 m",
            guidanceExpiresAtMs = 20_000L
        )
        assertNull(inbox.receive(WatchMessage.Snapshot(s1), nowMs = 10_500L))
        assertEquals(s1, inbox.snapshot)

        val e1 = WatchEvent(id = "e1", sentAtMs = 10_500L, snapshot = s1.copy(revision = 2), cue = WatchCue.LEFT)
        assertEquals(WatchCue.LEFT, inbox.receive(WatchMessage.Event(e1), nowMs = 11_000L))
        assertNull(inbox.receive(WatchMessage.Event(e1), nowMs = 11_100L))

        val staleRev = e1.copy(id = "e2", snapshot = s1.copy(revision = 1))
        assertNull(inbox.receive(WatchMessage.Event(staleRev), nowMs = 11_200L))

        val expiredPos = WatchEvent(
            id = "e3",
            sentAtMs = 20_000L,
            snapshot = s1.copy(revision = 3, capturedAtMs = 20_000L, guidanceExpiresAtMs = 19_999L),
            cue = WatchCue.RIGHT
        )
        assertNull(inbox.receive(WatchMessage.Event(expiredPos), nowMs = 20_000L))

        val sos = expiredPos.copy(id = "e4", cue = WatchCue.GROUP_SOS)
        assertEquals(WatchCue.GROUP_SOS, inbox.receive(WatchMessage.Event(sos), nowMs = 20_500L))

        val newerStream = s1.copy(stream = "s2", revision = 0, capturedAtMs = 21_000L)
        assertNull(inbox.receive(WatchMessage.Snapshot(newerStream), nowMs = 21_000L))
        assertEquals("s2", inbox.snapshot?.stream)
    }

    @Test
    fun crashHapticPlanAndCodecRoundTrip() {
        assertEquals(
            listOf(WatchHapticPulse(WatchHaptic.FAILURE, 0L), WatchHapticPulse(WatchHaptic.FAILURE, 1_000L)),
            WatchHaptic.CRASH.pulses
        )
        assertNull(WatchCue.LEFT.haptic(navigationActive = false))
        assertEquals(WatchHaptic.LEFT_TURN, WatchCue.LEFT.haptic(navigationActive = true))
        assertEquals(WatchHaptic.SUCCESS, WatchCue.ARRIVAL.haptic(navigationActive = true))
        assertNull(WatchCue.WEATHER.haptic(navigationActive = true))

        val snap = WatchSnapshot(
            stream = "s",
            revision = 4,
            capturedAtMs = 5_000L,
            scope = WatchScope("ride", 2),
            symbol = "flag.checkered",
            distance = "Arrived",
            guidanceExpiresAtMs = 10_000L,
            crash = WatchCrash("inc-1", deadlineMs = 35_000L),
            confirmedArrival = true
        )
        assertTrue(snap.crashHapticIsCurrent("inc-1", true, "ws", "ws", "ride", 5_500L))
        assertFalse(snap.crashHapticIsCurrent("inc-1", true, "ws", "ws", "ride", 11_000L))
        assertEquals("Arrived", snap.directionAccessibilityLabel())

        val state = WatchCrashHapticState()
        assertTrue(state.begin("inc-1"))
        assertFalse(state.begin("inc-1"))
        for (i in 2..35) assertTrue(state.begin("inc-$i"))
        assertTrue(state.begin("inc-1"))

        val msg: WatchMessage = WatchMessage.Event(WatchEvent("ev", 5_000L, snap, WatchCue.CRASH))
        val decoded = WatchCodec.decode(WatchCodec.encode(msg))
        assertNotNull(decoded)
        assertEquals(msg, decoded)
    }
}
