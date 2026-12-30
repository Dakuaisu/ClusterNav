package com.clusternav.core.link

import com.clusternav.core.domain.BluetoothUuid
import com.clusternav.core.domain.ClusterGATT

class WriteCompletionRouter(
    channels: Map<String, ClusterChannel> = mapOf(
        ClusterGATT.NAVIGATION to ClusterChannel.NAVIGATION,
        ClusterGATT.GENERAL_STATUS to ClusterChannel.STATUS
    )
) {
    sealed class Owner {
        data class Raw(val id: Int) : Owner()
        data class Pump(val channel: ClusterChannel) : Owner()
        data object None : Owner()
    }

    sealed class BeginResult {
        data class Registered(val id: Int) : BeginResult()
        data object ChannelBusy : BeginResult()
    }

    private val channels: Map<String, ClusterChannel> = channels.mapKeys { BluetoothUuid.canonical(it.key) }
    private val raw = HashMap<String, ArrayDeque<Int>>()
    private var nextId = 0

    fun beginRaw(characteristic: String, pumpBusyOn: ClusterChannel?): BeginResult {
        val key = BluetoothUuid.canonical(characteristic)
        val channel = channels[key]
        if (channel != null && channel == pumpBusyOn) return BeginResult.ChannelBusy
        nextId += 1
        raw.getOrPut(key) { ArrayDeque() }.addLast(nextId)
        return BeginResult.Registered(nextId)
    }

    fun hasRawPending(characteristic: String): Boolean =
        raw[BluetoothUuid.canonical(characteristic)]?.isNotEmpty() == true

    fun holds(channel: ClusterChannel): Boolean =
        channels.any { (uuid, ch) -> ch == channel && hasRawPending(uuid) }

    fun isPending(id: Int): Boolean =
        raw.values.any { id in it }

    fun cancelRaw(id: Int): Boolean {
        val it = raw.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.remove(id)) {
                if (entry.value.isEmpty()) it.remove()
                return true
            }
        }
        return false
    }

    fun complete(characteristic: String): Owner {
        val key = BluetoothUuid.canonical(characteristic)
        val queue = raw[key]
        if (queue != null && queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (queue.isEmpty()) raw.remove(key)
            return Owner.Raw(id)
        }
        return channels[key]?.let { Owner.Pump(it) } ?: Owner.None
    }

    fun reset() {
        raw.clear()
    }

    companion object {
        fun channelFor(characteristic: String): ClusterChannel? = when (BluetoothUuid.canonical(characteristic)) {
            BluetoothUuid.canonical(ClusterGATT.NAVIGATION) -> ClusterChannel.NAVIGATION
            BluetoothUuid.canonical(ClusterGATT.GENERAL_STATUS) -> ClusterChannel.STATUS
            else -> null
        }
    }
}
