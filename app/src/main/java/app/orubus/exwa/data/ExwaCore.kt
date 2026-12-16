package app.orubus.exwa.data

/**
 * JNI bridge into the Rust core (libexwa_core.so).
 * The core owns the WhatsApp multidevice session, the Noise transport,
 * the session store and the local socket API server.
 *
 * LOADING IS GUARDED: a device that cannot load the library (16KB-page
 * kernels, linker mismatches, sick storage under the extracted lib) used to
 * take the whole process down on first touch. Now [available] says it
 * plainly and the engine reports an honest ERROR state instead of dying.
 *
 * The UI process must NOT call any native function — the core runs in its
 * own `:engine` process so a native signal death there can never kill the
 * app. Only the engine service touches the externals.
 */
object ExwaCore {

    @Volatile
    var available: Boolean = false
        private set

    @Volatile
    private var loadError: String? = null

    init {
        runCatching { System.loadLibrary("exwa_core") }
            .onSuccess { available = true }
            .onFailure { e ->
                loadError = "${e.javaClass.simpleName}: ${e.message ?: "-"}"
            }
    }

    val loadErrorText: String? get() = loadError

    /** Start the engine. Returns the local API port, or -1 on failure. */
    external fun nativeStart(configJson: String): Int

    /** One-shot synchronous request routed straight to the API router. */
    external fun nativeRequest(json: String): String

    external fun nativeStop()

    external fun nativeVersion(): String

    val version: String
        get() = if (!available) "unavailable" else runCatching { nativeVersion() }.getOrDefault("unknown")

    fun start(configJson: String): Int {
        check(available) { "native core not available: $loadError" }
        return nativeStart(configJson)
    }

    fun stop() {
        if (available) runCatching { nativeStop() }
    }

    fun request(json: String): String {
        check(available) { "native core not available: $loadError" }
        return nativeRequest(json)
    }
}
