package com.clusternav.android.group

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process WebSocket relay test double implementing the exact rules of `relay/src/index.js`.
 */
class StrictFakeRelay(
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private data class Attachment(
        var at: Long,
        var second: Long = 0L,
        var count: Int = 0,
        var kept: String? = null,
        var keptAt: Long? = null,
        var last: String? = null
    )

    private class Client(val room: String, @Volatile var socket: WebSocket? = null, var attachment: Attachment)

    private val lock = Any()
    private val clientsByRoom = HashMap<String, MutableList<Client>>()

    val closeCodes = CopyOnWriteArrayList<Pair<Int, String>>()
    val receivedRawMessages = CopyOnWriteArrayList<String>()
    val rejectedBadMessages = AtomicInteger(0)
    val admittedCount = AtomicInteger(0)
    val server = MockWebServer()

    val hostAndPort: String
        get() = "${server.hostName}:${server.port}"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path?.substringBefore('?').orEmpty()
                val match = ROOM_PATH.matchEntire(path)
                    ?: return MockResponse().setResponseCode(404).setBody("Not found")
                if (request.method !in setOf("GET", "HEAD")) {
                    return MockResponse().setResponseCode(405).addHeader("allow", "GET, HEAD")
                }
                if (!request.getHeader("Upgrade").equals("websocket", ignoreCase = true)) {
                    return MockResponse().setResponseCode(426).setBody("Expected a WebSocket")
                }
                val room = match.groupValues[1]
                return MockResponse().withWebSocketUpgrade(roomListener(room))
            }
        }
    }

    fun start() {
        server.start()
    }

    fun close() {
        synchronized(lock) {
            clientsByRoom.values.flatten().forEach { runCatching { it.socket?.cancel() } }
            clientsByRoom.clear()
        }
        runCatching { server.shutdown() }
    }

    private fun roomListener(room: String) = object : WebSocketListener() {
        private var self: Client? = null

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val now = nowMs()
            val replayFrames = mutableListOf<String>()
            var rejectFull = false
            synchronized(lock) {
                val others = clientsByRoom.getOrPut(room) { mutableListOf() }
                if (others.size >= MAX_RIDERS) {
                    val quietest = others.minByOrNull { it.attachment.at }
                    if (quietest != null && now - quietest.attachment.at <= SILENT_MS) {
                        rejectFull = true
                    } else if (quietest != null) {
                        others.remove(quietest)
                        closeCodes.add(4003 to "silent")
                        runCatching { quietest.socket?.close(4003, "silent") }
                    }
                }
                if (!rejectFull) {
                    val client = Client(room = room, socket = webSocket, attachment = Attachment(at = now))
                    self = client
                    admittedCount.incrementAndGet()
                    for (other in others) {
                        val a = other.attachment
                        val candidates = listOf(a.kept to a.keptAt, a.last to a.at)
                        for ((msg, since) in candidates) {
                            if (msg != null && since != null) {
                                val held = maxOf(0L, now - since)
                                if (held < FORGET_MS) replayFrames.add("$held $msg")
                            }
                        }
                    }
                    others.add(client)
                }
            }
            if (rejectFull) {
                closeCodes.add(4001 to "group full")
                webSocket.close(4001, "group full")
                return
            }
            webSocket.send("relay $VERSION")
            replayFrames.forEach { webSocket.send(it) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            receivedRawMessages.add(text)
            val keep = text.startsWith("keep ")
            val message = if (keep) text.removePrefix("keep ") else text
            if (message.length > MAX_MESSAGE || !SEALED.matches(message)) {
                rejectedBadMessages.incrementAndGet()
                closeCodes.add(4002 to "bad message")
                removeClient(webSocket)
                webSocket.close(4002, "bad message")
                return
            }
            val now = nowMs()
            val second = now / 1000L
            val targets = mutableListOf<WebSocket>()
            var droppedForRate = false
            synchronized(lock) {
                val client = self ?: return
                val a = client.attachment
                val count = if (a.second == second) a.count + 1 else 1
                a.second = second
                a.count = count
                if (count > MAX_PER_SECOND) {
                    droppedForRate = true
                } else {
                    a.at = now
                    if (keep) {
                        a.kept = message
                        a.keptAt = now
                    } else {
                        a.last = message
                    }
                    val peers = clientsByRoom[room].orEmpty()
                    for (other in peers) {
                        if (other !== client) other.socket?.let(targets::add)
                    }
                }
            }
            if (droppedForRate) return
            for (peer in targets) {
                runCatching { peer.send("0 $message") }
            }
            webSocket.send("got ${message.take(16)}")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            removeClient(webSocket)
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            removeClient(webSocket)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            removeClient(webSocket)
        }

        private fun removeClient(webSocket: WebSocket) {
            synchronized(lock) {
                val list = clientsByRoom[room] ?: return
                list.removeAll { it.socket === webSocket }
                if (list.isEmpty()) clientsByRoom.remove(room)
            }
            self = null
        }
    }

    companion object {
        const val VERSION = 2
        const val MAX_RIDERS = 16
        const val MAX_MESSAGE = 2048
        const val MAX_PER_SECOND = 5
        const val SILENT_MS = 30_000L
        const val FORGET_MS = 3_600_000L
        private val ROOM_PATH = Regex("^/v1/room/([0-9a-f]{32})$")
        private val SEALED = Regex("^(?:[A-Za-z0-9+/]{4}){9,}(?:[A-Za-z0-9+/]{4}|[A-Za-z0-9+/]{3}=|[A-Za-z0-9+/]{2}==)$")
    }
}
