package com.clusternav.android.watch

import com.clusternav.android.companion.CompanionCoordinator
import com.clusternav.android.safety.CrashIncident
import com.clusternav.android.safety.CrashIncidentPhase
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private class FakeWatchClock(var nowInstant: MonotonicInstant = MonotonicInstant(50.seconds)) : RideClock {
    override val now: MonotonicInstant get() = nowInstant
    override val wallNowMs: Long get() = 1_700_000_000_000L + nowInstant.offset.inWholeMilliseconds
}

private class FakeWatchLink : WatchLink {
    override var isReachable: Boolean = true
    override var onOkay: ((WatchOkay) -> Unit)? = null
    val updates = mutableListOf<WatchSnapshot>()
    val sentSnapshots = mutableListOf<WatchSnapshot>()
    val events = mutableListOf<WatchEvent>()

    override fun update(snapshot: WatchSnapshot) { updates.add(snapshot) }
    override fun sendSnapshot(snapshot: WatchSnapshot) { sentSnapshots.add(snapshot) }
    override fun send(event: WatchEvent) { events.add(event) }
}

class WatchCoordinatorTests {
    @Test
    fun arrivalStepSendsManeuverCueAndNewStepSendsSnapshot() {
        val clock = FakeWatchClock()
        val companion = CompanionCoordinator()
        val link = FakeWatchLink()
        val acked = mutableListOf<UUID>()
        var incident: CrashIncident? = null

        WatchCoordinator(
            companion = companion,
            clock = clock,
            currentIncident = { incident },
            acknowledgeCrash = { acked.add(it) },
            link = link
        )
        assertEquals(1, link.updates.size)

        val session = SessionId()
        companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(1),
                state = NavigationState.Active,
                step = GuidanceStep(maneuver = Maneuver.ARRIVAL, distanceMetres = 100, roadText = "Finish", sequence = 10),
                remainingMetres = 100,
                remainingSeconds = 10,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = emptyList(),
            weather = emptyList()
        )

        assertEquals(1, link.sentSnapshots.size)
        assertEquals(listOf(WatchCue.MANEUVER), link.events.map { it.cue })
        assertEquals("flag.checkered", link.updates.last().symbol)
        assertNull(link.updates.last().confirmedArrival)

        clock.nowInstant = clock.nowInstant + 1.seconds
        companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(1),
                state = NavigationState.Arrived,
                step = null,
                remainingMetres = 0,
                remainingSeconds = 0,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = emptyList(),
            weather = emptyList()
        )
        assertEquals(true, link.updates.last().confirmedArrival)
        assertEquals("Arrived", link.updates.last().distance)
        assertEquals(WatchCue.ARRIVAL, link.events.last().cue)

        // Real incident vs rehearsal + fresh okay gating.
        val realId = UUID.randomUUID()
        incident = CrashIncident(realId, rehearsal = false, deadline = clock.now + 30.seconds, remainingSeconds = 30, phase = CrashIncidentPhase.COUNTDOWN)
        companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = null,
            now = clock.now,
            eligible = false,
            bend = null,
            calls = emptyList(),
            weather = emptyList(),
            crash = CompanionCrashAlert(realId, "Checking in")
        )
        assertNotNull(link.updates.last().crash)
        assertEquals(realId.toString(), link.updates.last().crash?.id)

        // Stale okay ignored.
        link.onOkay?.invoke(WatchOkay(realId.toString(), clock.wallNowMs - 61_000L))
        assertTrue(acked.isEmpty())

        // Rehearsal ignored.
        val rehearsalId = UUID.randomUUID()
        incident = CrashIncident(rehearsalId, rehearsal = true, deadline = clock.now + 30.seconds, remainingSeconds = 30, phase = CrashIncidentPhase.COUNTDOWN)
        link.onOkay?.invoke(WatchOkay(rehearsalId.toString(), clock.wallNowMs))
        assertTrue(acked.isEmpty())

        // Fresh real incident accepted.
        incident = CrashIncident(realId, rehearsal = false, deadline = clock.now + 30.seconds, remainingSeconds = 30, phase = CrashIncidentPhase.COUNTDOWN)
        link.onOkay?.invoke(WatchOkay(realId.toString(), clock.wallNowMs))
        assertEquals(listOf(realId), acked)
    }

    @Test
    fun unsupportedManeuverShowsNoDirectionAndEmitsNoCue() {
        val clock = FakeWatchClock()
        val companion = CompanionCoordinator()
        val link = FakeWatchLink()
        WatchCoordinator(
            companion = companion,
            clock = clock,
            currentIncident = { null },
            acknowledgeCrash = {},
            link = link
        )
        val session = SessionId()
        val step = GuidanceStep(maneuver = Maneuver.UNSUPPORTED, distanceMetres = 250, roadText = "Unknown", sequence = 1)
        companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(1),
                state = NavigationState.Active,
                step = step,
                remainingMetres = 500,
                remainingSeconds = 60,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = emptyList(),
            weather = emptyList()
        )
        val latest = link.updates.last()
        assertNull("Unsupported maneuver must not send arrow.up or any direction symbol", latest.symbol)
        assertNull("Unsupported maneuver must not send distance", latest.distance)
        assertTrue("Unsupported maneuver must not be considered fresh guidance", !latest.guidanceIsFresh(clock.wallNowMs))
        assertNull("Unsupported maneuver must not emit a haptic cue", WatchCoordinator.cueFor(com.clusternav.core.companion.CompanionFeed.Event.Approach(step)))
    }
}
