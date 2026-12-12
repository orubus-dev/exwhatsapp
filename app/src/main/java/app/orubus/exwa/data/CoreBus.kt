package app.orubus.exwa.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject

/**
 * App-wide handle on the core socket. The engine service owns the socket
 * instance; the UI and features talk to the core through this bus.
 */
object CoreBus {

    @Volatile
    private var attached: ExwaSocket? = null

    private val _idleEvents = MutableSharedFlow<JSONObject>(extraBufferCapacity = 8)
    val idleEvents: SharedFlow<JSONObject> = _idleEvents

    fun attach(socket: ExwaSocket) {
        attached = socket
        socket.start()
    }

    fun detach() {
        attached?.stop()
        attached = null
    }

    val connected: Boolean
        get() = attached?.isConnected == true

    /** Every live event pushed by the core (message.new, pair.updated, ...). */
    val events: SharedFlow<JSONObject>
        get() = attached?.events ?: idleEvents

    suspend fun request(method: String, params: JSONObject = JSONObject()): JSONObject {
        val s = attached ?: throw IllegalStateException("ex engine not running")
        return s.request(method, params)
    }

    fun apiPort(): Int = attached?.port ?: -1
}
