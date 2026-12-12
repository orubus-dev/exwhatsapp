package app.orubus.exwa.engine

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class EngineState { STOPPED, STARTING, RUNNING, ERROR }

/**
 * The ex engine: a foreground service that keeps the Rust core alive.
 * It owns the WhatsApp session, the session store and the local socket
 * API server — everything stays on-device.
 */
class ExEngineService : Service() {

    companion object {
        const val CH_ENGINE = "engine"

        private val _state = MutableStateFlow(EngineState.STOPPED)
        val state: StateFlow<EngineState> = _state.asStateFlow()

        @Volatile
        private var started = false

        fun start(ctx: Context) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx, Intent(ctx, ExEngineService::class.java)
                )
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // the notification engine rides the same process + socket feed
        NotificationEngine.start(this, ExwaPrefs(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            startForegroundCompat()
        }
        if (!started) {
            started = true
            _state.value = EngineState.STARTING
            scope.launch {
                val cfg = JSONObject()
                    .put("dbPath", filesDir.resolve("exwa.db").absolutePath)
                    .put("mediaPath", filesDir.resolve("media").apply { mkdirs() }.absolutePath)
                    .put("logsPath", filesDir.resolve("logs").apply { mkdirs() }.absolutePath)
                val port = runCatching { ExwaCore.start(cfg.toString()) }.getOrElse { -1 }
                if (port > 0) {
                    val socket = ExwaSocket(port)
                    CoreBus.attach(socket)
                    _state.value = EngineState.RUNNING
                } else {
                    _state.value = EngineState.ERROR
                }
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(1, notification)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CH_ENGINE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.engine_notification_title))
            .setContentText(getString(R.string.engine_notification_text))
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    override fun onDestroy() {
        runCatching { ExwaCore.stop() }
        CoreBus.detach()
        scope.cancel()
        started = false
        _state.value = EngineState.STOPPED
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
