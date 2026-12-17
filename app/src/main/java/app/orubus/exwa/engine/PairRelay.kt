package app.orubus.exwa.engine

import android.content.Context
import app.orubus.exwa.BuildConfig
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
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

    private var base = "https://exwa.pages.dev/api/pair/v2"
    private var client = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()
    private val claimClient by lazy {
        client.newBuilder().readTimeout(360, TimeUnit.SECONDS).build()
    }
    private val jsonType = "application/json".toMediaType()
    var localTest = false
        private set

    // Only an explicitly provisioned debug install can use a workstation.
    // No arbitrary hosts, global CA installation, or disabled TLS checks.
    fun configureDebugRelay(context: Context) {
        if (!BuildConfig.DEBUG) return
        val config = context.noBackupFilesDir.resolve("moonrise.json")
        if (!config.exists()) return
        localTest = true
        base = "https://127.0.0.1:43861/pair/v2"
        runCatching {
            val data = JSONObject(config.readText())
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(data.getString("certificate").byteInputStream())
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("local", cert)
            }
            val manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(trust) }.trustManagers.filterIsInstance<X509TrustManager>().single()
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
            val ticket = data.getString("ticket")
            require(ticket.matches(Regex("[0-9a-f]{64}")))
            client = client.newBuilder().proxy(java.net.Proxy.NO_PROXY)
                .sslSocketFactory(tls.socketFactory, manager)
                .addInterceptor { chain ->
                    val req = chain.request()
                    check(req.url.host == "127.0.0.1" && req.url.port == 43861)
                    chain.proceed(req.newBuilder().header("Authorization", "Bearer $ticket").build())
                }.build()
        }
    }

    suspend fun localAvailable(): Boolean = withContext(Dispatchers.IO) {
        localTest && runCatching {
            client.newCall(Request.Builder().url("$base/ready").build()).execute().use { it.code == 204 }
        }.getOrDefault(false)
    }

    /** Open a pairing session for [phone] (international digits). */
    suspend fun start(phone: String): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("phone", phone).toString()
            .toRequestBody(jsonType)
        val req = Request.Builder()
            .url("$base/start")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "relay offline (HTTP ${resp.code})")
            }
            if (resp.code == 404) obj.put("error", "Relay update required")
            obj.put("httpCode", resp.code)
            obj
        }
    }

    /** Poll the channel: phase issuing → waiting → linked (or failed/expired). */
    suspend fun state(sid: String): JSONObject = withContext(Dispatchers.IO) {
        if (sid.length != 32) return@withContext JSONObject().put("ok", true).put("phase", "expired")
        val req = Request.Builder()
            .url("$base/state")
            .post(JSONObject().put("sid", sid).toString().toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404 || resp.code == 400) {
                return@withContext JSONObject().put("ok", true)
                    .put("phase", if (resp.code == 404) "unavailable" else "expired")
            }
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
            .url("$base/claim")
            .post(body)
            .build()
        claimClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "claim failed (HTTP ${resp.code})")
            }
            if (resp.code == 404) obj.put("error", "Relay update required")
            obj.put("httpCode", resp.code)
            obj
        }
    }

    /** Kill a session (user tapped "get a new code" / abandoned the flow). */
    suspend fun cancel(sid: String) = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("sid", sid).toString().toRequestBody(jsonType)
            val req = Request.Builder()
                .url("$base/cancel")
                .post(body)
                .build()
            client.newCall(req).execute().use { /* fire and forget */ }
        }
        Unit
    }
}
