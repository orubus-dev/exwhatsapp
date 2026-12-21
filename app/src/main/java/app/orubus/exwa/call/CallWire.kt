package app.orubus.exwa.call

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.util.AtomicFile
import android.util.Base64
import app.orubus.exwa.Accounts
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** New calls start with a readable invitation. No caller SDP or ICE candidates
 * are sent before a matching peer explicitly accepts. Keep legacy inbound offers.
 * The chat identity always comes from the authenticated envelope. */
internal data class CallWire(val kind:String,val id:String,val video:Boolean,val sdp:String="") {
    val invitation get()=kind=="offer" && sdp.isEmpty()
    fun encode(plainEnd:Boolean=false):String {
        if(invitation || (plainEnd && kind=="end" && sdp.isEmpty())){
            val medium=if(video)"Video" else "Voice"
            val state=if(invitation)"invitation" else "ended"
            return PREFIX+"$medium call $state · $id"
        }
        val raw=JSONObject().put("k",kind).put("i",id).put("v",video).put("s",sdp).toString()
        val stream=ByteArrayOutputStream()
        GZIPOutputStream(stream).use {it.write(raw.toByteArray())}
        return ENCODED+Base64.encodeToString(stream.toByteArray(),Base64.NO_WRAP or Base64.URL_SAFE)
    }
    companion object {
        const val PREFIX="exwa call · Open exwa to connect\n"
        private const val ENCODED=PREFIX+"EXWA1."
        private val readable=Regex("(Voice|Video) call (invitation|ended) · ([a-f0-9]{32})")
        fun direct(jid:String)=Regex("[0-9]{1,20}@(lid|s\\.whatsapp\\.net)").matches(jid)
        // A chat addressed by phone may answer under a linked id. Accept only
        // the exact account-local mapping received from the server, never a
        // manually associated number, display name or phone suffix.
        suspend fun samePeer(ctx:Context,expected:String,sender:String):Boolean {
            if(!direct(expected) || !direct(sender))return false
            if(expected==sender)return true
            if(expected.endsWith("@lid")==sender.endsWith("@lid"))return false
            val lid=if(expected.endsWith("@lid"))expected else sender
            val phone=if(expected==lid)sender else expected
            if(!phone.matches(Regex("[1-9][0-9]{6,14}@s\\.whatsapp\\.net")))return false
            return withContext(Dispatchers.IO){
                runCatching {
                    val path=Accounts.files(ctx).resolve("exwa.db").path
                    val flags=SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                    SQLiteDatabase.openDatabase(path,null,flags){}.use { db ->
                        db.rawQuery("SELECT v FROM prefs WHERE k=? LIMIT 2",arrayOf("number:"+lid)).use { c ->
                            c.moveToFirst() && c.getString(0)==phone && !c.moveToNext()
                        }
                    }
                }.getOrDefault(false)
            }
        }
        fun decode(text:String):CallWire?=runCatching {
            require(text.length in 50..16000 && text.startsWith(PREFIX))
            if(!text.startsWith(ENCODED)){
                val match=readable.matchEntire(text.removePrefix(PREFIX)) ?:return null
                return CallWire(if(match.groupValues[2]=="invitation")"offer" else "end",
                    match.groupValues[3],match.groupValues[1]=="Video")
            }
            val bytes=Base64.decode(text.removePrefix(ENCODED),Base64.URL_SAFE or Base64.NO_WRAP)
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
            require(kind in setOf("offer","accept","answer","restart","resume","decline","end"))
            if(kind!="decline" && kind!="end") {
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
            "end"->"Call ended"; "decline"->"Call declined";"accept","answer"->"Call answered"
            "restart","resume"->"Connection update";else->"exwa call"
        }
    }
}

// The service stores only a pointer into this account's message table. It
// never shares SDP through a notification, Android intent or broadcast.
internal object CallInbox {
    // UI and notification actions compete for the same invitation. Only one
    // may answer or decline, even if the app is returning from a permission prompt.
    private val claims=linkedSetOf<String>()
    @Synchronized fun claimed(id:String)=id in claims
    @Synchronized fun claim(id:String):Boolean{
        if(!claims.add(id))return false
        if(claims.size>64)claims.remove(claims.first())
        return true
    }
    private fun file(ctx:Context)=Accounts.files(ctx).resolve("call-inbox")
    // Use a local token as the notification handle. The remote id stays
    // in the private account directory and is rechecked against the engine.
    fun native(ctx:Context, d:JSONObject):String? {
        val id=d.optString("id")
        if(id.isBlank() || id.length>160)return null
        val old=load(ctx)
        if(!d.optBoolean("ringing")){
            if(old?.optString("nativeId")==id) {
                val key=old.getString("call")
                dismiss(ctx,key)
            }
            return null
        }
        val jid=d.optString("chatId")
        if(!CallWire.direct(jid))return null
        if(old?.optString("nativeId")==id && old.optString("chat")==jid)return old.getString("call")
        val token=java.util.UUID.randomUUID().toString().replace("-","")
        val pointer=JSONObject().put("chat",jid).put("nativeId",id).put("video",d.optBoolean("video"))
            .put("call",token).put("time",System.currentTimeMillis()).put("ring",true)
        write(AtomicFile(file(ctx)),pointer)
        return token
    }
    fun record(ctx:Context,d:JSONObject,s:CallWire) {
        val file=AtomicFile(file(ctx))
        val old=load(ctx)
        if(s.kind!="offer" && (s.kind!="end" || old?.optString("call")!=s.id || old.optString("chat")!=d.optString("chatId")))return
        val pointer=JSONObject().put("chat",d.getString("chatId")).put("id",d.getString("id"))
            .put("call",s.id).put("time",d.getLong("ts")).put("ring",s.kind=="offer")
        write(file,pointer)
    }
    private fun write(file:AtomicFile,pointer:JSONObject){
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
    fun silence(ctx:Context,id:String) {
        runCatching { ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(Accounts.scoped("rtc-"+id),2) }
    }
    fun dismiss(ctx:Context,id:String) {
        runCatching { if(load(ctx)?.optString("call")==id)file(ctx).delete() }
        silence(ctx,id)
    }
}
