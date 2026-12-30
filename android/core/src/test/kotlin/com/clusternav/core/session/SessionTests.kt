package com.clusternav.core.session

import com.clusternav.core.domain.AcceptResult
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.domain.SnapshotRejection
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.protocol.TbtFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone
import kotlin.time.Duration.Companion.seconds

class SessionTests {
    private class FakeTransport : ClusterWriteTransport {
        val navFrames = mutableListOf<ByteArray>()
        val statusPackets = mutableListOf<ByteArray>()
        override fun maximumWriteLength(mode: WriteMode): Int = 185
        override val canSendWriteWithoutResponse: Boolean = true
        override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
            if (channel == ClusterChannel.NAVIGATION) navFrames.add(bytes) else statusPackets.add(bytes)
            return true
        }
    }

    private fun makeSetup(): Triple<ManualClock, SessionCoordinator, Pair<FakeTransport, ClusterWritePump>> {
        val clock = ManualClock()
        val coordinator = SessionCoordinator(
            clock,
            SessionConfiguration(
                freshness = 5.seconds,
                statusProfile = GeneralStatusProfile.LEGACY_55,
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            )
        )
        val transport = FakeTransport()
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITHOUT_RESPONSE, 185)
        )
        return Triple(clock, coordinator, transport to pump)
    }

    @Test
    fun clearsOnLinkReadyBeforeAnyGuidanceAndClearsWhenStale() {
        val (clock, coordinator, pair) = makeSetup()
        val (transport, pump) = pair
        coordinator.linkReady(pump)
        assertTrue(transport.navFrames.first().contentEquals(TbtFrame.stop()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(coordinator.clearAcknowledged)

        val session = SessionId()
        coordinator.beginSession(session)
        coordinator.receive(
            NavigationSnapshot(
                session = session,
                generation = RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.TURN_LEFT, distanceMetres = 250, roadText = "MG Road"),
                remainingMetres = 5_000,
                remainingSeconds = 600
            )
        )
        assertTrue(coordinator.intent is DashboardIntent.Guidance)
        assertEquals(2, transport.navFrames.size)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        clock.advanceSeconds(5)
        coordinator.tick()
        assertEquals(DashboardIntent.Clear(ClearReason.Stale), coordinator.intent)
        assertEquals(3, transport.navFrames.size)
        assertTrue(transport.navFrames.last().contentEquals(TbtFrame.stop()))
    }

    @Test
    fun rejectsObsoleteAndUncommittedGenerations() {
        val (clock, coordinator, _) = makeSetup()
        val session = SessionId()
        coordinator.beginSession(session)
        val gen1 = coordinator.replaceRoute()

        val old = coordinator.receive(
            NavigationSnapshot(session, RouteGeneration(0), clock.now, NavigationState.Active)
        )
        assertEquals(AcceptResult.Rejected(SnapshotRejection.OBSOLETE_GENERATION), old)

        val future = coordinator.receive(
            NavigationSnapshot(session, gen1.next, clock.now, NavigationState.Active)
        )
        assertEquals(AcceptResult.Rejected(SnapshotRejection.UNCOMMITTED_GENERATION), future)
        assertEquals(2, coordinator.rejectedSnapshots)
    }

    @Test
    fun undrawableRoundaboutAndUnsupportedManeuverClearDashboard() {
        val (clock, coordinator, _) = makeSetup()
        val session = SessionId()
        coordinator.beginSession(session)

        coordinator.receive(
            NavigationSnapshot(
                session = session,
                generation = RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(
                    Maneuver.ROUNDABOUT_CLOCKWISE,
                    roundaboutDirection = RoundaboutDirection.U_TURN,
                    distanceMetres = 120
                ),
                remainingMetres = 2_000,
                remainingSeconds = 300
            )
        )
        assertEquals(DashboardIntent.Clear(ClearReason.UnsupportedManeuver), coordinator.intent)

        coordinator.receive(
            NavigationSnapshot(
                session = session,
                generation = RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.UNSUPPORTED, distanceMetres = 120),
                remainingMetres = 2_000,
                remainingSeconds = 300
            )
        )
        assertEquals(DashboardIntent.Clear(ClearReason.UnsupportedManeuver), coordinator.intent)
    }

    @Test
    fun colourClusterDisablesBlinkingCloseTurns() {
        val (clock, coordinator, _) = makeSetup()
        coordinator.blinksCloseTurns = false
        val session = SessionId()
        coordinator.beginSession(session)
        coordinator.receive(
            NavigationSnapshot(
                session = session,
                generation = RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.TURN_RIGHT, distanceMetres = 50),
                remainingMetres = 1_000,
                remainingSeconds = 120
            )
        )
        val guidance = coordinator.intent as DashboardIntent.Guidance
        assertEquals(ClusterIcon.TURN_RIGHT, guidance.fields.icon)
    }

    @Test
    fun statusPauseStopsLegacy55HeartbeatsForCalls() {
        val (clock, coordinator, pair) = makeSetup()
        val (transport, pump) = pair
        coordinator.linkReady(pump)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        val before = transport.statusPackets.size
        assertEquals(1, before)
        coordinator.statusPaused = true
        clock.advanceSeconds(10)
        coordinator.tick()
        assertEquals(before, transport.statusPackets.size)
        coordinator.statusPaused = false
        coordinator.tick()
        assertTrue(transport.statusPackets.size > before)
    }

    @Test
    fun diagnosticFrameRefusedDuringSessionAndExpiresWhenIdle() {
        val (clock, coordinator, pair) = makeSetup()
        val (transport, pump) = pair
        coordinator.linkReady(pump)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(coordinator.showDiagnosticFrame(TbtFrame.start(), hold = 5.seconds))
        assertTrue(coordinator.isShowingDiagnosticFrame)
        assertTrue(transport.navFrames.last().contentEquals(TbtFrame.start()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        clock.advanceSeconds(5)
        coordinator.tick()
        assertFalse(coordinator.isShowingDiagnosticFrame)
        assertTrue(transport.navFrames.last().contentEquals(TbtFrame.stop()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)

        coordinator.beginSession(SessionId())
        val framesBefore = transport.navFrames.size
        assertFalse(coordinator.showDiagnosticFrame(TbtFrame.start()))
        assertEquals(framesBefore, transport.navFrames.size)
    }
}
