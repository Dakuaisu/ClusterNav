package com.clusternav.android.ble

import com.clusternav.core.domain.WriteMode
import com.clusternav.core.link.ClusterChannel

/**
 * Serializes all Android `BluetoothGatt` operations so strictly one operation is in flight
 * at a time. Android's BLE stack permits only one pending read, write, descriptor write,
 * MTU request, service discovery, or RSSI read per connection.
 */
class GattOperationQueue(
    private val onIdle: () -> Unit = {},
    private val onDeferredFailure: (GattOp) -> Unit = {}
) {
    sealed class GattOp {
        abstract val kind: Kind
        abstract val start: () -> Boolean

        enum class Kind {
            MTU,
            DISCOVER_SERVICES,
            DESCRIPTOR_WRITE,
            READ,
            WRITE,
            READ_RSSI
        }

        class RequestMtu(override val start: () -> Boolean) : GattOp() {
            override val kind = Kind.MTU
        }

        class DiscoverServices(override val start: () -> Boolean) : GattOp() {
            override val kind = Kind.DISCOVER_SERVICES
        }

        class WriteDescriptor(val uuid: String, override val start: () -> Boolean) : GattOp() {
            override val kind = Kind.DESCRIPTOR_WRITE
        }

        class ReadCharacteristic(
            val uuid: String,
            val isSession: Boolean,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.READ
        }

        class WriteCharacteristic(
            val uuid: String,
            val channel: ClusterChannel?,
            val mode: WriteMode,
            val source: WriteSource,
            override val start: () -> Boolean
        ) : GattOp() {
            override val kind = Kind.WRITE
        }

        class ReadRemoteRssi(override val start: () -> Boolean) : GattOp() {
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

    val isBusy: Boolean
        get() = inFlight != null || pending.isNotEmpty()

    /**
     * Dispatches immediately if the GATT bus is completely idle; returns `false` without
     * queueing if busy or if Android rejected the initiation. Used for
     * [WriteMode.WITHOUT_RESPONSE] pump writes so [ClusterWritePump] never reports a
     * clear as handed off before Android actually accepts it.
     */
    fun tryDispatchImmediate(op: GattOp): Boolean {
        if (isBusy) return false
        val started = runCatching { op.start() }.getOrDefault(false)
        if (!started) return false
        inFlight = op
        return true
    }

    /**
     * Starts [op] immediately if idle, or enqueues it behind the current GATT operation.
     * Returns `false` only if the bus was idle and Android immediately rejected [op].
     */
    fun enqueue(op: GattOp): Boolean {
        if (inFlight == null && pending.isEmpty()) {
            val started = runCatching { op.start() }.getOrDefault(false)
            if (!started) return false
            inFlight = op
            return true
        }
        pending.addLast(op)
        return true
    }

    /**
     * Marks the active GATT operation of [kind] completed, advances the queue, and notifies
     * [onIdle] once the bus is free again. Returns the completed [GattOp] (if matched).
     */
    fun complete(kind: GattOp.Kind): GattOp? {
        val current = inFlight
        if (current == null || current.kind != kind) return null
        inFlight = null
        drain()
        return current
    }

    fun clear() {
        inFlight = null
        pending.clear()
    }

    private fun drain() {
        while (inFlight == null) {
            val next = pending.removeFirstOrNull() ?: break
            val started = runCatching { next.start() }.getOrDefault(false)
            if (started) {
                inFlight = next
                return
            }
            onDeferredFailure(next)
        }
        if (inFlight == null && pending.isEmpty()) {
            onIdle()
        }
    }
}
