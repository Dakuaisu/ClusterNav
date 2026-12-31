package com.clusternav.wear

import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchHaptic
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchScope
import com.clusternav.core.watch.WatchSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeWearTransport : WearTransport {
    override var onMessage: ((WatchMessage) -> Unit)? = null
    override var onReachability: ((Boolean) -> Unit)? = null
    override var onFailure: ((String) -> Unit)? = null
    var sentOkays = mutableListOf<WatchOkay>()
    var allowSend = true

    override fun start() {
        onReachability?.invoke(true)
    }

    override fun sendOkay(okay: WatchOkay): Boolean {
        if (!allowSend) return false
        sentOkays.add(okay)
        return true
    }
}

private class FakeWearHaptics : WearHapticPlayer {
    val played = mutableListOf<WatchHaptic>()
    override fun play(haptic: WatchHaptic) { played.add(haptic) }
}

private class FakeWearPermission(var granted: Boolean = true) : WearLocationPermission {
    override fun hasPermission(): Boolean = granted
    override fun requestPermission(onResult: (Boolean) -> Unit) { onResult(granted) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WearCompanionModelTests {
    @Test
    fun crashDoublePulseStopsIfAcknowledgedOrNavigationStops() {
        var now = 10_000L
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nav = WearNavigationSession(FakeWearPermission(true))
        nav.setForeground(true)
        nav.start()
        assertTrue(nav.isActive)

        val transport = FakeWearTransport()
        val haptics = FakeWearHaptics()
        val model = WearCompanionModel(nav, transport, haptics, scope) { now }

        val snap = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = now,
            scope = WatchScope("ride-1", 1),
            symbol = "arrow.turn.up.left",
            distance = "200 m",
            guidanceExpiresAtMs = now + 5_000L,
            crash = WatchCrash("inc-1", deadlineMs = now + 30_000L)
        )
        transport.onMessage?.invoke(
            WatchMessage.Event(WatchEvent("e1", now, snap, WatchCue.CRASH))
        )
        assertEquals(listOf(WatchHaptic.FAILURE), haptics.played)

        // Second pulse fires after 1 s while crash is still current and active.
        now += 1_000L
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf(WatchHaptic.FAILURE, WatchHaptic.FAILURE), haptics.played)

        // Duplicate incident is suppressed.
        transport.onMessage?.invoke(
            WatchMessage.Event(WatchEvent("e2", now, snap.copy(revision = 2, capturedAtMs = now), WatchCue.CRASH))
        )
        assertEquals(2, haptics.played.size)

        // Fresh I'm OK sends okay message.
        model.okay("inc-1")
        assertEquals(1, transport.sentOkays.size)
        assertEquals("inc-1", transport.sentOkays.first().incident)

        // Stopping ride stops watch navigation session.
        transport.onMessage?.invoke(
            WatchMessage.Event(WatchEvent("e3", now, snap.copy(revision = 3, capturedAtMs = now, scope = null, crash = null), WatchCue.STOPPED))
        )
        assertFalse(nav.isActive)
    }

    @Test
    fun crashSecondPulseIsCancelledWhenRideStopsEarly() {
        var now = 20_000L
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nav = WearNavigationSession(FakeWearPermission(true))
        nav.setForeground(true)
        nav.start()

        val transport = FakeWearTransport()
        val haptics = FakeWearHaptics()
        WearCompanionModel(nav, transport, haptics, scope) { now }

        val snap = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = now,
            scope = WatchScope("ride-2", 1),
            crash = WatchCrash("inc-2", deadlineMs = now + 30_000L)
        )
        transport.onMessage?.invoke(WatchMessage.Event(WatchEvent("e1", now, snap, WatchCue.CRASH)))
        assertEquals(1, haptics.played.size)

        // Stop watch session before 1 s elapses -> pulse 2 must NOT fire.
        nav.stop()
        now += 1_000L
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(1, haptics.played.size)
    }
}
