package com.clusternav.core.link

import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.protocol.TbtFrame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

enum class ClusterChannel {
    NAVIGATION,
    STATUS
}

interface ClusterWriteTransport {
    fun maximumWriteLength(mode: WriteMode): Int
    val canSendWriteWithoutResponse: Boolean
    val reportsWithoutResponseCompletion: Boolean get() = false
    fun canWrite(mode: WriteMode): Boolean =
        mode == WriteMode.WITH_RESPONSE || canSendWriteWithoutResponse
    fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean
}

sealed class ClusterWriteEvent {
    data class RejectedTooLarge(val channel: ClusterChannel, val size: Int, val maximum: Int) : ClusterWriteEvent()
    data class Failed(val channel: ClusterChannel) : ClusterWriteEvent()
    data class TimedOut(val channel: ClusterChannel) : ClusterWriteEvent()
    data object ClearAcknowledged : ClusterWriteEvent()
    data object ClearHandedOff : ClusterWriteEvent()
    data class Unhealthy(val consecutiveFailures: Int) : ClusterWriteEvent()
}

class ClusterWritePump(
    private val transport: ClusterWriteTransport,
    private val clock: RideClock,
    link: ClusterLinkInfo,
    private val writeTimeout: Duration = 3.seconds,
    private val unhealthyThreshold: Int = 3,
    private val clearPackets: List<ByteArray> = listOf(TbtFrame.stop()),
    private val numbered: ((ByteArray, Int) -> ByteArray)? = null,
    private val clearRetryDelay: Duration = 250.milliseconds
) {
    var onEvent: ((ClusterWriteEvent) -> Unit)? = null
    var onProgress: (() -> Unit)? = null
    var isChannelHeld: ((ClusterChannel) -> Boolean)? = null

    private val navigationMode: WriteMode = link.navigationWriteMode
    private val statusMode: WriteMode? = link.statusWriteMode

    private var pendingClear = false
    private var pendingNavigation: List<ByteArray>? = null
    private var continuation: Pair<List<ByteArray>, Boolean>? = null
    private val pendingSetup = ArrayDeque<ByteArray>()
    private var pendingKeepalive: ByteArray? = null
    private var sentPackets = 0
    private var pendingStatus: ByteArray? = null
    private var inFlight: InFlight? = null
    private var blocked: Blocked? = null
    private var clearRetryAt: MonotonicInstant? = null
    private var lastServed: ClusterChannel? = null
    private var consecutiveFailures = 0
    private var pumping = false

    var stalled: Boolean = false
        private set

    private data class InFlight(
        val channel: ClusterChannel,
        val isClear: Boolean,
        val endsClear: Boolean,
        val startedAt: MonotonicInstant,
        val mode: WriteMode
    )

    private data class Blocked(
        val channel: ClusterChannel,
        val since: MonotonicInstant
    )

    private data class PendingWrite(
        val channel: ClusterChannel,
        val bytes: ByteArray,
        val isClear: Boolean,
        val kind: Kind = Kind.MAIN
    ) {
        enum class Kind { MAIN, REST, SETUP, KEEPALIVE }
    }

    val isIdle: Boolean
        get() = inFlight == null && !pendingClear && pendingNavigation == null &&
            pendingStatus == null && continuation == null && pendingSetup.isEmpty() &&
            pendingKeepalive == null

    val nextDeadline: MonotonicInstant?
        get() {
            if (stalled) return null
            val earliestWrite = listOfNotNull(inFlight?.startedAt, blocked?.since).minOrNull()?.plus(writeTimeout)
            return listOfNotNull(earliestWrite, clearRetryAt).minOrNull()
        }

    val isNavigationWaiting: Boolean
        get() = pendingNavigation != null

    val clearPacketCount: Int
        get() = clearPackets.size

    val hasWriteInFlight: Boolean
        get() = inFlight != null

    val inFlightChannel: ClusterChannel?
        get() = inFlight?.channel

    fun submitNavigation(frame: ByteArray) = submitNavigation(listOf(frame))

    fun submitNavigation(packets: List<ByteArray>) {
        if (packets.isEmpty()) return
        pendingNavigation = packets
        pump()
    }

    fun submitSetup(packets: List<ByteArray>) {
        pendingSetup.addAll(packets)
        pump()
    }

    fun submitKeepalive(packet: ByteArray) {
        pendingKeepalive = packet
        pump()
    }

    fun submitClear() {
        pendingNavigation = null
        continuation = null
        clearRetryAt = null
        pendingClear = true
        pump()
    }

    fun submitStatus(packet: ByteArray) {
        if (statusMode == null) return
        pendingStatus = packet
        pump()
    }

    fun didCompleteWrite(channel: ClusterChannel, success: Boolean) {
        val current = inFlight
        if (stalled || current == null || current.channel != channel) return
        inFlight = null
        if (success) {
            if (channel == ClusterChannel.NAVIGATION) consecutiveFailures = 0
            if (current.endsClear && !pendingClear) {
                val event = if (current.mode == WriteMode.WITH_RESPONSE) {
                    ClusterWriteEvent.ClearAcknowledged
                } else {
                    ClusterWriteEvent.ClearHandedOff
                }
                onEvent?.invoke(event)
            }
        } else {
            continuation = null
            retryIfClear(current.isClear)
            recordFailure(ClusterWriteEvent.Failed(channel), channel)
        }
        pump()
        onProgress?.invoke()
    }

    fun transportReadyForWriteWithoutResponse() {
        clearRetryAt = null
        pump()
        onProgress?.invoke()
    }

    fun discardPendingStatus() {
        pendingStatus = null
    }

    fun channelReleased() {
        clearRetryAt = null
        pump()
        onProgress?.invoke()
    }

    fun tick() {
        if (stalled) return
        val retryDeadline = clearRetryAt
        if (retryDeadline != null && clock.now >= retryDeadline) {
            clearRetryAt = null
            pump()
            onProgress?.invoke()
        }
        if (inFlight == null && blocked != null) pump()
        val blockedNow = blocked
        if (blockedNow != null && (clock.now - blockedNow.since) >= writeTimeout) {
            blocked = null
            stalled = true
            recordFailure(ClusterWriteEvent.TimedOut(blockedNow.channel), blockedNow.channel)
            return
        }
        val current = inFlight ?: return
        if ((clock.now - current.startedAt) < writeTimeout) return
        inFlight = null
        continuation = null
        stalled = true
        retryIfClear(current.isClear)
        recordFailure(ClusterWriteEvent.TimedOut(current.channel), current.channel)
    }

    fun reset() {
        pendingClear = false
        pendingNavigation = null
        pendingStatus = null
        continuation = null
        pendingSetup.clear()
        pendingKeepalive = null
        inFlight = null
        blocked = null
        clearRetryAt = null
        lastServed = null
        consecutiveFailures = 0
        stalled = true
    }

    private fun retryIfClear(isClear: Boolean) {
        if (isClear && pendingNavigation == null) pendingClear = true
    }

    private fun recordFailure(event: ClusterWriteEvent, channel: ClusterChannel) {
        if (channel != ClusterChannel.NAVIGATION) {
            onEvent?.invoke(event)
            return
        }
        consecutiveFailures += 1
        onEvent?.invoke(event)
        if (consecutiveFailures == unhealthyThreshold) {
            onEvent?.invoke(ClusterWriteEvent.Unhealthy(consecutiveFailures))
        }
    }

    private fun mode(channel: ClusterChannel): WriteMode =
        if (channel == ClusterChannel.NAVIGATION) navigationMode else (statusMode ?: WriteMode.WITH_RESPONSE)

    private fun isReady(channel: ClusterChannel): Boolean =
        transport.canWrite(mode(channel))

    private fun pump() {
        if (pumping) return
        pumping = true
        try {
            while (!stalled && inFlight == null) {
                val next = nextWrite() ?: break
                val writeMode = mode(next.channel)
                val unit = if (next.kind == PendingWrite.Kind.MAIN) unitFor(next) else listOf(next.bytes)
                take(next)
                val maximum = transport.maximumWriteLength(writeMode)
                val maxSize = unit.maxOfOrNull { it.size } ?: 0
                if (maxSize > maximum) {
                    if (next.channel == ClusterChannel.NAVIGATION) continuation = null
                    onEvent?.invoke(ClusterWriteEvent.RejectedTooLarge(next.channel, maxSize, maximum))
                    continue
                }
                lastServed = next.channel
                val payload = numbered?.invoke(next.bytes, sentPackets) ?: next.bytes
                val waitsForCompletion = writeMode == WriteMode.WITH_RESPONSE || transport.reportsWithoutResponseCompletion
                // Set in-flight before write so synchronous mock acknowledgements are not dropped.
                if (waitsForCompletion) {
                    inFlight = InFlight(
                        channel = next.channel,
                        isClear = next.isClear,
                        endsClear = next.isClear && continuation == null,
                        startedAt = clock.now,
                        mode = writeMode
                    )
                }
                val accepted = transport.write(payload, next.channel, writeMode)
                if (!accepted) {
                    if (waitsForCompletion) {
                        inFlight = null
                    }
                    continuation = null
                    retryIfClear(next.isClear)
                    if (next.isClear && pendingClear && !stalled) {
                        clearRetryAt = clock.now + clearRetryDelay
                    }
                    recordFailure(ClusterWriteEvent.Failed(next.channel), next.channel)
                    break
                }
                if (next.isClear) clearRetryAt = null
                if (!waitsForCompletion && next.channel == ClusterChannel.NAVIGATION) {
                    consecutiveFailures = 0
                }
                sentPackets += 1
                if (!waitsForCompletion && next.isClear && continuation == null) {
                    onEvent?.invoke(ClusterWriteEvent.ClearHandedOff)
                }
            }
        } finally {
            pumping = false
            noteBlocked()
        }
    }

    private fun noteBlocked() {
        val waiting = when {
            stalled || inFlight != null -> null
            !isReady(ClusterChannel.NAVIGATION) && isChannelHeld?.invoke(ClusterChannel.NAVIGATION) != true && hasNavigationWork ->
                ClusterChannel.NAVIGATION
            !isReady(ClusterChannel.STATUS) && isChannelHeld?.invoke(ClusterChannel.STATUS) != true && pendingStatus != null ->
                ClusterChannel.STATUS
            else -> null
        }
        blocked = waiting?.let { ch ->
            blocked?.takeIf { it.channel == ch } ?: Blocked(ch, clock.now)
        }
    }

    private val hasNavigationWork: Boolean
        get() = continuation != null || pendingSetup.isNotEmpty() || pendingClear ||
            pendingKeepalive != null || pendingNavigation != null

    private fun unitFor(write: PendingWrite): List<ByteArray> = when {
        write.channel == ClusterChannel.STATUS -> listOf(write.bytes)
        write.isClear -> clearPackets
        else -> pendingNavigation.orEmpty()
    }

    private fun nextWrite(): PendingWrite? {
        val navHeld = (isChannelHeld?.invoke(ClusterChannel.NAVIGATION) == true) || !isReady(ClusterChannel.NAVIGATION)
        val statusHeld = (isChannelHeld?.invoke(ClusterChannel.STATUS) == true) || !isReady(ClusterChannel.STATUS)
        if (!navHeld) {
            val cont = continuation
            if (cont != null && cont.first.isNotEmpty()) {
                return PendingWrite(ClusterChannel.NAVIGATION, cont.first.first(), cont.second, PendingWrite.Kind.REST)
            }
            val setup = pendingSetup.firstOrNull()
            if (setup != null) {
                return PendingWrite(ClusterChannel.NAVIGATION, setup, false, PendingWrite.Kind.SETUP)
            }
        }
        if (pendingClear) {
            val retryWaiting = clearRetryAt != null && clock.now < clearRetryAt!!
            if (!navHeld && !retryWaiting && clearPackets.isNotEmpty()) {
                return PendingWrite(ClusterChannel.NAVIGATION, clearPackets.first(), true)
            }
            return if (statusHeld) null else pendingStatus?.let { PendingWrite(ClusterChannel.STATUS, it, false) }
        }
        val status = if (statusHeld) null else pendingStatus?.let { PendingWrite(ClusterChannel.STATUS, it, false) }
        val keepalive = pendingKeepalive
        if (!navHeld && keepalive != null) {
            return PendingWrite(ClusterChannel.NAVIGATION, keepalive, false, PendingWrite.Kind.KEEPALIVE)
        }
        val navigation = if (navHeld) {
            null
        } else {
            pendingNavigation?.firstOrNull()?.let { PendingWrite(ClusterChannel.NAVIGATION, it, false) }
        }
        return if (status != null && (navigation == null || lastServed == ClusterChannel.NAVIGATION)) {
            status
        } else {
            navigation
        }
    }

    private fun take(write: PendingWrite) {
        when (write.kind) {
            PendingWrite.Kind.SETUP -> {
                if (pendingSetup.isNotEmpty()) pendingSetup.removeFirst()
                return
            }
            PendingWrite.Kind.KEEPALIVE -> {
                pendingKeepalive = null
                return
            }
            PendingWrite.Kind.REST -> {
                val cont = continuation
                continuation = if (cont != null && cont.first.size > 1) {
                    cont.first.drop(1) to cont.second
                } else {
                    null
                }
                return
            }
            PendingWrite.Kind.MAIN -> Unit
        }
        when (write.channel) {
            ClusterChannel.NAVIGATION -> {
                val unit = if (write.isClear) clearPackets else pendingNavigation.orEmpty()
                continuation = if (unit.size > 1) unit.drop(1) to write.isClear else null
                if (write.isClear) pendingClear = false else pendingNavigation = null
            }
            ClusterChannel.STATUS -> pendingStatus = null
        }
    }
}
