package com.clusternav.android.watch

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable

class WearDataLayerWatchLink(context: Context) : WatchLink, MessageClient.OnMessageReceivedListener {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dataClient by lazy { Wearable.getDataClient(appContext) }
    private val messageClient by lazy { Wearable.getMessageClient(appContext) }
    private val nodeClient by lazy { Wearable.getNodeClient(appContext) }

    @Volatile
    private var reachableNodes: List<String> = emptyList()
    private var started = false

    override val isReachable: Boolean
        get() = reachableNodes.isNotEmpty()

    override var onOkay: ((WatchOkay) -> Unit)? = null

    override fun start() {
        if (started) return
        started = true
        try {
            messageClient.addListener(this)
            refreshNodes()
        } catch (_: Exception) {
        }
    }

    fun refreshNodes() {
        try {
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                reachableNodes = nodes.filter { it.isNearby }.map { it.id }.ifEmpty { nodes.map { it.id } }
            }.addOnFailureListener {
                reachableNodes = emptyList()
            }
        } catch (_: Exception) {
            reachableNodes = emptyList()
        }
    }

    override fun update(snapshot: WatchSnapshot) {
        val bytes = WatchCodec.encode(WatchMessage.Snapshot(snapshot))
        try {
            val request = PutDataRequest.create(PATH_SNAPSHOT).apply {
                data = bytes
                setUrgent()
            }
            dataClient.putDataItem(request)
        } catch (_: Exception) {
        }
        refreshNodes()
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
        if (nodes.isEmpty()) return
        for (nodeId in nodes) {
            try {
                messageClient.sendMessage(nodeId, path, bytes)
            } catch (_: Exception) {
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != PATH_OKAY) return
        val decoded = WatchCodec.decode(event.data) as? WatchMessage.Okay ?: return
        mainHandler.post { onOkay?.invoke(decoded.value) }
    }

    companion object {
        const val PATH_SNAPSHOT = "/clusternav/snapshot"
        const val PATH_EVENT = "/clusternav/event"
        const val PATH_OKAY = "/clusternav/okay"
    }
}
