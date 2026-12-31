package com.clusternav.android.group

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.clusternav.core.group.RelayFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class GroupConnectionState {
    OFFLINE,
    CONNECTING,
    ONLINE
}

interface GroupTransportPort {
    val state: StateFlow<GroupConnectionState>
    val relayVersion: Int
    val hasTransportKeepAlive: Boolean get() = false
    var onConnecting: (() -> Unit)?
    var onMessage: ((String) -> Unit)?
    var onGot: ((String) -> Unit)?
    var onVersion: ((Int) -> Unit)?
    var onConnected: (() -> Unit)?
    var onDisconnected: ((Int?) -> Unit)?

    fun connect(roomHex: String)
    fun send(text: String, keep: Boolean = false): Boolean
    fun dropForReconnect() { disconnect() }
    fun disconnect()
}

class GroupTransport(
    private val context: Context,
    private val relayHost: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val scheme: String = "wss",
    clientOverride: OkHttpClient? = null
) : GroupTransportPort {
    private val client = clientOverride ?: OkHttpClient.Builder()
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    override val hasTransportKeepAlive: Boolean = true

    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var socket: WebSocket? = null
    private var room: String? = null
    private var closedByUser = true
    private var attempt = 0
    private var reconnectJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val _state = MutableStateFlow(GroupConnectionState.OFFLINE)
    override val state: StateFlow<GroupConnectionState> = _state.asStateFlow()

    override var relayVersion: Int = 1
        private set

    override var onConnecting: (() -> Unit)? = null
    override var onMessage: ((String) -> Unit)? = null
    override var onGot: ((String) -> Unit)? = null
    override var onVersion: ((Int) -> Unit)? = null
    override var onConnected: (() -> Unit)? = null
    override var onDisconnected: ((Int?) -> Unit)? = null

    override fun connect(roomHex: String) {
        if (relayHost.isBlank()) return
        disconnect()
        room = roomHex
        closedByUser = false
        attempt = 0
        openSocket()
        registerNetworkCallback()
    }

    override fun send(text: String, keep: Boolean): Boolean {
        val current = socket ?: return false
        val frame = if (keep && relayVersion >= 2) RelayFrame.keep(text) else text
        if (frame.length > MAX_FRAME_BYTES) return false
        return current.send(frame)
    }

    override fun dropForReconnect() {
        val old = socket
        socket = null
        old?.cancel()
        relayVersion = 1
        _state.value = GroupConnectionState.OFFLINE
        if (!closedByUser && room != null) {
            scheduleReconnect()
        }
    }

    override fun disconnect() {
        closedByUser = true
        reconnectJob?.cancel()
        reconnectJob = null
        val old = socket
        socket = null
        old?.close(1000, "Leaving group")
        room = null
        relayVersion = 1
        _state.value = GroupConnectionState.OFFLINE
        unregisterNetworkCallback()
    }

    private fun openSocket() {
        val activeRoom = room ?: return
        if (closedByUser || socket != null) return
        reconnectJob?.cancel()
        reconnectJob = null
        _state.value = GroupConnectionState.CONNECTING
        onConnecting?.invoke()
        val url = "$scheme://$relayHost/v1/room/$activeRoom"
        val req = Request.Builder().url(url).build()
        val created = client.newWebSocket(req, object : WebSocketListener() {
            private val dropped = AtomicBoolean(false)

            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (webSocket !== socket) return@launch
                    relayVersion = 1
                    _state.value = GroupConnectionState.ONLINE
                    onConnected?.invoke()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MAX_FRAME_BYTES) return
                scope.launch {
                    if (webSocket !== socket) return@launch
                    attempt = 0
                    when (val ctrl = RelayFrame.parse(text)) {
                        is RelayFrame.Version -> {
                            relayVersion = ctrl.number
                            onVersion?.invoke(ctrl.number)
                        }
                        is RelayFrame.Got -> onGot?.invoke(ctrl.id)
                        null -> onMessage?.invoke(text)
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(code, reason) }
                if (dropped.compareAndSet(false, true)) {
                    handleDrop(webSocket, code)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (dropped.compareAndSet(false, true)) {
                    handleDrop(webSocket, code)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (dropped.compareAndSet(false, true)) {
                    handleDrop(webSocket, response?.code)
                }
            }
        })
        socket = created
    }

    private fun handleDrop(webSocket: WebSocket, code: Int?) {
        scope.launch {
            if (webSocket !== socket) return@launch
            socket = null
            _state.value = GroupConnectionState.OFFLINE
            onDisconnected?.invoke(code)
            if (!closedByUser) scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delaySec = BACKOFF_SECONDS[minOf(attempt, BACKOFF_SECONDS.lastIndex)]
        attempt += 1
        reconnectJob = scope.launch {
            delay(delaySec * 1_000L)
            if (!closedByUser) openSocket()
        }
    }

    private fun registerNetworkCallback() {
        val cm = connectivity ?: return
        if (networkCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
                    scope.launch {
                        if (!closedByUser && socket == null) {
                            attempt = 0
                            reconnectJob?.cancel()
                            openSocket()
                        }
                    }
                }
            }
        }
        networkCallback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cm = connectivity ?: return
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val MAX_FRAME_BYTES = 8_192
        private val BACKOFF_SECONDS = longArrayOf(1, 2, 4, 8, 16, 30)
    }
}
