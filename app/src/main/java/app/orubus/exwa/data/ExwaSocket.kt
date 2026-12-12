package app.orubus.exwa.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Stable in-app socket channel to the Rust core.
 *
 * The core runs a WebSocket server on 127.0.0.1:<port> exposing API-like
 * endpoints. Requests flow up, typed events flow down automatically, and the
 * channel auto-reconnects so the UI and the ex engine never lose state.
 *
 * Wire format (JSON):
 *   request  -> {"id":"u12","method":"messages.send","params":{...}}
 *   response <- {"id":"u12","ok":true,"result":{...}}
 *   event    <- {"event":"message.new","data":{...}}
 */
class ExwaSocket(val port: Int) {

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 256)
    val events: SharedFlow<JSONObject> = _events

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val counter = AtomicLong(0)

    private var ws: WebSocket? = null
    private var shouldRun = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        if (shouldRun) return
        shouldRun = true
        scope.launch { connectLoop() }
    }

    fun stop() {
        shouldRun = false
        runCatching { ws?.close(1000, "client stopping") }
        scope.cancel()
    }

    val isConnected: Boolean get() = ws != null

    private suspend fun connectLoop() {
        var backoff = 500L
        while (shouldRun && scope.isActive) {
            val opened = CompletableDeferred<Boolean>()
            val request = Request.Builder().url("ws://127.0.0.1:$port/api").build()
            val socket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    ws = webSocket
                    backoff = 500L
                    opened.complete(true)
                    emitEvent(JSONObject().put("event", "socket.opened"))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleFrame(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (ws === webSocket) ws = null
                    opened.complete(false)
                    emitEvent(JSONObject().put("event", "socket.closed"))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (ws === webSocket) ws = null
                    opened.complete(false)
                }
            })

            opened.await()
            // hold the connection open until it dies; OkHttp fires onFailure
            while (shouldRun && socket.send("""{"id":"keep","method":"ping"}""") && ws === socket) {
                delay(15_000)
            }
            runCatching { socket.close(1000, null) }
            if (shouldRun && scope.isActive) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(10_000L)
            }
        }
    }

    private fun handleFrame(text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id = obj.optString("id", "")
        if (id.isNotEmpty() && pending.containsKey(id)) {
            pending.remove(id)?.complete(obj)
        } else if (obj.has("event")) {
            emitEvent(obj)
        }
    }

    private fun emitEvent(obj: JSONObject) {
        scope.launch { _events.emit(obj) }
    }

    suspend fun request(method: String, params: JSONObject = JSONObject()): JSONObject {
        val id = "r${counter.incrementAndGet()}"
        val payload = JSONObject()
            .put("id", id)
            .put("method", method)
            .put("params", params)
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val socket = ws ?: throw IllegalStateException("core socket not connected")
        socket.send(payload.toString())
        return withTimeout(60_000) { deferred.await() }
    }
}
