package com.clusternav.core.link

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.LinkValidationResult
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.ReconnectPolicy
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class LinkTests {
    private class FakeTransport(
        var maxWriteLength: Int = 185,
        override var canSendWriteWithoutResponse: Boolean = true,
        override val reportsWithoutResponseCompletion: Boolean = false,
        var acceptWrite: (ByteArray, ClusterChannel, WriteMode) -> Boolean = { _, _, _ -> true }
    ) : ClusterWriteTransport {
        val writes = mutableListOf<Triple<ByteArray, ClusterChannel, WriteMode>>()
        override fun maximumWriteLength(mode: WriteMode): Int = maxWriteLength
        override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
            if (!acceptWrite(bytes, channel, mode)) return false
            writes.add(Triple(bytes, channel, mode))
            return true
        }
    }

    @Test
    fun gattValidationChecksRequiredNavigationAndOptionalStatus() {
        val missing = ClusterGATT.validate(false, null, null) { 185 }
        assertEquals(LinkValidationResult.Err(BikeLinkFailure.ServiceNotFound), missing)

        val tooSmall = ClusterGATT.validate(true, CharacteristicProperties.WRITE, null) { 20 }
        assertEquals(LinkValidationResult.Err(BikeLinkFailure.WriteLengthTooSmall(48, 20)), tooSmall)

        val noStatusRoom = ClusterGATT.validate(
            true,
            CharacteristicProperties.WRITE or CharacteristicProperties.WRITE_WITHOUT_RESPONSE,
            CharacteristicProperties.WRITE_WITHOUT_RESPONSE
        ) { 50 }
        assertEquals(
            LinkValidationResult.Ok(ClusterLinkInfo(WriteMode.WITH_RESPONSE, null, 50)),
            noStatusRoom
        )

        val ok = ClusterGATT.validate(
            true,
            CharacteristicProperties.WRITE,
            CharacteristicProperties.WRITE_WITHOUT_RESPONSE
        ) { 100 }
        assertEquals(
            LinkValidationResult.Ok(ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITHOUT_RESPONSE, 100)),
            ok
        )
    }

    @Test
    fun colourBajajDetectionMatchesN160Finding() {
        assertFalse(ClusterGATT.isColourBajajCluster(setOf(ClusterGATT.NAVIGATION, ClusterGATT.PLAYLIST)))
        assertTrue(ClusterGATT.isColourBajajCluster(setOf(ClusterGATT.FAVOURITES)))
        assertTrue(ClusterGATT.isColourBajajCluster(setOf(ClusterGATT.RECENT_CALLS)))
    }

    @Test
    fun pumpSerializesAcknowledgedWritesAndClearsSupersedeNavigation() {
        val clock = ManualClock()
        val transport = FakeTransport()
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITH_RESPONSE, 185)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        val turnFrame = TbtFrame.encode(
            TbtFields(TbtFields.FrameType.NAVIGATION, ClusterIcon.TURN_LEFT, true, 250, 4_000, 10, 15, text = "MG Rd")
        )
        assertFalse(turnFrame.contentEquals(TbtFrame.stop()))
        pump.submitNavigation(TbtFrame.start())
        pump.submitNavigation(turnFrame)
        assertEquals(1, transport.writes.size)
        pump.submitClear()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(2, transport.writes.size)
        assertTrue(transport.writes[1].first.contentEquals(TbtFrame.stop()))
        assertFalse(transport.writes.any { it.first.contentEquals(turnFrame) })
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(events.contains(ClusterWriteEvent.ClearAcknowledged))
    }

    @Test
    fun writeTimeoutStallsPumpAndIgnoresLateAnswers() {
        val clock = ManualClock()
        val transport = FakeTransport()
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, null, 185),
            writeTimeout = 3.seconds
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        pump.submitClear()
        clock.advanceSeconds(3)
        pump.tick()
        assertTrue(pump.stalled)
        assertTrue(events.contains(ClusterWriteEvent.TimedOut(ClusterChannel.NAVIGATION)))

        val countBefore = transport.writes.size
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        pump.submitNavigation(TbtFrame.start())
        assertEquals(countBefore, transport.writes.size)
        assertFalse(events.contains(ClusterWriteEvent.ClearAcknowledged))
    }

    @Test
    fun supersededClearDoesNotReportClearAcknowledged() {
        val clock = ManualClock()
        val transport = FakeTransport()
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, null, 185)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        pump.submitClear()
        pump.submitClear()
        assertEquals(1, transport.writes.size)
        assertTrue(transport.writes[0].first.contentEquals(TbtFrame.stop()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertFalse(events.contains(ClusterWriteEvent.ClearAcknowledged))
        assertEquals(2, transport.writes.size)
        assertTrue(transport.writes[1].first.contentEquals(TbtFrame.stop()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(1, events.count { it == ClusterWriteEvent.ClearAcknowledged })

        // Failed clear auto-retries and never claims ClearAcknowledged until retry succeeds.
        events.clear()
        val beforeRetry = transport.writes.size
        pump.submitClear()
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        assertFalse(events.contains(ClusterWriteEvent.ClearAcknowledged))
        assertEquals(beforeRetry + 2, transport.writes.size)
        assertTrue(transport.writes.last().first.contentEquals(TbtFrame.stop()))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(1, events.count { it == ClusterWriteEvent.ClearAcknowledged })

        // Three consecutive navigation failures emit Unhealthy(3).
        events.clear()
        val navFrame = TbtFrame.encode(TbtFields(TbtFields.FrameType.NAVIGATION, ClusterIcon.TURN_RIGHT, true, 120, 1_000, 10, 0))
        repeat(3) {
            pump.submitNavigation(navFrame)
            pump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        }
        assertTrue(events.contains(ClusterWriteEvent.Unhealthy(3)))
    }

    @Test
    fun multiPacketUnitCompletesWithoutInterleavingUnlessCleared() {
        val clock = ManualClock()
        val transport = FakeTransport()
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, WriteMode.WITH_RESPONSE, 185)
        )
        val p1 = byteArrayOf(1)
        val p2 = byteArrayOf(2)
        val p3 = byteArrayOf(3)
        val status = byteArrayOf(9)

        pump.submitNavigation(listOf(p1, p2, p3))
        pump.submitStatus(status)
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(2, transport.writes.size)
        assertTrue(transport.writes[1].first.contentEquals(p2))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(transport.writes[2].first.contentEquals(p3))
        pump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertTrue(transport.writes[3].first.contentEquals(status))
    }

    @Test
    fun oversizedPacketRejectsWholeUnitWithoutFragmentation() {
        val clock = ManualClock()
        val transport = FakeTransport(maxWriteLength = 10)
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITH_RESPONSE, null, 10)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        pump.submitNavigation(listOf(ByteArray(4), ByteArray(12)))
        assertTrue(transport.writes.isEmpty())
        assertEquals(listOf(ClusterWriteEvent.RejectedTooLarge(ClusterChannel.NAVIGATION, 12, 10)), events)
    }

    @Test
    fun lifecycleTracksEpochsAndRetryBudget() {
        val lifecycle = BikeLinkLifecycle()
        val policy = ReconnectPolicy(step = 1.seconds, cap = 5.seconds, maxAttempts = 3)
        val first = lifecycle.begin("bike-a")
        assertNull(first.replaced)
        assertTrue(lifecycle.validated("bike-a", first.epoch))
        assertFalse(lifecycle.validated("bike-a", first.epoch))

        val r1 = lifecycle.end("bike-a", BikeLinkLifecycle.EndReason.Interrupted, policy)
        assertEquals(BikeLinkLifecycle.EndAction.Retry(1, 1.seconds), r1)
        assertNull(lifecycle.end("bike-a", BikeLinkLifecycle.EndReason.Interrupted, policy))

        val switched = lifecycle.begin("bike-b")
        assertEquals("bike-a", switched.replaced)
        assertEquals(0, lifecycle.retryAttempt)

        val r2 = lifecycle.end("bike-b", BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.ServiceNotFound), policy)
        assertEquals(BikeLinkLifecycle.EndAction.Fail(BikeLinkFailure.ServiceNotFound), r2)
    }

    @Test
    fun writeCompletionRouterArbitratesRawAndPumpWrites() {
        val router = WriteCompletionRouter()
        assertEquals(
            WriteCompletionRouter.BeginResult.ChannelBusy,
            router.beginRaw(ClusterGATT.NAVIGATION, pumpBusyOn = ClusterChannel.NAVIGATION)
        )
        val reg = router.beginRaw(ClusterGATT.NAVIGATION, pumpBusyOn = null) as WriteCompletionRouter.BeginResult.Registered
        assertTrue(router.holds(ClusterChannel.NAVIGATION))
        assertEquals(WriteCompletionRouter.Owner.Raw(reg.id), router.complete(ClusterGATT.NAVIGATION.lowercase()))
        assertFalse(router.holds(ClusterChannel.NAVIGATION))
        assertEquals(WriteCompletionRouter.Owner.Pump(ClusterChannel.NAVIGATION), router.complete(ClusterGATT.NAVIGATION))
        assertNotNull(WriteCompletionRouter.channelFor(ClusterGATT.GENERAL_STATUS))
    }

    @Test
    fun refusedWriteWithoutResponseNeverReportsClearHandedOffAndRetries() {
        val clock = ManualClock()
        var accept = false
        val transport = FakeTransport(acceptWrite = { _, _, _ -> accept })
        val pump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, null, 185)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        pump.submitClear()
        assertTrue(transport.writes.isEmpty())
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff), "Refused write without response must NEVER report ClearHandedOff")
        assertTrue(events.contains(ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION)))

        accept = true
        assertNotNull(pump.nextDeadline, "Expected a retry deadline for the refused clear")
        clock.advance(pump.nextDeadline!! - clock.now)
        pump.tick()
        assertEquals(1, transport.writes.size)
        assertTrue(transport.writes[0].first.contentEquals(TbtFrame.stop()))
        assertTrue(events.contains(ClusterWriteEvent.ClearHandedOff))
    }

    @Test
    fun withoutResponseCompletionWaitsRetriesSingleAndMultiPacketClearAndSignalsUnhealthy() {
        val clock = ManualClock()
        val transport = FakeTransport(reportsWithoutResponseCompletion = true)
        val singlePump = ClusterWritePump(
            transport,
            clock,
            ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, null, 185)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        singlePump.onEvent = { events.add(it) }
        singlePump.submitClear()
        assertEquals(1, transport.writes.size)
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))
        singlePump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))
        assertEquals(2, transport.writes.size)
        singlePump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(1, events.count { it == ClusterWriteEvent.ClearHandedOff })

        val multiTransport = FakeTransport(reportsWithoutResponseCompletion = true)
        val multiPump = ClusterWritePump(
            multiTransport,
            clock,
            ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, null, 185),
            clearPackets = listOf(byteArrayOf(1), byteArrayOf(2))
        )
        val multiEvents = mutableListOf<ClusterWriteEvent>()
        multiPump.onEvent = { multiEvents.add(it) }
        multiPump.submitClear()
        multiPump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertFalse(multiEvents.contains(ClusterWriteEvent.ClearHandedOff))
        multiPump.didCompleteWrite(ClusterChannel.NAVIGATION, false)
        assertFalse(multiEvents.contains(ClusterWriteEvent.ClearHandedOff))
        // Retry restarts from packet 1.
        assertTrue(multiTransport.writes.last().first.contentEquals(byteArrayOf(1)))
        multiPump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        multiPump.didCompleteWrite(ClusterChannel.NAVIGATION, true)
        assertEquals(1, multiEvents.count { it == ClusterWriteEvent.ClearHandedOff })

        // Three consecutive failures emit Unhealthy(3).
        multiEvents.clear()
        multiPump.submitClear()
        repeat(3) { multiPump.didCompleteWrite(ClusterChannel.NAVIGATION, false) }
        assertTrue(multiEvents.contains(ClusterWriteEvent.Unhealthy(3)))
    }
}
