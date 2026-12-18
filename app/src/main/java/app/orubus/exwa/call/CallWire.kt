package app.orubus.exwa.call

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import app.orubus.exwa.Accounts
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One non-trickle offer and answer per call. Only process direct live events.
 * The chat identity always comes from the authenticated envelope. */
internal data class CallWire(val kind:String,val id:String,val video:Boolean,val sdp:String="") {
    fun encode():String {
        val raw=JSONObject().put("k",kind).put("i",id).put("v",video).put("s",sdp).toString()
        val stream=ByteArrayOutputStream()
        GZIPOutputStream(stream).use {it.write(raw.toByteArray())}
        return PREFIX+Base64.encodeToString(stream.toByteArray(),Base64.NO_WRAP or Base64.URL_SAFE)
    }
    companion object {
        const val PREFIX="exwa call · Open exwa to connect\nEXWA1."
        fun direct(jid:String)=Regex("[0-9]{1,20}@(lid|s\\.whatsapp\\.net)").matches(jid)
        fun decode(text:String):CallWire?=runCatching {
            require(text.length in 50..16000 && text.startsWith(PREFIX))
            val bytes=Base64.decode(text.removePrefix(PREFIX),Base64.URL_SAFE or Base64.NO_WRAP)
            val raw=ByteArrayOutputStream()
            GZIPInputStream(bytes.inputStream()).use {stream->
                val buf=ByteArray(4096)
                while(true){
                    val n=stream.read(buf)
                    if(n<0)break
                    require(raw.size()+n<=48000)
                    raw.write(buf,0,n)
                }
            }
            val o=JSONObject(raw.toString("UTF-8"))
            val id=o.getString("i")
            val kind=o.getString("k")
            val video=o.getBoolean("v")
            val sdp=o.getString("s")
            require(id.matches(Regex("[0-9a-f]{32}")))
            require(kind in setOf("offer","answer","decline","end"))
            if(kind=="offer" || kind=="answer") {
                require(sdp.startsWith("v=0\r\n") && sdp.length<=40000 && !sdp.contains('\u0000'))
                val lines=sdp.lines()
                val media=lines.filter{it.startsWith("m=")}
                require(media.size==(if(video)2 else 1) && media.first().startsWith("m=audio ") &&
                    (!video || media.last().startsWith("m=video ")) && media.all {it.contains(" UDP/TLS/RTP/SAVPF ")})
                require(lines.any {it.startsWith("a=fingerprint:sha-256 ")} && lines.any {it.startsWith("a=ice-ufrag:")})
                require(lines.count {it.startsWith("a=candidate:")} in 1..64)
            } else require(sdp.isEmpty())
            CallWire(kind,id,video,sdp)
        }.getOrNull()
        fun message(d:JSONObject,now:Long=System.currentTimeMillis()):CallWire? {
            if(d.optBoolean("fromMe") || d.optBoolean("isGroup") || d.optBoolean("isStatus") ||
                d.optBoolean("viewOnce") || d.optBoolean("deleted") || !direct(d.optString("chatId")) ||
                d.optString("kind")!="text" || now-d.optLong("ts") !in -15000L..75000L) return null
            return decode(d.optString("body"))
        }
        fun display(text:String)=if(text.startsWith(PREFIX))label(text) else text
        fun label(text:String)=when(decode(text)?.kind){
            "end"->"Call ended"; "decline"->"Call declined";"answer"->"Call answered";else->"exwa call"
        }
    }
}

// The service stores only a pointer into this account's message table. It
// never shares SDP through a notification, Android intent or broadcast.
internal object CallInbox {
    private fun file(ctx:Context)=Accounts.files(ctx).resolve("call-inbox")
    fun record(ctx:Context,d:JSONObject,s:CallWire) {
        val file=AtomicFile(file(ctx))
        val old=load(ctx)
        if(s.kind!="offer" && (s.kind!="end" || old?.optString("call")!=s.id || old.optString("chat")!=d.optString("chatId")))return
        val pointer=JSONObject().put("chat",d.getString("chatId")).put("id",d.getString("id"))
            .put("call",s.id).put("time",d.getLong("ts")).put("ring",s.kind=="offer")
        val stream=file.startWrite()
        try {stream.write(pointer.toString().toByteArray());file.finishWrite(stream)}
        catch(e:Exception){file.failWrite(stream);throw e}
    }
    fun load(ctx:Context):JSONObject?=runCatching {
        val f=file(ctx)
        if(!f.exists())return null
        val p=JSONObject(f.readText())
        p.takeIf{ System.currentTimeMillis()-it.optLong("time") in -15000L..75000L }
    }.getOrNull()
    fun dismiss(ctx:Context,id:String) {
        if(load(ctx)?.optString("call")==id)file(ctx).delete()
        ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(Accounts.scoped("rtc-"+id),2)
    }
}
