package com.clusternav.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

interface WearTransport {
    var onMessage: ((WatchMessage) -> Unit)?
    var onReachability: ((Boolean) -> Unit)?
    var onFailure: ((String) -> Unit)?
    fun start()
    fun stop() {}
    fun sendOkay(okay: WatchOkay): Boolean
}

class WearDataListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val app = application as? WearApplication
        try {
            if (app == null) return
            for (event in dataEvents) {
                if (event.type == DataEvent.TYPE_CHANGED && event.dataItem.uri.path == PATH_SNAPSHOT) {
                    val data = event.dataItem.data ?: continue
                    WatchCodec.decode(data)?.let { msg ->
                        app.container.transport.deliverMessage(msg, sourceNodeId = null)
                    }
                }
            }
        } finally {
            dataEvents.release()
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val app = application as? WearApplication ?: return
        if (messageEvent.path == PATH_SNAPSHOT || messageEvent.path == PATH_EVENT) {
            val sender = messageEvent.sourceNodeId.takeIf { it.isNotBlank() }
            WatchCodec.decode(messageEvent.data)?.let { msg ->
                app.container.transport.deliverMessage(msg, sender)
            }
        }
    }

    companion object {
        const val PHONE_CAPABILITY = "clusternav_phone"
        const val PATH_SNAPSHOT = "/clusternav/snapshot"
        const val PATH_EVENT = "/clusternav/event"
        const val PATH_OKAY = "/clusternav/okay"
    }
}

class PlayServicesWearTransport(context: Context) :
    WearTransport,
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
    private var lastSenderNodeId: String? = null
    @Volatile
    private var started = false

    override var onMessage: ((WatchMessage) -> Unit)? = null
    override var onReachability: ((Boolean) -> Unit)? = null
    override var onFailure: ((String) -> Unit)? = null

    fun deliverMessage(message: WatchMessage, sourceNodeId: String?) {
        if (!sourceNodeId.isNullOrBlank()) {
            val hadNodes = reachableNodes.isNotEmpty() || lastSenderNodeId != null
            lastSenderNodeId = sourceNodeId
            if (!hadNodes) {
                mainHandler.post { onReachability?.invoke(true) }
            }
        }
        mainHandler.post { onMessage?.invoke(message) }
    }

    override fun start() {
        if (started) return
        try {
            capabilityClient.addListener(this, WearDataListenerService.PHONE_CAPABILITY)
                .addOnFailureListener {
                    started = false
                    reachableNodes = emptyList()
                    lastSenderNodeId = null
                    mainHandler.post { onReachability?.invoke(false) }
                }
            started = true
            refreshNodes()
            hydrateLatestSnapshot()
        } catch (_: Exception) {
            started = false
            reachableNodes = emptyList()
            lastSenderNodeId = null
            mainHandler.post { onReachability?.invoke(false) }
        }
    }

    override fun stop() {
        started = false
        try {
            capabilityClient.removeListener(this)
        } catch (_: Exception) {
        }
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        updateNodes(capabilityInfo.nodes.map { it.id to it.isNearby })
    }

    private fun refreshNodes() {
        try {
            capabilityClient.getCapability(
                WearDataListenerService.PHONE_CAPABILITY,
                CapabilityClient.FILTER_REACHABLE
            ).addOnSuccessListener { info ->
                val nodes = info.nodes.map { it.id to it.isNearby }
                if (nodes.isNotEmpty()) {
                    updateNodes(nodes)
                } else {
                    queryConnectedNodesFallback()
                }
            }.addOnFailureListener {
                queryConnectedNodesFallback()
            }
        } catch (_: Exception) {
            queryConnectedNodesFallback()
        }
    }

    private fun queryConnectedNodesFallback() {
        try {
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                updateNodes(nodes.map { it.id to it.isNearby })
            }.addOnFailureListener {
                updateNodes(emptyList())
            }
        } catch (_: Exception) {
            updateNodes(emptyList())
        }
    }

    private fun updateNodes(nodes: List<Pair<String, Boolean>>) {
        val next = nodes.filter { it.second }.map { it.first }.ifEmpty { nodes.map { it.first } }
        reachableNodes = next
        if (next.isEmpty()) {
            lastSenderNodeId = null
        }
        val reachable = next.isNotEmpty()
        mainHandler.post { onReachability?.invoke(reachable) }
    }

    private fun hydrateLatestSnapshot() {
        try {
            dataClient.dataItems.addOnSuccessListener { buffer ->
                try {
                    for (item in buffer) {
                        if (item.uri.path == WearDataListenerService.PATH_SNAPSHOT) {
                            val bytes = item.data ?: continue
                            WatchCodec.decode(bytes)?.let { msg ->
                                // Cached offline DataItems must never latch reachability to true.
                                deliverMessage(msg, sourceNodeId = null)
                            }
                        }
                    }
                } finally {
                    buffer.release()
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun sendOkay(okay: WatchOkay): Boolean {
        val node = reachableNodes.firstOrNull() ?: lastSenderNodeId ?: return false
        val bytes = WatchCodec.encode(WatchMessage.Okay(okay))
        val incident = okay.incident
        return try {
            messageClient.sendMessage(node, WearDataListenerService.PATH_OKAY, bytes)
                .addOnFailureListener {
                    if (lastSenderNodeId == node) lastSenderNodeId = null
                    refreshNodes()
                    mainHandler.post { onFailure?.invoke(incident) }
                }
            true
        } catch (_: Exception) {
            if (lastSenderNodeId == node) lastSenderNodeId = null
            refreshNodes()
            false
        }
    }
}
