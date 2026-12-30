package com.clusternav.core.session

import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.NavigationStateMachine
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.HeroDriver
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.protocol.TbtFrameSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SessionAndHealthPortTests {
    private class RecordingTransport(
        var maxLength: Int = 244,
        override var canSendWriteWithoutResponse: Boolean = true
    ) : ClusterWriteTransport {
        val writes = mutableListOf<Triple<ByteArray, ClusterChannel, WriteMode>>()
        val navWrites: List<ByteArray> get() = writes.filter { it.second == ClusterChannel.NAVIGATION }.map { it.first }
        override fun maximumWriteLength(mode: WriteMode): Int = maxLength
        override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
            writes.add(Triple(bytes, channel, mode))
            return true
        }
    }

    private fun responseLink() = ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITH_RESPONSE, 244)

    private fun activeSnapshot(
        c: SessionCoordinator,
        clock: ManualClock,
        maneuver: Maneuver = Maneuver.TURN_LEFT,
        step: Int = 400,
        state: NavigationState = NavigationState.Active
    ) = NavigationSnapshot(
        session = c.session!!,
        generation = c.generation,
        observedAt = clock.now,
        measurementAt = clock.now,
        state = state,
        step = GuidanceStep(maneuver, distanceMetres = step, roadText = "MG Road"),
        remainingMetres = 4_200,
        remainingSeconds = 600
    )

    @Test
    fun navigationStateMachineRejectsOutOfOrderWrongSessionAndStopped() {
        val session = SessionId()
        val m = NavigationStateMachine()
        assertEquals(NavigationState.Idle, m.state)
        m.begin(session)
        assertEquals(NavigationState.Preview, m.state)
        assertTrue(m.accept(NavigationSnapshot(session, RouteGeneration(0), MonotonicInstant(1.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Accepted)
        val next = m.advanceGeneration()
        assertEquals(RouteGeneration(1), next)
        assertTrue(m.accept(NavigationSnapshot(session, RouteGeneration(0), MonotonicInstant(5.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Rejected)
        assertTrue(m.accept(NavigationSnapshot(session, next, MonotonicInstant(3.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Accepted)
        assertTrue(m.accept(NavigationSnapshot(session, next, MonotonicInstant(2.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Rejected)
        assertTrue(m.accept(NavigationSnapshot(SessionId(), next, MonotonicInstant(4.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Rejected)
        m.accept(NavigationSnapshot(session, next, MonotonicInstant(5.seconds), NavigationState.Stopped))
        m.advanceGeneration()
        assertTrue(m.accept(NavigationSnapshot(session, RouteGeneration(2), MonotonicInstant(6.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Rejected)
        m.end()
        assertTrue(m.accept(NavigationSnapshot(session, RouteGeneration(2), MonotonicInstant(7.seconds), NavigationState.Active)) is com.clusternav.core.domain.AcceptResult.Rejected)
    }

    @Test
    fun riderDisconnectWaitsForFinalStopAcknowledgementAndSuppressesEarlierBenchClear() {
        val clock = ManualClock()
        val transport = RecordingTransport()
        val c = SessionCoordinator(clock, SessionConfiguration(timeZone = TimeZone.getTimeZone("UTC")))
        val pump = ClusterWritePump(transport, clock, responseLink())

        c.beginSession(SessionId())
        c.linkReady(pump)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        c.receive(activeSnapshot(c, clock))

        var writesAtRelease: List<ByteArray>? = null
        c.clearForLinkRelease {
            writesAtRelease = transport.navWrites.toList()
            c.linkLost()
        }
        clock.advance(850.milliseconds)
        c.receive(activeSnapshot(c, clock, step = 100))
        c.tick()

        // First ack completes guidance in flight, not the final stop.
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertNull(writesAtRelease)
        assertTrue(transport.navWrites.last().contentEquals(TbtFrame.stop()))

        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertNotNull(writesAtRelease)
        assertEquals(3, writesAtRelease!!.size)
        assertTrue(writesAtRelease.last().contentEquals(TbtFrame.stop()))
        assertEquals(DashboardOutput.UNKNOWN_LINK_DOWN, c.output)
        assertEquals(DashboardDelivery.LINK_DOWN, c.delivery)
    }

    @Test
    fun releaseClearWithoutResponseWaitsForHandoffOrOneSecond() {
        listOf(true, false).forEach { ready ->
            val clock = ManualClock()
            val transport = RecordingTransport(canSendWriteWithoutResponse = true)
            val c = SessionCoordinator(clock)
            val pump = ClusterWritePump(transport, clock, ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, null, 244))
            c.beginSession(SessionId())
            c.linkReady(pump)
            c.receive(activeSnapshot(c, clock))
            transport.canSendWriteWithoutResponse = false
            val seen = mutableListOf<DashboardDelivery>()
            c.clearForLinkRelease {
                seen.add(c.delivery)
                c.linkLost()
            }
            clock.advance(999.milliseconds)
            c.tick()
            assertTrue(seen.isEmpty())
            if (ready) {
                transport.canSendWriteWithoutResponse = true
                pump.transportReadyForWriteWithoutResponse()
            }
            clock.advance(1.milliseconds)
            c.tick()
            assertEquals(
                listOf(if (ready) DashboardDelivery.CLEAR_HANDED_OFF_WITHOUT_RESPONSE else DashboardDelivery.CLEAR_PENDING),
                seen
            )
            if (ready) assertTrue(transport.navWrites.last().contentEquals(TbtFrame.stop()))
        }
    }

    @Test
    fun authorizedReroutePacketClearsBeforeResumingAndLinkLossNeverClaimsClear() {
        val clock = ManualClock()
        val transport = RecordingTransport()
        val c = SessionCoordinator(clock, SessionConfiguration(timeZone = TimeZone.getTimeZone("UTC")))
        val pump = ClusterWritePump(transport, clock, responseLink())
        val session = SessionId()
        val rerouteId = UUID.randomUUID()
        c.beginSession(session)
        c.linkReady(pump)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        c.receive(activeSnapshot(c, clock))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)

        c.beginReroute(rerouteId, session)
        assertEquals(ClusterIcon.TURN_LEFT, TbtFrameSummary.decode(transport.navWrites.last())?.icon)
        c.receive(activeSnapshot(c, clock, state = NavigationState.Rerouting))
        assertEquals(66, transport.navWrites.last()[1].toInt() and 0xFF)
        c.endReroute(rerouteId)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(transport.navWrites.last().contentEquals(TbtFrame.stop()))

        c.linkLost()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertFalse(c.clearAcknowledged)
        assertEquals(DashboardOutput.UNKNOWN_LINK_DOWN, c.output)
    }

    @Test
    fun rejectedStatusDoesNotAlterDeliveryAndNonBajajDriverRunsThroughCoordinator() {
        val clock = ManualClock()
        val transport = RecordingTransport()
        val c = SessionCoordinator(clock, SessionConfiguration(statusProfile = GeneralStatusProfile.LEGACY_55))
        val events = mutableListOf<ClusterWriteEvent>()
        c.onWriteEvent = { events.add(it) }
        val pump = ClusterWritePump(transport, clock, responseLink())
        c.linkReady(pump)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        events.clear()
        repeat(3) { i ->
            if (i != 0) {
                clock.advance(5.seconds)
                c.tick()
            }
            assertEquals(ClusterChannel.STATUS, pump.inFlightChannel)
            pump.didCompleteWrite(ClusterChannel.STATUS, false)
            assertEquals(DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED, c.delivery)
        }
        assertEquals(List(3) { ClusterWriteEvent.Failed(ClusterChannel.STATUS) }, events)

        // Hero driver uses 2-packet clear and keeps coordinator honest.
        val heroTransport = RecordingTransport()
        val hero = HeroDriver()
        val hc = SessionCoordinator(clock)
        val hp = ClusterWritePump(heroTransport, clock, responseLink(), clearPackets = hero.clear, numbered = hero::numbered)
        hc.linkReady(hp, driver = hero)
        assertEquals(DashboardDelivery.CLEAR_PENDING, hc.delivery)
        hp.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        hp.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(3, heroTransport.navWrites.size)
        assertTrue(heroTransport.navWrites[0].contentEquals(hero.clear[0]))
        assertTrue(heroTransport.navWrites[1].contentEquals(hero.clear[1]))
        assertEquals('3'.code, heroTransport.navWrites[2][1].toInt() and 0xFF)
        assertTrue(hc.clearAcknowledged)
    }

    @Test
    fun nextDeadlineAndDeliveryStatesTrackClearGuidanceAndTimeout() {
        val clock = ManualClock()
        val transport = RecordingTransport()
        val c = SessionCoordinator(clock)
        assertEquals(DashboardDelivery.LINK_DOWN, c.delivery)
        assertNull(c.nextDeadline)
        val pump = ClusterWritePump(transport, clock, responseLink())
        c.linkReady(pump)
        assertEquals(DashboardDelivery.CLEAR_PENDING, c.delivery)
        assertEquals(MonotonicInstant(3.seconds), c.nextDeadline)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED, c.delivery)
        assertNull(c.nextDeadline)

        c.beginSession(SessionId())
        c.receive(activeSnapshot(c, clock))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(MonotonicInstant(800.milliseconds), c.nextDeadline)

        c.endSession()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(c.showDiagnosticFrame(TbtFrame.start()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        c.clearDiagnosticFrame()
        assertEquals(DashboardDelivery.CLEAR_PENDING, c.delivery)
        assertFalse(c.clearAcknowledged)
        clock.advance(3.seconds)
        c.tick()
        assertEquals(DashboardDelivery.DELIVERY_UNCERTAIN, c.delivery)
    }

    @Test
    fun rideHealthCoversPriorityBoundariesArrivedIndoorsAndSpeakerAction() {
        fun input(
            position: RideHealthInput.Position = RideHealthInput.Position.Measured(1.seconds, 8.0),
            state: NavigationState = NavigationState.Active,
            route: RideHealthInput.RouteStatus = RideHealthInput.RouteStatus.Ok,
            link: RideHealthInput.Link = RideHealthInput.Link.READY,
            delivery: DashboardDelivery = DashboardDelivery.GUIDANCE_SUBMITTED,
            intent: DashboardIntent = DashboardIntent.Clear(ClearReason.NoSession),
            voice: RideHealthInput.Voice = RideHealthInput.Voice.Ok,
            phase: RideHealthInput.Phase = RideHealthInput.Phase.NAVIGATING
        ) = RideHealthInput(phase, position, state, intent, route, link, delivery, voice)

        // Healthy
        val ok = RideHealthEvaluator.evaluate(input())
        assertTrue(ok.directionEligible && ok.severity == RideHealth.Severity.OK && ok.items.isEmpty())

        // Priority order: position > route > dashboard > voice
        val ordered = RideHealthEvaluator.evaluate(
            input(
                position = RideHealthInput.Position.PermissionDenied,
                route = RideHealthInput.RouteStatus.Failed("No route found."),
                link = RideHealthInput.Link.DOWN,
                voice = RideHealthInput.Voice.Held("Headset disconnected.")
            )
        )
        assertEquals(
            listOf(RideHealth.Kind.POSITION, RideHealth.Kind.ROUTE, RideHealth.Kind.DASHBOARD, RideHealth.Kind.VOICE),
            ordered.items.map { it.kind }
        )
        assertEquals(RideHealth.Action.OPEN_SETTINGS, ordered.primary.action)
        assertFalse(ordered.directionEligible)

        // Exact accuracy and age boundaries
        assertTrue(RideHealthEvaluator.evaluate(input(RideHealthInput.Position.Measured(1.seconds, 50.0))).directionEligible)
        assertFalse(RideHealthEvaluator.evaluate(input(RideHealthInput.Position.Measured(1.seconds, 50.1))).directionEligible)
        assertFalse(RideHealthEvaluator.evaluate(input(RideHealthInput.Position.Measured(5.seconds, 8.0))).directionEligible)
        assertTrue(RideHealthEvaluator.evaluate(input(RideHealthInput.Position.Measured(4999.milliseconds, 8.0))).directionEligible)
        listOf(Double.NaN, -1.0, Double.POSITIVE_INFINITY, 1e300).forEach { acc ->
            val h = RideHealthEvaluator.evaluate(input(RideHealthInput.Position.Measured(1.seconds, acc)))
            assertFalse(h.directionEligible)
            assertEquals(RideHealth.Kind.POSITION, h.primary.kind)
        }

        // Arrived indoors with bike disconnected stays arrived and healthy.
        val arrived = RideHealthEvaluator.evaluate(
            input(
                position = RideHealthInput.Position.Measured(600.seconds, 8.0),
                state = NavigationState.Arrived,
                link = RideHealthInput.Link.DOWN,
                voice = RideHealthInput.Voice.Held("Headset disconnected.")
            )
        )
        assertTrue(arrived.directionEligible && arrived.items.isEmpty())
        assertEquals(RideHealth.Action.OPEN_SETTINGS, RideHealthEvaluator.evaluate(input(RideHealthInput.Position.PermissionDenied, state = NavigationState.Arrived)).primary.action)

        // Speaker action only when speakerCanHelp
        assertEquals(
            RideHealth.Action.ALLOW_SPEAKER,
            RideHealthEvaluator.evaluate(input(voice = RideHealthInput.Voice.Held("Headset disconnected.", speakerCanHelp = true))).items.last().action
        )
        assertNull(
            RideHealthEvaluator.evaluate(input(voice = RideHealthInput.Voice.Held("Voice paused.", speakerCanHelp = false))).items.last().action
        )

        // Confirmations
        assertEquals(RideHealth.Action.CONFIRM_LEG, RideHealthEvaluator.evaluate(input(phase = RideHealthInput.Phase.AT_STOP)).primary.action)
        assertEquals(RideHealth.Action.RESUME_RIDE, RideHealthEvaluator.evaluate(input(phase = RideHealthInput.Phase.RECOVERY_OFFERED)).primary.action)
    }
}
