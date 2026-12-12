package app.orubus.exwa.data

/**
 * JNI bridge into the Rust core (libexwa_core.so).
 * The core owns the WhatsApp multidevice session, the Noise transport,
 * the session store and the local socket API server.
 */
object ExwaCore {
    init {
        System.loadLibrary("exwa_core")
    }

    /** Start the engine. Returns the local API port, or -1 on failure. */
    external fun nativeStart(configJson: String): Int

    /** One-shot synchronous request routed straight to the API router. */
    external fun nativeRequest(json: String): String

    external fun nativeStop()

    external fun nativeVersion(): String

    val version: String
        get() = runCatching { nativeVersion() }.getOrDefault("unknown")

    fun start(configJson: String): Int = nativeStart(configJson)

    fun stop() = nativeStop()

    fun request(json: String): String = nativeRequest(json)
}
