package com.clusternav.android.ble

import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.protocol.TbtFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GattOperationQueueTests {
    @Test
    fun singleOpInFlightGatesWriteWithoutResponseAndWaitsForCallbackBeforeNextPacket() {
        val clock = ManualClock()
        val dispatched = mutableListOf<String>()
        var acceptNextWrite = true
        lateinit var pump: ClusterWritePump
        val queue = GattOperationQueue(clock = clock, onIdle = { pump.transportReadyForWriteWithoutResponse() })

        val transport = object : ClusterWriteTransport {
            override fun maximumWriteLength(mode: WriteMode): Int = 185
            override val canSendWriteWithoutResponse: Boolean
                get() = !queue.isBusy

            override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
                val op = GattOperationQueue.GattOp.WriteCharacteristic(
                    uuid = "nav",
                    channel = channel,
                    mode = mode,
                    source = GattOperationQueue.WriteSource.PUMP,
                    start = {
                        if (!acceptNextWrite) {
                            false
                        } else {
                            dispatched.add("write:${bytes[0].toInt() and 0xFF}")
                            true
                        }
                    }
                )
                return if (mode == WriteMode.WITHOUT_RESPONSE) {
                    queue.tryDispatchImmediate(op)
                } else {
                    queue.enqueue(op)
                }
            }
        }

        val p1 = byteArrayOf(0x30, 0x01)
        val p2 = byteArrayOf(0x30, 0x02)
        pump = ClusterWritePump(
            transport = transport,
            clock = clock,
            link = ClusterLinkInfo(WriteMode.WITHOUT_RESPONSE, null, 185),
            clearPackets = listOf(p1, p2)
        )
        val events = mutableListOf<ClusterWriteEvent>()
        pump.onEvent = { events.add(it) }

        // Start a descriptor write first; bus is busy so clear MUST wait.
        assertTrue(queue.enqueue(GattOperationQueue.GattOp.WriteDescriptor("cccd") {
            dispatched.add("cccd")
            true
        }))
        assertFalse(transport.canSendWriteWithoutResponse)
        pump.submitClear()
        assertEquals(listOf("cccd"), dispatched)
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))

        // Descriptor completes -> packet 1 dispatches, bus flips busy again, NOT ClearHandedOff yet.
        queue.completeDescriptorWrite("cccd")
        assertEquals(listOf("cccd", "write:48"), dispatched)
        assertFalse(transport.canSendWriteWithoutResponse)
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))

        // Refuse packet 2 -> ClearHandedOff must NEVER fire.
        acceptNextWrite = false
        queue.completeWrite("nav")
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))
        assertTrue(events.contains(ClusterWriteEvent.Failed(ClusterChannel.NAVIGATION)))

        // Accept on retry -> scheduler deadline fires tick() (no manual transportReadyForWriteWithoutResponse) -> ClearHandedOff fires once!
        acceptNextWrite = true
        val retryDeadline = pump.nextDeadline
        assertTrue("Expected retry deadline after refused clear", retryDeadline != null)
        clock.advance(retryDeadline!! - clock.now)
        pump.tick()
        assertFalse(events.contains(ClusterWriteEvent.ClearHandedOff))
        queue.completeWrite("nav")
        assertTrue(events.contains(ClusterWriteEvent.ClearHandedOff))
    }

    @Test
    fun deferredWithResponseFailureReportsFailureAndResumesIdleCallback() {
        val clock = ManualClock()
        val failures = mutableListOf<GattOperationQueue.GattOp>()
        var idleCount = 0
        val queue = GattOperationQueue(
            clock = clock,
            onIdle = { idleCount++ },
            onDeferredFailure = { failures.add(it) }
        )
        assertTrue(queue.enqueue(GattOperationQueue.GattOp.ReadRemoteRssi { true }))
        assertTrue(
            queue.enqueue(
                GattOperationQueue.GattOp.WriteCharacteristic(
                    uuid = "nav",
                    channel = ClusterChannel.NAVIGATION,
                    mode = WriteMode.WITH_RESPONSE,
                    source = GattOperationQueue.WriteSource.PUMP,
                    start = { false }
                )
            )
        )
        queue.completeReadRssi()
        assertEquals(1, failures.size)
        assertFalse(queue.isBusy)
        assertEquals(1, idleCount)
    }

    @Test
    fun lostCallbackTimesOutAndUnblocksNextOperation() {
        val clock = ManualClock()
        val timedOut = mutableListOf<GattOperationQueue.GattOp>()
        var idleCount = 0
        val started = mutableListOf<String>()
        val queue = GattOperationQueue(
            clock = clock,
            onIdle = { idleCount++ },
            onTimeout = { timedOut.add(it) }
        )
        assertTrue(queue.enqueue(GattOperationQueue.GattOp.ReadRemoteRssi {
            started.add("rssi")
            true
        }))
        assertTrue(queue.enqueue(GattOperationQueue.GattOp.WriteCharacteristic(
            uuid = "nav",
            channel = ClusterChannel.NAVIGATION,
            mode = WriteMode.WITH_RESPONSE,
            source = GattOperationQueue.WriteSource.PUMP,
            start = {
                started.add("nav")
                true
            }
        )))
        clock.advance(kotlin.time.Duration.parse("2s"))
        assertTrue(queue.tick() == null)
        clock.advance(kotlin.time.Duration.parse("1s"))
        val expired = queue.tick()
        assertTrue(expired is GattOperationQueue.GattOp.ReadRemoteRssi)
        assertEquals(1, timedOut.size)
        assertEquals(listOf("rssi", "nav"), started)
        // Wrong UUID write callback must NOT complete nav write.
        assertTrue(queue.completeWrite("status") == null)
        assertTrue(queue.isBusy)
        assertTrue(queue.completeWrite("nav") != null)
        assertFalse(queue.isBusy)
        assertEquals(1, idleCount)
    }

    @Test
    fun disconnectedAndroidBleLinkReportsNotReadyToWriteWithoutResponse() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val clock = ManualClock()
        val coordinator = com.clusternav.core.session.SessionCoordinator(clock)
        val prefs = ctx.getSharedPreferences("test_ble_wwr", android.content.Context.MODE_PRIVATE)
        val link = AndroidBleLink(
            context = ctx,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(ctx)
        )
        assertFalse(link.canSendWriteWithoutResponse)
        link.close()
    }
}
