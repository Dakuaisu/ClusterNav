package com.clusternav.android.watch

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable

class WearDataLayerWatchLink(context: Context) :
    WatchLink,
    MessageClient.OnMessageReceivedListener,
    CapabilityClient.OnCapabilityChangedListener {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dataClient by lazy { Wearable.getDataClient(appContext) }
    private val messageClient by lazy { Wearable.getMessageClient(appContext) }
    private val nodeClient by lazy { Wearable.getNodeClient(appContext) }
    private val capabilityClient by lazy { Wearable.getCapabilityClient(appContext) }

    @Volatile
    private var reachableNodes: List<String> = emptyList()
    @Volatile
    private var started = false

    override val isReachable: Boolean
        get() = reachableNodes.isNotEmpty()

    override var onOkay: ((WatchOkay) -> Unit)? = null
    override var onReachabilityChanged: ((Boolean) -> Unit)? = null

    override fun start() {
        if (started) return
        try {
            messageClient.addListener(this)
                .addOnSuccessListener {
                    started = true
                    refreshNodes()
                }
                .addOnFailureListener {
                    started = false
                }
            capabilityClient.addListener(this, WATCH_CAPABILITY)
                .addOnFailureListener {
                    refreshNodes()
                }
        } catch (_: Exception) {
            started = false
        }
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        updateNodes(capabilityInfo.nodes.map { it.id to it.isNearby })
    }

    fun refreshNodes(onResolved: ((List<String>) -> Unit)? = null) {
        try {
            capabilityClient.getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { info ->
                    val capNodes = info.nodes.map { it.id to it.isNearby }
                    if (capNodes.isNotEmpty()) {
                        updateNodes(capNodes)
                        onResolved?.invoke(reachableNodes)
                    } else {
                        queryConnectedNodesFallback(onResolved)
                    }
                }
                .addOnFailureListener {
                    queryConnectedNodesFallback(onResolved)
                }
        } catch (_: Exception) {
            queryConnectedNodesFallback(onResolved)
        }
    }

    private fun queryConnectedNodesFallback(onResolved: ((List<String>) -> Unit)?) {
        try {
            nodeClient.connectedNodes
                .addOnSuccessListener { nodes ->
                    updateNodes(nodes.map { it.id to it.isNearby })
                    onResolved?.invoke(reachableNodes)
                }
                .addOnFailureListener {
                    updateNodes(emptyList())
                    onResolved?.invoke(emptyList())
                }
        } catch (_: Exception) {
            updateNodes(emptyList())
            onResolved?.invoke(emptyList())
        }
    }

    private fun updateNodes(nodes: List<Pair<String, Boolean>>) {
        val wasReachable = reachableNodes.isNotEmpty()
        val next = nodes.filter { it.second }.map { it.first }.ifEmpty { nodes.map { it.first } }
        reachableNodes = next
        val nowReachable = next.isNotEmpty()
        if (wasReachable != nowReachable) {
            mainHandler.post { onReachabilityChanged?.invoke(nowReachable) }
        }
    }

    override fun update(snapshot: WatchSnapshot) = update(snapshot, urgent = false)

    override fun update(snapshot: WatchSnapshot, urgent: Boolean) {
        val bytes = WatchCodec.encode(WatchMessage.Snapshot(snapshot))
        try {
            val request = PutDataRequest.create(PATH_SNAPSHOT).apply {
                data = bytes
                if (urgent) setUrgent()
            }
            dataClient.putDataItem(request)
        } catch (_: Exception) {
        }
    }

    override fun sendSnapshot(snapshot: WatchSnapshot) {
        val bytes = WatchCodec.encode(WatchMessage.Snapshot(snapshot))
        sendToNodes(PATH_SNAPSHOT, bytes)
    }

    override fun send(event: WatchEvent) {
        val bytes = WatchCodec.encode(WatchMessage.Event(event))
        sendToNodes(PATH_EVENT, bytes)
    }

    private fun sendToNodes(path: String, bytes: ByteArray) {
        val nodes = reachableNodes
        if (nodes.isEmpty()) {
            refreshNodes { resolved ->
                for (nodeId in resolved) {
                    try {
                        messageClient.sendMessage(nodeId, path, bytes)
                            .addOnFailureListener { refreshNodes() }
                    } catch (_: Exception) {
                        refreshNodes()
                    }
                }
            }
            return
        }
        for (nodeId in nodes) {
            try {
                messageClient.sendMessage(nodeId, path, bytes)
                    .addOnFailureListener { refreshNodes() }
            } catch (_: Exception) {
                refreshNodes()
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != PATH_OKAY) return
        val decoded = WatchCodec.decode(event.data) as? WatchMessage.Okay ?: return
        mainHandler.post { deliverOkay(decoded.value) }
    }

    companion object {
        const val WATCH_CAPABILITY = "clusternav_watch"
        const val PATH_SNAPSHOT = "/clusternav/snapshot"
        const val PATH_EVENT = "/clusternav/event"
        const val PATH_OKAY = "/clusternav/okay"
    }
}
