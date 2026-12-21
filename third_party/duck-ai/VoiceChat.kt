package com.orubus.duckai

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Signalling only. Audio and transcripts use the provider's WebRTC peer. */
class VoiceChat internal constructor(private val engine: DuckEngine) : Closeable {
    class Rejected(val stage: String, val status: Int,val category:String) : IOException("Voice $stage, HTTP $status")
    class Relay(val urls: List<String>, val username: String, val credential: String)
    private val client = engine.laneClient().newBuilder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(18, TimeUnit.SECONDS).build()
    @Volatile private var pending: Call? = null
    @Volatile private var closed = false
    private val request by lazy { engine.voiceRequest() }

    private fun exchange(path: String, offer: String? = null, context: JSONObject? = null): String {
        check(!closed)
        val builder = request.newBuilder().url("https://duckduckgo.com/duckchat/v1/" + path)
        if (offer != null) {
            // The provider consumes a JSON offer but returns a raw SDP answer.
            // Do not include chat history or a voice preference implicitly.
            val body = JSONObject().put("sdp", offer)
            if(context!=null){
                require(context.getJSONArray("messages").length() in 2..12 && context.toString().length<=65536)
                body.put("session", JSONObject().put("context",context))
            }
            val json = body.toString()
            builder.post(json.toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
        }
        val call = client.newCall(builder.build())
        pending = call
        try {
            check(!closed)
            return call.execute().use { response ->
                if (!response.isSuccessful) {
                    val kind = runCatching {
                        val info = JSONObject(response.peekBody(4096).string())
                        info.optString("type").ifBlank { info.optString("code") }
                            .takeIf { it.matches(Regex("[A-Za-z_]{1,48}")) }
                    }.getOrNull()
                    throw Rejected(path,response.code,kind ?: "unclassified")
                }
                val body = requireNotNull(response.body)
                require(!body.source().request(262145)) { "Oversized voice reply" }
                body.string()
            }
        } finally { pending = null }
    }

    fun relays(): List<Relay> = parseRelays(exchange("ice-servers"))
    @JvmOverloads fun connect(offer: String, context: JSONObject? = null): String {
        require(offer.startsWith("v=0") && "m=audio " in offer && "m=application " in offer)
        return exchange("session", offer, context).also {
            require(it.startsWith("v=0") && "m=audio " in it && "a=fingerprint:" in it)
        }
    }
    override fun close() {
        closed = true
        pending?.cancel()
    }

    companion object {
        const val CHANNEL = "duckai-voice-session"
        fun parseRelays(body: String): List<Relay> {
            val servers = JSONObject(body).getJSONArray("iceServers")
            return (0 until minOf(servers.length(), 16)).mapNotNull { i ->
                val item = servers.getJSONObject(i)
                val raw = item.optJSONArray("urls") ?: JSONArray().put(item.optString("urls"))
                val urls = (0 until minOf(raw.length(),16)).map { raw.optString(it) }
                    .filter { it.startsWith("turn:") || it.startsWith("turns:") }
                if (urls.isEmpty()) null else Relay(urls, item.optString("username"), item.optString("credential"))
            }.also { require(it.isNotEmpty()) { "No voice relay available" } }
        }
    }
}
