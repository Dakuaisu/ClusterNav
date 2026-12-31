package com.clusternav.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.util.concurrent.CopyOnWriteArraySet

interface WearTransport {
    var onMessage: ((WatchMessage) -> Unit)?
    var onReachability: ((Boolean) -> Unit)?
    var onFailure: ((String) -> Unit)?
    fun start()
    fun stop() {}
    fun sendOkay(okay: WatchOkay): Boolean
}

internal object WearMessageBus {
    private val listeners = CopyOnWriteArraySet<(WatchMessage) -> Unit>()

    fun register(listener: (WatchMessage) -> Unit) {
        listeners.add(listener)
    }

    fun unregister(listener: (WatchMessage) -> Unit) {
        listeners.remove(listener)
    }

    fun dispatch(message: WatchMessage) {
        listeners.forEach { it(message) }
    }
}

class WearDataListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type == DataEvent.TYPE_CHANGED && event.dataItem.uri.path == PATH_SNAPSHOT) {
                val data = event.dataItem.data ?: continue
                WatchCodec.decode(data)?.let { WearMessageBus.dispatch(it) }
            }
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == PATH_SNAPSHOT || messageEvent.path == PATH_EVENT) {
            WatchCodec.decode(messageEvent.data)?.let { WearMessageBus.dispatch(it) }
        }
    }

    companion object {
        const val PATH_SNAPSHOT = "/clusternav/snapshot"
        const val PATH_EVENT = "/clusternav/event"
        const val PATH_OKAY = "/clusternav/okay"
    }
}

class PlayServicesWearTransport(context: Context) :
    WearTransport,
    MessageClient.OnMessageReceivedListener,
    DataClient.OnDataChangedListener {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dataClient by lazy { Wearable.getDataClient(appContext) }
    private val messageClient by lazy { Wearable.getMessageClient(appContext) }
    private val nodeClient by lazy { Wearable.getNodeClient(appContext) }
    private var reachableNodes: List<String> = emptyList()
    private val busListener: (WatchMessage) -> Unit = { msg ->
        mainHandler.post { onMessage?.invoke(msg) }
    }

    override var onMessage: ((WatchMessage) -> Unit)? = null
    override var onReachability: ((Boolean) -> Unit)? = null
    override var onFailure: ((String) -> Unit)? = null

    override fun start() {
        WearMessageBus.register(busListener)
        try {
            messageClient.addListener(this)
            dataClient.addListener(this)
            refreshNodes()
        } catch (_: Exception) {
            mainHandler.post { onReachability?.invoke(false) }
        }
    }

    override fun stop() {
        WearMessageBus.unregister(busListener)
        try {
            messageClient.removeListener(this)
            dataClient.removeListener(this)
        } catch (_: Exception) {
        }
    }

    private fun refreshNodes() {
        try {
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                reachableNodes = nodes.filter { it.isNearby }.map { it.id }.ifEmpty { nodes.map { it.id } }
                mainHandler.post { onReachability?.invoke(reachableNodes.isNotEmpty()) }
            }.addOnFailureListener {
                reachableNodes = emptyList()
                mainHandler.post { onReachability?.invoke(false) }
            }
        } catch (_: Exception) {
            reachableNodes = emptyList()
            mainHandler.post { onReachability?.invoke(false) }
        }
    }

    override fun sendOkay(okay: WatchOkay): Boolean {
        val node = reachableNodes.firstOrNull() ?: return false
        val bytes = WatchCodec.encode(WatchMessage.Okay(okay))
        val incident = okay.incident
        return try {
            messageClient.sendMessage(node, WearDataListenerService.PATH_OKAY, bytes)
                .addOnFailureListener {
                    mainHandler.post { onFailure?.invoke(incident) }
                }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WearDataListenerService.PATH_SNAPSHOT ||
            event.path == WearDataListenerService.PATH_EVENT
        ) {
            WatchCodec.decode(event.data)?.let { msg ->
                mainHandler.post { onMessage?.invoke(msg) }
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type == DataEvent.TYPE_CHANGED &&
                event.dataItem.uri.path == WearDataListenerService.PATH_SNAPSHOT
            ) {
                val bytes = event.dataItem.data ?: continue
                WatchCodec.decode(bytes)?.let { msg ->
                    mainHandler.post { onMessage?.invoke(msg) }
                }
            }
        }
    }
}
