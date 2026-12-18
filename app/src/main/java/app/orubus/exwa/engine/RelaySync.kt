package app.orubus.exwa.engine

import app.orubus.exwa.Accounts

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The linking relay — exwa.pages.dev doubles as an endpoint, not only a
 * download page.
 *
 * While the user walks away from the app to paste the pairing code into
 * WhatsApp, the engine keeps the channel alive (foreground service + wake
 * lock + auto re-issue of codes on reconnect). This checkpoint makes that
 * channel VISIBLE and resumable: every phase change (code issued, waiting,
 * linked, failed) is posted to /api/link/state so
 *
 *   - the /link page on the site shows the live channel state,
 *   - a fresh app instance can see a pairing was in flight and resume it
 *     instead of starting cold (the core already re-issues codes inside the
 *     2-minute window when the process comes back),
 *   - support/debugging can tell at a glance whether the edge saw us.
 *
 * Nothing sensitive ever leaves the device: phone digits and phase only —
 * never the pairing code, never key material.
 */
object RelaySync {

    private const val ENDPOINT = "https://exwa.pages.dev/api/link/state"

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var sid: String? = null

    /** Stable per-install session id so the endpoint can track one channel. */
    fun sessionId(ctx: Context): String {
        val existing = sid
        if (existing != null) return existing
        val prefs = ctx.getSharedPreferences(Accounts.scoped("exwa_relay"), Context.MODE_PRIVATE)
        val value = prefs.getString("sid", null) ?: run {
            val fresh = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            prefs.edit().putString("sid", fresh).apply()
            fresh
        }
        sid = value
        return value
    }

    /** Fire-and-forget phase checkpoint. Never throws, never blocks UI. */
    fun checkpoint(ctx: Context, phase: String, phone: String) {
        scope.launch {
            runCatching {
                val body = JSONObject()
                    .put("sid", sessionId(ctx))
                    .put("phase", phase)
                    .put("phone", phone.filter { it.isDigit() }.takeLast(15))
                    .put("app", "exwa")
                    .put("v", app.orubus.exwa.BuildConfig.VERSION_NAME)
                    .put("ts", System.currentTimeMillis() / 1000)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url(ENDPOINT)
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    android.util.Log.d("exwa:relay", "checkpoint $phase -> ${resp.code}")
                }
            }
        }
    }

    /** Fetch the last known state for this session (null when none/offline). */
    fun fetch(ctx: Context): JSONObject? {
        return runCatching {
            val req = Request.Builder()
                .url("$ENDPOINT?sid=${sessionId(ctx)}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string() ?: return@use null
                runCatching { JSONObject(text) }.getOrNull()
            }
        }.getOrNull()
    }
}
