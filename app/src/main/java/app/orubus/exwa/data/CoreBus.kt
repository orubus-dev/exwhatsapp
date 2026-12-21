package app.orubus.exwa.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import app.orubus.exwa.Accounts

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File

/**
 * App-wide handle on the core socket. The engine core runs in its OWN
 * process (`:engine`) — the UI process must never load the native library,
 * because a native signal death in the core would otherwise take the whole
 * app down with it ("exwa keeps stopping", forever, with nothing the UI
 * could do about it). Each process owns its own [ExwaSocket] connection to
 * the core's local server, which accepts multiple clients.
 *
 * How the UI finds the engine: the engine process writes the port it opened
 * into `files/engine_port` (atomic tmp+rename). [ensureEngineSocket] reads
 * that file on demand and (re)attaches whenever the port changes.
 */
object CoreBus {

    @Volatile
    private var attached: ExwaSocket? = null

    @Volatile
    private var appCtx: Context? = null

    // One stable stream for the lifetime of this process. Returning
    // attached?.events from a getter is unsafe: a collector can subscribe
    // before attach() and remain bound to an idle flow forever.
    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 256)
    val events: SharedFlow<JSONObject> = _events

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var eventForwarder: Job? = null

    /** Called once from Application.onCreate in every process. */
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    @Synchronized
    fun attach(socket: ExwaSocket) {
        if (attached === socket) return
        eventForwarder?.cancel()
        eventForwarder = null
        attached?.stop()
        attached = socket
        socket.start()
        eventForwarder = scope.launch {
            socket.events.collect { event -> _events.emit(event) }
        }
    }

    @Synchronized
    fun detach() {
        eventForwarder?.cancel()
        eventForwarder = null
        attached?.stop()
        attached = null
    }

    val connected: Boolean
        get() = attached?.isConnected == true

    /** Every live event pushed by the core (message.new, pair.updated, ...). */
    // This never changes identity when the socket attaches or reconnects.

    /**
     * Make sure this process holds a socket to the live engine: read the
     * port file the engine keeps fresh and attach when it is new. Cheap,
     * idempotent, safe to call every status cycle.
     */
    private val portRefresh=Mutex()

    suspend fun ensureEngineSocket() {
        val ctx = appCtx ?: return
        // Serialize the read and adoption together. An older startup read
        // must never detach a socket already opened by a later request.
        portRefresh.withLock {
            val (port, key) = withContext(Dispatchers.IO) { readEnginePort(ctx) }
            useEnginePort(port, key)
        }
    }

    @Synchronized
    private fun useEnginePort(port: Int, key: String) {
        if (port <= 0) {
            // Engine is down or still starting. Drop the old transport;
            // collectors remain on the stable process-wide event stream.
            if (attached != null) detach()
            return
        }
        val cur = attached
        if (cur != null && cur.port == port && cur.ipcKey == key) return
        detach()
        attach(ExwaSocket(port,key))
    }

    suspend fun request(method: String, params: JSONObject = JSONObject()): JSONObject =
        withPingRecovery(method) { requestOnce(method,params) }

    // The start/accept response already established the account's socket.
    // Pin that connection for this call instead of reopening the port file
    // fifty times a second. Never replay media after the socket is replaced.
    internal fun callFrames(token: String): suspend (JSONObject) -> JSONObject =
        checkNotNull(attached).callFrames(token)

    private suspend fun requestOnce(method:String,params:JSONObject):JSONObject {
        // The engine runs in a separate process and publishes its port only
        // after the native server is listening. Wait for both that port and
        // the WebSocket handshake instead of failing the first UI request.
        val socket = withTimeout(20_000) {
            while (true) {
                ensureEngineSocket()
                val candidate = attached
                if (candidate != null && candidate.isConnected) return@withTimeout candidate
                delay(150)
            }
            error("unreachable")
        }
        return socket.request(method, params)
    }

    fun apiPort(): Int = attached?.port ?: -1

    // ---- the engine port file (engine process writes, UI process reads) --
    const val PORT_FILE = "engine_port"

    private fun readEnginePort(ctx: Context): Pair<Int,String> = runCatching {
        val f = File(Accounts.files(ctx), PORT_FILE)
        val raw = if (f.exists()) f.readText().trim() else ""
        val port = raw.substringBefore(' ').toIntOrNull() ?: -1
        val key = raw.substringAfter(' ', "")
        if (port in 1..65535 && key.length == 64) port to key else -1 to ""
    }.getOrDefault(-1 to "")

    /** The engine process publishes the port it opened. Atomic. */
    fun writeEnginePort(ctx: Context, port: Int, key: String = "") {
        runCatching {
            val dir = Accounts.files(ctx)
            val tmp = File(dir, "$PORT_FILE.tmp")
            tmp.writeText("$port $key")
            val dst = File(dir, PORT_FILE)
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
        }
    }
}

// Only a read-only health probe can be replayed. A cancelled write may have
// reached the engine even if the former socket never returned its response.
internal suspend fun <T> withPingRecovery(method:String, attempt:suspend ()->T):T {
    try {
        return attempt()
    } catch (stopped:SocketStopped) {
        if (method!="ping") throw stopped
        currentCoroutineContext().ensureActive()
    }
    return attempt()
}
