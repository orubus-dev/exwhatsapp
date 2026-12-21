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
class ExwaSocket(val port: Int, internal val ipcKey: String) {

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 256)
    val events: SharedFlow<JSONObject> = _events

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val counter = AtomicLong(0)

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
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
        pending.values.forEach { it.cancel(SocketStopped()) }
        pending.clear()
        ws = null
        scope.cancel()
    }

    val isConnected: Boolean get() = ws != null

    /** Wait until OkHttp has completed the local WebSocket handshake. */
    suspend fun awaitConnected() {
        if (!shouldRun) start()
        while (shouldRun && scope.isActive) {
            if (ws != null) return
            delay(50)
        }
        throw IllegalStateException("core socket stopped before connecting")
    }

    private suspend fun connectLoop() {
        var backoff = 500L
        while (shouldRun && scope.isActive) {
            val opened = CompletableDeferred<Boolean>()
            val request = Request.Builder().url("ws://127.0.0.1:$port/api")
                .header("Authorization", "Bearer $ipcKey").build()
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
        // WebSocket callbacks are ordered. Do not schedule events on independent
        // coroutines where an update or call termination could overtake its offer.
        if (!_events.tryEmit(obj)) kotlinx.coroutines.runBlocking { _events.emit(obj) }
    }

    internal fun callFrames(token: String): suspend (JSONObject) -> JSONObject {
        require(token.isNotBlank())
        val live = checkNotNull(ws)
        return { frame ->
            if (!shouldRun || ws !== live) throw SocketStopped()
            sendRequest(live, "calls.frame", frame.put("token", token))
        }
    }

    suspend fun request(method: String, params: JSONObject = JSONObject()): JSONObject {
        awaitConnected()
        return sendRequest(checkNotNull(ws) { "core socket disconnected before request" }, method, params)
    }

    private suspend fun sendRequest(socket: WebSocket, method: String, params: JSONObject): JSONObject {
        val id = "r${counter.incrementAndGet()}"
        val payload = JSONObject()
            .put("id", id)
            .put("method", method)
            .put("params", params)
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        return try {
            check(socket.send(payload.toString())) { "core socket rejected request" }
            val timeout=when(method){
                "messages.voice","messages.media","status.post"->3900000L
                // The one-use ticket is consumed before the engine serializes the
                // result. Allow for large media on slower devices without retrying.
                "status.delete"->245000L
                "photo.open"->120000L
                else->60000L
            }
            withTimeout(timeout) { deferred.await() }
        } finally {
            pending.remove(id)
        }
    }
}

internal class SocketStopped : kotlinx.coroutines.CancellationException("Engine socket stopped")
