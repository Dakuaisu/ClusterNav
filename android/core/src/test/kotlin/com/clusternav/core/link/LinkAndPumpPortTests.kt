package com.clusternav.core.link

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.ReconnectPolicy
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LinkAndPumpPortTests {
    private class FakeTransport(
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

    private fun navFrame(icon: Int, step: Int): ByteArray =
        TbtFrame.encode(TbtFields(TbtFields.FrameType.NAVIGATION, icon, true, step, 5_000, 10, 0))

    private fun responseLink() = ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITH_RESPONSE, 244)

    @Test
    fun heldCompletionCoalescesIntermediateGuidanceFrames() {
        val clock = ManualClock()
        val transport = FakeTransport()
        val pump = ClusterWritePump(transport, clock, responseLink())
        pump.submitNavigation(navFrame(ClusterIcon.STRAIGHT, 1_000))
        assertEquals(1, transport.writes.size)
        for (i in 1..20) {
            clock.advance(100.milliseconds)
            pump.tick()
            pump.submitNavigation(navFrame(ClusterIcon.TURN_LEFT, 1_000 - i * 10))
        }
        assertEquals(1, transport.writes.size)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(2, transport.writes.size)
        assertTrue(transport.writes[1].first.contentEquals(navFrame(ClusterIcon.TURN_LEFT, 800)))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(pump.isIdle)
    }

    @Test
    fun threeConsecutiveFailuresEmitUnhealthyOnceAndClearAutoRetriesOnFailure() {
        val transport = FakeTransport()
        val pump = ClusterWritePump(transport, ManualClock(), responseLink())
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }
        listOf(300, 290, 280, 270).forEach { step ->
            pump.submitNavigation(navFrame(ClusterIcon.TURN_LEFT, step))
            pump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        }
        assertEquals(
            listOf(
                ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION),
                ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION),
                ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION),
                ClusterWriteEvent.Unhealthy(3),
                ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION)
            ),
            events
        )

        val retryTransport = FakeTransport()
        val retryPump = ClusterWritePump(retryTransport, ManualClock(), responseLink())
        val retryEvents = mutableListOf<ClusterWriteEvent>()
        retryPump.onEvent = { retryEvents.add(it) }
        retryPump.submitClear()
        retryPump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        assertEquals(2, retryTransport.navWrites.size)
        assertTrue(retryTransport.navWrites.all { it.contentEquals(TbtFrame.stop()) })
        retryPump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(
            listOf(ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION), ClusterWriteEvent.ClearAcknowledged),
            retryEvents
        )
        assertTrue(retryPump.isIdle)
    }

    @Test
    fun clearCutsOffMultiPacketUnitAndNewerGuidanceReplacesFailedClear() {
        val transport = FakeTransport()
        val pump = ClusterWritePump(transport, ManualClock(), responseLink())
        pump.submitNavigation(listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3)))
        pump.submitClear()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(2, transport.navWrites.size)
        assertTrue(transport.navWrites[0].contentEquals(byteArrayOf(1)))
        assertTrue(transport.navWrites[1].contentEquals(TbtFrame.stop()))

        val t2 = FakeTransport()
        val p2 = ClusterWritePump(t2, ManualClock(), responseLink())
        val fresh = navFrame(ClusterIcon.TURN_LEFT, 300)
        p2.submitClear()
        p2.submitNavigation(fresh)
        p2.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        assertTrue(t2.navWrites[1].contentEquals(fresh))
    }

    @Test
    fun withoutResponseChannelTimeoutsAndStatusProceedsWhenNavFull() {
        val clock = ManualClock()
        val transport = FakeTransport(canSendWriteWithoutResponse = false)
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, WriteMode.WITH_RESPONSE, 244)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        pump.submitNavigation(byteArrayOf(1))
        pump.submitStatus(byteArrayOf(9))
        assertEquals(1, transport.writes.size)
        assertTrue(transport.writes[0].first.contentEquals(byteArrayOf(9)))
        pump.didCompleteWrite(ClusterChannel.STATUS, true)
        assertEquals(MonotonicInstant(3.seconds), pump.nextDeadline)
        clock.advance(2.seconds)
        pump.submitNavigation(byteArrayOf(2))
        assertEquals(MonotonicInstant(3.seconds), pump.nextDeadline)
        clock.advance(1.seconds)
        pump.tick()
        assertEquals(listOf(ClusterWriteEvent.TimedOut(ClusterChannel.NAVIGATION)), events)
        assertTrue(pump.stalled)
        assertNull(pump.nextDeadline)
    }

    @Test
    fun resetAndLifecycleDisconnectForgetReconnectMatchBounds() {
        val transport = FakeTransport()
        val pump = ClusterWritePump(transport, ManualClock(), responseLink())
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }
        pump.submitClear()
        pump.reset()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(events.isEmpty())
        assertTrue(pump.isIdle)

        val policy = ReconnectPolicy()
        assertEquals(1.seconds, policy.delayBeforeAttempt(1))
        assertEquals(4.seconds, policy.delayBeforeAttempt(4))
        assertEquals(5.seconds, policy.delayBeforeAttempt(20))
        assertEquals(5.seconds, policy.delayBeforeAttempt(300))
        assertNull(policy.delayBeforeAttempt(301))

        val lifecycle = BikeLinkLifecycle()
        val first = lifecycle.begin("bike-1")
        assertTrue(lifecycle.validated("bike-1", first.epoch))
        assertFalse(lifecycle.validated("bike-1", first.epoch))
        assertEquals(
            BikeLinkLifecycle.EndAction.Fail(BikeLinkFailure.ServiceNotFound),
            lifecycle.end("bike-1", BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.ServiceNotFound), policy)
        )
        assertTrue(ClusterGATT.isColourBajajCluster(setOf(ClusterGATT.FAVOURITES)))
    }
}
