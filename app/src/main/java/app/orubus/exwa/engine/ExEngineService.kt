package app.orubus.exwa.engine

import app.orubus.exwa.Accounts

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.orubus.exwa.MainActivity
import app.orubus.exwa.R
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaCore
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.ExwaSocket
import app.orubus.exwa.notify.NotificationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest

enum class EngineState { STOPPED, STARTING, RUNNING, ERROR }

/**
 * The ex engine: a foreground service that keeps the Rust core alive.
 * It owns the WhatsApp session, the session store and the local socket
 * API server — everything stays on-device.
 */
open class ExEngineService : Service() {

    companion object {
        const val CH_ENGINE = "engine"

        private val _state = MutableStateFlow(EngineState.STOPPED)
        val state: StateFlow<EngineState> = _state.asStateFlow()

        @Volatile
        private var started = false

        fun start(ctx: Context,id:Int=Accounts.slot) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx, Intent(ctx, Accounts.service(id))
                )
            }
        }
    }

    private val ipcKey by lazy {
        val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        bytes.joinToString("") { "%02x".format(it) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        check(javaClass==Accounts.service())
        // the notification engine rides the same process + socket feed
        NotificationEngine.start(this, ExwaPrefs(this))
        // ---- resume the moment the network comes back ----------------------
        // data off / airplane mode / tunnel up: the session loop retries on
        // its own backoff, but a network-available nudge reconnects instantly
        runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch {
                        runCatching { CoreBus.request("session.reconnect") }
                    }
                }
            }
            netCallback = cb
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                cb
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            startForegroundCompat()
        }
        if (!started) {
            started = true
            _state.value = EngineState.STARTING
            scope.launch {
                // baileys-style live web version probe — the exact trick the
                // proven generators use; a stale version is one of the few
                // ways the edge stops answering pairing IQs. Hard-capped at
                // 2.5s so a black-holed probe never delays engine start.
                // A blocking resolver need not observe coroutine cancellation.
                // Await a service-owned job so even a stuck DNS request cannot
                // hold the engine startup coroutine past its deadline.
                val probe=scope.async(Dispatchers.IO){probeWaVersion()}
                val waVersion=try {
                    kotlinx.coroutines.withTimeoutOrNull(2500L){probe.await()}
                } finally {probe.cancel()}

                // retry the native start: a transient failure on cold boot
                // (store lock, fs lag) must never leave the app dead
                var port = -1
                if (!ExwaCore.available) {
                    // the device refused to load libexwa_core.so — say so and
                    // stop instead of retrying into the void
                    app.orubus.exwa.engine.CrashNet.log(
                        "engine.start: native core UNAVAILABLE — ${ExwaCore.loadErrorText}"
                    )
                } else for (attempt in 0 until 3) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    port = runCatching { ExwaCore.start(configJson(waVersion)) }.getOrElse { -1 }
                    app.orubus.exwa.engine.CrashNet.log(
                        "engine.start attempt=$attempt port=$port " +
                            "took=${android.os.SystemClock.elapsedRealtime() - t0}ms"
                    )
                    if (port > 0) {
                        val report=Accounts.files(this@ExEngineService).resolve("migration75.report")
                        if(report.isFile)runCatching {
                            android.util.Log.i("ExwaRecovery", "Prior migration, slot "+Accounts.slot+" "+report.readText().take(64))
                        }
                        break
                    }
                    kotlinx.coroutines.delay(700L * (attempt + 1))
                }

                if (port > 0) {
                    // publish the port — every other process (the UI) finds
                    // the engine through this file
                    CoreBus.writeEnginePort(this@ExEngineService, port, ipcKey)
                    val socket = ExwaSocket(port, ipcKey)
                    CoreBus.attach(socket)
                    scope.launch { app.orubus.exwa.ui.screens.collectStickers(applicationContext) }
                    scope.launch { app.orubus.exwa.ui.screens.preloadStatuses(applicationContext) }
                    scope.launch { app.orubus.exwa.data.StatusQueue(applicationContext).use{it.runEngine()} }
                    scope.launch { app.orubus.exwa.data.Outbox(applicationContext).use{it.runEngine()} }
                    scope.launch {
                        while(true){
                            runCatching{CoreBus.request("messages.expire")}
                            kotlinx.coroutines.delay(30000L)
                        }
                    }
                    _state.value = EngineState.RUNNING
                    // Apply changes even if Settings closes before the socket is ready.
                    ExwaPrefs(applicationContext).deliveryPrivacy.distinctUntilChanged().collectLatest { flags ->
                        while (true) {
                            try {
                                val reply = CoreBus.request("privacy.set", JSONObject()
                                    .put("antiDelete", flags.antiDelete)
                                    .put("hideReadReceipts", flags.hideReceipts)
                                    .put("ghostLastSeen",flags.presence)
                                    .put("inactiveReceipts",flags.inactive)
                                    .put("selectiveReceipts",flags.selective)
                                    .put("receiptChats",JSONObject(flags.receiptChats))
                                    .put("keep_status",flags.keepStatus)
                                    .put("anonymous_status",flags.anonymous)
                                    .put("hide_typing",flags.hideTyping)
                                    .put("hide_recording",flags.hideRecording)
                                    .put("hide_played",flags.hidePlayed))
                                if (reply.optBoolean("ok")) break
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                kotlin.coroutines.coroutineContext.ensureActive()
                            } catch (_: Exception) { }
                            kotlinx.coroutines.delay(1500)
                        }
                    }
                } else {
                    CoreBus.writeEnginePort(this@ExEngineService, 0)
                    // allow the next service start to retry — the UI status
                    // loop calls start() again when it sees ERROR
                    started = false
                    _state.value = EngineState.ERROR
                }
            }
        }
        return START_STICKY
    }

    /**
     * AUTOMATIC UNLINK IS GONE — and that is deliberate.
     *
     * This used to reconcile prefs against `pair.status` seconds after the
     * engine booted, and one cold read (store still opening, socket still
     * climbing, a transient lock) flipped `linked=false` — which threw the
     * user back to the login screen. Worst with data off: nothing in that
     * path ever needed to happen, yet the app looked freshly unlinked.
     *
     * The ONLY honest unregistration is the edge's own verdict: the core
     * emits `pair.failed` (reason=unlinked) when WhatsApp actually rejects
     * the device, and MainNav listens for that event. A network-less phone
     * now stays exactly where it was — linked, chats loaded, fully usable.
     */

    private fun configJson(waVersion: IntArray?): String {
        val cfg = JSONObject()
            .put("ipcKey", ipcKey)
            .put("dbPath", Accounts.files(this).resolve("exwa75.db").absolutePath)
            .put("mediaPath", Accounts.files(this).resolve("media").apply { mkdirs() }.absolutePath)
            .put("logsPath", Accounts.files(this).resolve("logs").apply { mkdirs() }.absolutePath)
        waVersion?.let {
            cfg.put("waVersion", org.json.JSONArray().put(it[0]).put(it[1]).put(it[2]))
        }
        return cfg.toString()
    }

    /**
     * Fetch the live web client version the way baileys does: GET sw.js and
     * pull the version tuple out of the service-worker source. Any failure
     * returns null and the core falls back to its built-in version.
     */
    private fun probeWaVersion(): IntArray? = runCatching {
        val client = OkHttpClient.Builder()
            .callTimeout(2400, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        val resp = client.newCall(
            Request.Builder()
                .url("https://web.whatsapp.com/sw.js?version=2.3000.1058503195")
                .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
                .build()
        ).execute()
        resp.use { r ->
            if(!r.isSuccessful)return@use null
            val body = r.peekBody(2L*1024*1024).string()
            val m = Regex("""\[?["'](\d{1,3})["']\s*,\s*["'](\d{1,4})["']\s*,\s*["'](\d{1,12})["']\s*\]?""")
                .find(body.substringAfterLast("VERSION"))
                ?: Regex("""["'](\d{1,3})["']\s*,\s*["'](\d{1,4})["']\s*,\s*["'](\d{1,12})["']""")
                    .findAll(body).lastOrNull()
            m?.groupValues?.takeIf { it.size >= 4 }?.drop(1)?.map { it.toInt() }?.toIntArray()
        }
    }.getOrNull()

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                100+Accounts.slot,
                notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(100+Accounts.slot, notification)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CH_ENGINE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.engine_notification_title)+" · "+Accounts.slot)
            .setContentText(getString(R.string.engine_notification_text))
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, Accounts.activity()),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    override fun onDestroy() {
        runCatching {
            netCallback?.let { cb ->
                getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(cb)
            }
        }
        PairGuard.end()
        runCatching { ExwaCore.stop() }
        CoreBus.writeEnginePort(this, 0)
        CoreBus.detach()
        scope.cancel()
        started = false
        _state.value = EngineState.STOPPED
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
