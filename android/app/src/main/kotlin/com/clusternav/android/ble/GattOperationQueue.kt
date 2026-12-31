package com.clusternav.android.ble

import com.clusternav.core.domain.BluetoothUuid
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.link.ClusterChannel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Serializes all Android `BluetoothGatt` operations so strictly one operation is in flight
 * at a time. Android's BLE stack permits only one pending read, write, descriptor write,
 * MTU request, service discovery, or RSSI read per connection.
 */
class GattOperationQueue(
    private val clock: RideClock,
    private val onIdle: () -> Unit = {},
    private val onDeferredFailure: (GattOp) -> Unit = {},
    private val onTimeout: (GattOp) -> Unit = {},
    private val onOpStarted: () -> Unit = {}
) {
    sealed class GattOp {
        abstract val kind: Kind
        abstract val timeout: Duration
        abstract val start: () -> Boolean

        enum class Kind {
            MTU,
            DISCOVER_SERVICES,
            DESCRIPTOR_WRITE,
            READ,
            WRITE,
            READ_RSSI
        }

        class RequestMtu(
            override val timeout: Duration = 5.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.MTU
        }

        class DiscoverServices(
            override val timeout: Duration = 15.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.DISCOVER_SERVICES
        }

        class WriteDescriptor(
            val uuid: String,
            override val timeout: Duration = 3.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.DESCRIPTOR_WRITE
        }

        class ReadCharacteristic(
            val uuid: String,
            val isSession: Boolean,
            override val timeout: Duration = 3.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.READ
        }

        class WriteCharacteristic(
            val uuid: String,
            val channel: ClusterChannel?,
            val mode: WriteMode,
            val source: WriteSource,
            val rawId: Int? = null,
            override val timeout: Duration = 3.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.WRITE
        }

        class ReadRemoteRssi(
            override val timeout: Duration = 3.seconds,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.READ_RSSI
        }
    }

    enum class WriteSource {
        PUMP,
        SESSION,
        RAW,
        TRIPPER
    }

    private val pending = ArrayDeque<GattOp>()
    var inFlight: GattOp? = null
        private set
    private var inFlightStartedAt: MonotonicInstant? = null

    val isBusy: Boolean
        get() = inFlight != null || pending.isNotEmpty()

    fun hasActiveOrQueued(kind: GattOp.Kind): Boolean =
        inFlight?.kind == kind || pending.any { it.kind == kind }

    val nextDeadline: MonotonicInstant?
        get() {
            val op = inFlight ?: return null
            val started = inFlightStartedAt ?: return null
            return started + op.timeout
        }

    /**
     * Dispatches immediately if the GATT bus is completely idle; returns `false` without
     * queueing if busy or if Android rejected the initiation.
     */
    fun tryDispatchImmediate(op: GattOp): Boolean {
        if (isBusy) return false
        inFlight = op
        inFlightStartedAt = clock.now
        val started = runCatching { op.start() }.getOrDefault(false)
        if (!started) {
            if (inFlight === op) {
                inFlight = null
                inFlightStartedAt = null
            }
            return false
        }
        if (inFlight === op) {
            onOpStarted()
        }
        return true
    }

    /**
     * Starts [op] immediately if idle, or enqueues it behind the current GATT operation.
     * Returns `false` only if the bus was idle and Android immediately rejected [op].
     */
    fun enqueue(op: GattOp): Boolean {
        if (inFlight == null && pending.isEmpty()) {
            inFlight = op
            inFlightStartedAt = clock.now
            val started = runCatching { op.start() }.getOrDefault(false)
            if (!started) {
                if (inFlight === op) {
                    inFlight = null
                    inFlightStartedAt = null
                }
                return false
            }
            if (inFlight === op) {
                onOpStarted()
            }
            return true
        }
        pending.addLast(op)
        return true
    }

    fun completeWrite(uuid: String, drain: Boolean = true): GattOp.WriteCharacteristic? =
        completeIf(drain) { it is GattOp.WriteCharacteristic && BluetoothUuid.matches(it.uuid, uuid) }
            as? GattOp.WriteCharacteristic

    fun completeRead(uuid: String, drain: Boolean = true): GattOp.ReadCharacteristic? =
        completeIf(drain) { it is GattOp.ReadCharacteristic && BluetoothUuid.matches(it.uuid, uuid) }
            as? GattOp.ReadCharacteristic

    fun completeDescriptorWrite(uuid: String, drain: Boolean = true): GattOp.WriteDescriptor? =
        completeIf(drain) {
            it is GattOp.WriteDescriptor &&
                (uuid.isEmpty() || BluetoothUuid.matches(it.uuid, uuid))
        } as? GattOp.WriteDescriptor

    fun completeMtu(drain: Boolean = true): GattOp.RequestMtu? =
        completeIf(drain) { it is GattOp.RequestMtu } as? GattOp.RequestMtu

    fun completeDiscoverServices(drain: Boolean = true): GattOp.DiscoverServices? =
        completeIf(drain) { it is GattOp.DiscoverServices } as? GattOp.DiscoverServices

    fun completeReadRssi(drain: Boolean = true): GattOp.ReadRemoteRssi? =
        completeIf(drain) { it is GattOp.ReadRemoteRssi } as? GattOp.ReadRemoteRssi

    fun advance() {
        drain()
    }

    private fun completeIf(drain: Boolean, matches: (GattOp) -> Boolean): GattOp? {
        val current = inFlight ?: return null
        if (!matches(current)) return null
        inFlight = null
        inFlightStartedAt = null
        if (drain) drain()
        return current
    }

    fun tick(): GattOp? {
        val current = inFlight ?: return null
        val started = inFlightStartedAt ?: return null
        if (clock.now < started + current.timeout) return null
        inFlight = null
        inFlightStartedAt = null
        onTimeout(current)
        drain()
        return current
    }

    fun clear() {
        inFlight = null
        inFlightStartedAt = null
        pending.clear()
    }

    private fun drain() {
        while (inFlight == null) {
            val next = pending.removeFirstOrNull() ?: break
            inFlight = next
            inFlightStartedAt = clock.now
            val started = runCatching { next.start() }.getOrDefault(false)
            if (started) {
                if (inFlight === next) {
                    onOpStarted()
                }
                return
            }
            if (inFlight === next) {
                inFlight = null
                inFlightStartedAt = null
            }
            onDeferredFailure(next)
        }
        if (inFlight == null && pending.isEmpty()) {
            onIdle()
        }
    }
}
