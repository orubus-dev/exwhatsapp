package app.orubus.exwa.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The client for the linking relay — exwa.pages.dev under /api/pair.
 *
 * The pairing channel lives on the SERVER now: while the user leaves the app
 * to paste the code into WhatsApp, the relay (a WhatsApp companion connection
 * on exwa.pages.dev) holds the channel open. This client starts a session,
 * polls it, and claims the finished session once WhatsApp accepts the link.
 *
 * Nothing about the phone's background policy can break linking anymore —
 * the app can be killed, frozen, or swiped away; the channel is alive on the
 * server and the session is claimed when the user comes back.
 */
object PairRelay {

    private const val BASE = "https://exwa.pages.dev/api/pair"

    data class Start(val sid: String, val pin: String, val phase: String, val code: String?)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS) // start waits briefly for the pairing code
        .build()

    // Keep ordinary state polling responsive; only the one-time response that
    // contains the captured message history gets the longer read window.
    private val claimClient: OkHttpClient = client.newBuilder()
        .readTimeout(360, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json".toMediaType()

    /** Open a pairing session for [phone] (international digits). */
    suspend fun start(phone: String): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("phone", phone).toString()
            .toRequestBody(jsonType)
        val req = Request.Builder()
            .url("$BASE/start")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "relay offline (HTTP ${resp.code})")
            }
            obj.put("httpCode", resp.code)
            obj
        }
    }

    /** Poll the channel: phase issuing → waiting → linked (or failed/expired). */
    suspend fun state(sid: String): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$BASE/state?sid=${java.net.URLEncoder.encode(sid, "UTF-8")}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "state unreachable (HTTP ${resp.code})")
            }
        }
    }

    /**
     * One-time claim of the finished session. Returns the exwa-native creds
     * JSON under "creds". 409 = link not accepted yet, 403 = bad pin,
     * 410 = already claimed.
     */
    suspend fun claim(sid: String, pin: String): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("sid", sid)
            .put("pin", pin)
            .toString()
            .toRequestBody(jsonType)
        val req = Request.Builder()
            .url("$BASE/claim")
            .post(body)
            .build()
        claimClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "claim failed (HTTP ${resp.code})")
            }
            obj.put("httpCode", resp.code)
            obj
        }
    }

    /** Kill a session (user tapped "get a new code" / abandoned the flow). */
    suspend fun cancel(sid: String) {
        runCatching {
            val body = JSONObject().put("sid", sid).toString().toRequestBody(jsonType)
            val req = Request.Builder()
                .url("$BASE/cancel")
                .post(body)
                .build()
            client.newCall(req).execute().use { /* fire and forget */ }
        }
    }
}
