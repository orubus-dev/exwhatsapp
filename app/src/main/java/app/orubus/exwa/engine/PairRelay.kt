package app.orubus.exwa.engine

import android.content.Context
import app.orubus.exwa.BuildConfig
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
        // Legacy debug provisioning predates signed companion handoff.
        // Never silently reuse an older Mac relay for a repair or relink.
        val config = context.noBackupFilesDir.resolve("moonrise-v2.json")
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

    enum class Availability { READY, OFFLINE, INCOMPATIBLE }
    private val sidPattern = Regex("[0-9a-f]{32}")
    fun validHandoff(sid: String, pin: String) =
        sidPattern.matches(sid) && pin.matches(Regex("[0-9]{6}"))

    suspend fun readiness(): Availability = withContext(Dispatchers.IO) {
        runCatching {
            val call = client.newCall(Request.Builder().url("$base/ready").build())
            call.timeout().timeout(6, TimeUnit.SECONDS)
            call.execute().use { r ->
                when {
                    localTest && r.code == 204 -> Availability.READY
                    r.code == 404 -> Availability.INCOMPATIBLE
                    r.code != 200 -> Availability.OFFLINE
                    else -> {
                        val reply = JSONObject(r.peekBody(1024).string())
                        if (reply.opt("ok") == true && reply.optInt("version") == 2)
                            Availability.READY else Availability.INCOMPATIBLE
                    }
                }
            }
        }.getOrDefault(Availability.OFFLINE)
    }

    /** Open a pairing session for [phone] (international digits). */
    suspend fun start(phone: String): JSONObject = withContext(Dispatchers.IO) {
        require(phone.matches(Regex("[1-9][0-9]{6,14}")))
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
            if (!resp.isSuccessful || obj.opt("ok") != true) obj.put("ok", false)
            if (resp.code == 429) obj.put("error", "rate-limit")
            if (resp.code == 404) obj.put("error", "Relay update required")
            if (obj.optBoolean("ok") && !validHandoff(obj.opt("sid") as? String ?: "", obj.opt("pin") as? String ?: "")) {
                return@withContext JSONObject().put("ok", false).put("httpCode", 422).put("error", "invalid channel")
            }
            obj.put("httpCode", resp.code)
            obj
        }
    }

    /** Poll the channel: phase issuing → waiting → linked (or failed/expired). */
    suspend fun state(sid: String): JSONObject = withContext(Dispatchers.IO) {
        if (!sidPattern.matches(sid)) return@withContext JSONObject().put("ok", true).put("phase", "expired")
        val req = Request.Builder()
            .url("$base/state")
            .post(JSONObject().put("sid", sid).toString().toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404 || resp.code == 400) {
                return@withContext JSONObject().put("ok", true)
                    .put("phase", if (resp.code == 404) "unavailable" else "expired")
            }
            if (!resp.isSuccessful) return@withContext JSONObject().put("ok", false)
            val text = resp.peekBody(16384).string()
            runCatching { JSONObject(text) }.getOrElse {
                JSONObject().put("ok", false).put("error", "state unreachable (HTTP ${resp.code})")
            }
        }
    }

    /**
     * Claim for this installation and account slot. Returns the exwa-native creds
     * JSON under "creds". 409 = link not accepted yet, 403 = bad pin,
     * 410 = already claimed.
     */
    suspend fun claim(sid: String, pin: String): JSONObject = withContext(Dispatchers.IO) {
        require(validHandoff(sid, pin))
        val proof=runCatching{HandoffProof.derive(sid,pin)}.getOrElse{
            return@withContext JSONObject().put("ok",false).put("httpCode",503).put("keyUnavailable",true)
        }
        val body = JSONObject()
            .put("resumeKey",proof)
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
            if (!resp.isSuccessful || obj.opt("ok") != true) obj.put("ok", false)
            if (resp.code == 429) obj.put("error", "rate-limit")
            if (resp.code == 404) obj.put("error", "Relay update required")
            obj.put("httpCode", resp.code)
            obj
        }
    }

    // Run independently of screen navigation after a successful local commit.
    private val cleanup=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+Dispatchers.IO)
    fun finish(sid:String,pin:String) {
        cleanup.launch {
            val proof=runCatching{HandoffProof.derive(sid,pin)}.getOrNull() ?:return@launch
            val body=JSONObject().put("sid",sid).put("pin",pin).put("resumeKey",proof)
            val request=Request.Builder().url("$base/finish").post(body.toString().toRequestBody(jsonType)).build()
            repeat(3){
                val code=runCatching {client.newCall(request).apply{timeout().timeout(6,TimeUnit.SECONDS)}
                    .execute().use{r->r.code}}.getOrDefault(0)
                if(code in 200..299 || code==404 || code==410)return@launch
                kotlinx.coroutines.delay(2000)
            }
        }
    }

    /** Kill a session (user tapped "get a new code" / abandoned the flow). */
    suspend fun cancel(sid: String) = withContext(Dispatchers.IO) {
        runCatching {
            if (!sidPattern.matches(sid)) return@runCatching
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
