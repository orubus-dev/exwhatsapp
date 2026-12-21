package app.orubus.exwa.data

import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.orubus.exwa.Accounts
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File

internal enum class QueueSignal(private val kind:String) {
    CHAT("SEND_READY"), STATUS("STATUS_READY");

    private fun action(ctx:Context)=ctx.packageName+"."+kind+"."+Accounts.slot
    fun notifyReady(ctx:Context){
        // A missed wake-up is harmless. The fallback poll also catches process restarts.
        runCatching{ctx.sendBroadcast(Intent(action(ctx)).setPackage(ctx.packageName)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND))}
    }

    // Receiver and socket events only wake the single consumer. No message
    // data crosses this channel and SQLite + pair.status still verify ownership.
    suspend fun listen(context:Context,consume:suspend (Channel<Unit>)->Unit)=coroutineScope{
        val wake=Channel<Unit>(Channel.CONFLATED)
        val listener=object:BroadcastReceiver(){
            override fun onReceive(ctx:Context,intent:Intent){wake.trySend(Unit)}
        }
        val listening=runCatching{
            ContextCompat.registerReceiver(context,listener,IntentFilter(action(context)),ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        val connection=launch {
            CoreBus.events.collect { event->
                if(event.optString("event")=="connection.state" && event.optJSONObject("data")?.optString("state")=="open")
                    wake.trySend(Unit)
            }
        }
        try{consume(wake)}finally{
            if(listening)runCatching{context.unregisterReceiver(listener)}
            connection.cancel()
            wake.close()
        }
    }
}

/** One consumer, in this slot's engine. Only a definite pre-dispatch offline
 * result may be retried automatically. A lost ACK needs human review. */
internal class Outbox(private val context:Context, dbName:String=Accounts.scoped("delivery.db")):
    SQLiteOpenHelper(context,dbName,null,2) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE jobs(id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT NOT NULL,chat TEXT NOT NULL,method TEXT NOT NULL,payload TEXT NOT NULL,state TEXT NOT NULL,created INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX by_chat ON jobs(owner,chat,id)")
        createReceipts(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
        if(old<2)createReceipts(db)
    }
    // Short bounded handoff between the socket process and the Compose timeline.
    // IDs only. No text, contacts, quotes or media. Never match by message body.
    private fun createReceipts(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE receipts(job INTEGER PRIMARY KEY, message TEXT NOT NULL)")
    }
    fun receipt(id:Long):String?=readableDatabase.rawQuery(
        "SELECT message FROM receipts WHERE job=?",arrayOf(id.toString())
    ).use{if(it.moveToFirst())it.getString(0) else null}
    private fun acknowledge(job:Job,id:String){
        if(job.method!="messages.send" && job.method!="messages.reply"){remove(job);return}
        val db=writableDatabase
        db.beginTransaction()
        try{
            if(remove(job)){
                db.execSQL("INSERT INTO receipts(job,message) VALUES(?,?)",arrayOf(job.id,id))
                db.delete("receipts","job<?",arrayOf((job.id-63).toString()))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    data class Job(val id:Long,val method:String,val payload:String,val state:String,val created:Long){
        fun deliveryLabel():String=when(state){
            "queued" -> "◷ Queued"
            "sending" -> "Sending…"
            "devices" -> "Not sent. Couldn’t reach the recipient’s devices."
            "verify" -> "Not sent. Couldn’t verify a device."
            "damaged" -> "Not sent. Account database damaged. Keep your app data and contact support."
            "write" -> "Not sent. Couldn’t save sending state. Try again."
            "storage" -> "Not sent. Check available storage."
            "restricted" -> "Only group admins can send here."
            "failed" -> "Not sent"
            else -> "Check chat before retrying"
        }
        fun preview():String {
            val p=JSONObject(payload)
            return when {
                p.optBoolean("once")->"View once"
                method=="messages.react"->"Reaction "+p.optString("emoji")
                else->p.optString("text").ifBlank {p.optString("kind","Attachment").replaceFirstChar{it.uppercase()}}
            }
        }
    }
    fun add(owner:String,method:String,payload:JSONObject):Long {
        val chat=payload.optString("to").ifBlank {payload.optString("chatId")}
        require(owner.length in 7..15 && owner.all{it in '0'..'9'} && chat.isNotBlank() && chat!="status@broadcast")
        require(method in setOf("messages.send","messages.reply","messages.media","messages.react"))
        require(payload.toString().length<=100000)
        return writableDatabase.insertOrThrow("jobs",null,ContentValues().apply{
            put("owner",owner);put("chat",chat);put("method",method);put("payload",payload.toString())
            put("state","queued");put("created",System.currentTimeMillis())
        })
    }
    private fun rows(where:String,args:Array<String>,order:String)=readableDatabase.rawQuery(
        "SELECT id,method,payload,state,created FROM jobs WHERE "+where+" ORDER BY id "+order,args
    ).use { c->buildList{while(c.moveToNext())add(Job(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4)))} }
    fun list(owner:String,chat:String)=rows("owner=? AND chat=?",arrayOf(owner,chat),"DESC")
    fun indicators(owner:String)=readableDatabase.rawQuery("SELECT chat,state,created FROM jobs WHERE owner=? ORDER BY id",arrayOf(owner)).use{c->
        val now=System.currentTimeMillis()
        buildMap<String,String>{
            while(c.moveToNext()){
                val state=c.getString(1)
                val age=now-c.getLong(2)
                // A short, normal handoff is already represented by the bubble clock.
                if(age in 0L..999L && (state=="queued" || state=="sending"))continue
                put(c.getString(0),when(state){
                    "queued"->"Queued";"sending"->"Sending";"failed","devices","verify","storage","damaged","write","restricted"->"Not sent";else->"Check send"
                })
            }
        }
    }
    fun next(owner:String)=rows("state='queued' AND owner=?",arrayOf(owner),"ASC LIMIT 1").firstOrNull()
    // Only the engine claims jobs. Preserve FIFO per conversation, reserve
    // capacity for text, and allow at most one large upload at a time.
    fun nextReady(owner:String)=rows("""
        state='queued' AND owner=?
        AND NOT EXISTS (SELECT 1 FROM jobs active
            WHERE active.owner=jobs.owner AND active.chat=jobs.chat
              AND (active.state='sending' OR (active.state='queued' AND active.id<jobs.id)))
        AND (method!='messages.media' OR NOT EXISTS (SELECT 1 FROM jobs upload
            WHERE upload.owner=jobs.owner AND upload.method='messages.media' AND upload.state='sending'))
        """.trimIndent(),arrayOf(owner),"ASC LIMIT 1").firstOrNull()

    fun change(job:Job,to:String)=writableDatabase.update("jobs",ContentValues().apply{put("state",to)},
        "id=? AND state=?",arrayOf(job.id.toString(),job.state))==1
    fun remove(job:Job):Boolean {
        if(writableDatabase.delete("jobs","id=? AND state=?",arrayOf(job.id.toString(),job.state))!=1)return false
        if(job.method=="messages.media")file(context,JSONObject(job.payload))?.delete()
        return true
    }
    fun clear(){
        writableDatabase.delete("jobs",null,null)
        writableDatabase.delete("receipts",null,null)
        Accounts.files(context).resolve("media/outbox").deleteRecursively()
    }
    fun recover(){writableDatabase.execSQL("UPDATE jobs SET state='unconfirmed' WHERE state='sending'")}
    suspend fun dispatch(job:Job,send:suspend(String,JSONObject)->JSONObject):Boolean{
        if(!change(job,"sending"))return true
        return dispatchClaimed(job,send)
    }
    private suspend fun dispatchClaimed(job:Job,send:suspend(String,JSONObject)->JSONObject):Boolean{
        val claimed=job.copy(state="sending")
        val payload=runCatching{JSONObject(job.payload)}.getOrNull()
        if(payload==null){change(claimed,"failed");return true}
        val result=if(payload.has("_scheduledUntil")){
            val eligible=runCatching {
                val chat=payload.getString("to")
                val prefs=ExwaPrefs(context)
                val opts=prefs.options.first()
                val hidden=org.json.JSONArray(prefs.vaultChats.first())
                check(job.method=="messages.send" && app.orubus.exwa.call.CallWire.direct(chat))
                check(System.currentTimeMillis()<=payload.getLong("_scheduledUntil"))
                check(!opts.concealed(chat) && !opts.on("private",chat))
                check((0 until hidden.length()).none{HistoryReader.base(hidden.getString(it))==HistoryReader.base(chat)})
                val report=send("blocklist.get",JSONObject().put("chatId",chat))
                report.optBoolean("ok") && !report.getJSONObject("result").getBoolean("blocked")
            }.getOrDefault(false)
            payload.remove("_scheduledUntil")
            if(!eligible)JSONObject().put("error","Schedule rejected")
            else runCatching{send(job.method,payload)}.getOrNull()
        } else runCatching {send(job.method,payload)}.getOrNull()
        if(result?.optBoolean("ok")==true && !result.optJSONObject("result")?.optString("id").isNullOrBlank()){
            acknowledge(claimed,result.getJSONObject("result").getString("id"))
        }else change(claimed,when(result?.optString("error")){
            "Offline"->"queued"
            // The core emits these before submission. A missing ACK, timeout
            // or interrupted connection must stay unconfirmed and never replay.
            "Missing recipient key","Incomplete device list","Missing primary device","Missing devices",
            "Missing group keys","No recipients","Missing direct identity" -> "devices"
            "Invalid group key","Group key verification failed","Invalid session","Invalid companion identity" -> "verify"
            "Could not save group sessions","Could not save sessions" -> "write"
            "Account database damaged" -> "damaged"
            "Check storage space" -> "storage"
            "Not allowed to send to this group" -> "restricted"
            "Schedule rejected","File changed","Message rejected","Invalid file","Missing file","Unsupported file","Unknown target","Media upload failed"->"failed"
            else->"unconfirmed"
        })
        return result?.optString("error")!="Offline"
    }
    suspend fun listenForSends(consume:suspend (Channel<Unit>)->Unit)=QueueSignal.CHAT.listen(context,consume)
    suspend fun runEngine()=withContext(Dispatchers.IO){
        recover()
        listenForSends { wake-> coroutineScope {
            val running=mutableListOf<kotlinx.coroutines.Job>()
            val retryAfter=java.util.concurrent.atomic.AtomicLong()
            while(currentCoroutineContext().isActive){
                running.removeAll { it.isCompleted }
                val backoff=retryAfter.get()-android.os.SystemClock.elapsedRealtime()
                var wait=if(backoff>0)backoff else 1000L
                try {
                    if(backoff<=0 && running.size<3 &&
                        readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE state='queued' LIMIT 1",null).use{it.moveToFirst()}){
                        val s=CoreBus.request("pair.status").getJSONObject("result")
                        if(s.optBoolean("registered") && s.optBoolean("connected") && !s.optBoolean("needsRepair")){
                            val number=s.optString("phone").substringBefore('@').substringBefore(':').substringBefore('.').filter{it.isDigit()}
                            while(running.size<3 && retryAfter.get()<=android.os.SystemClock.elapsedRealtime()){
                                val job=nextReady(number) ?: break
                                // Claim before launching so a second lookup sees the active chat.
                                if(!change(job,"sending"))break
                                val worker=launch {
                                    try {
                                        if(!dispatchClaimed(job){method,payload->CoreBus.request(method,payload)}){
                                            retryAfter.set(android.os.SystemClock.elapsedRealtime()+3000L)
                                        }
                                    } catch(e:Exception){
                                        currentCoroutineContext().ensureActive()
                                        // An exception after handoff is not proof of failure.
                                        runCatching { change(job.copy(state="sending"),"unconfirmed") }
                                    }
                                }
                                running.add(worker)
                                worker.invokeOnCompletion { wake.trySend(Unit) }
                            }
                        }else wait=3000L
                    }
                }catch(e:Exception){currentCoroutineContext().ensureActive();wait=3000L}
                withTimeoutOrNull(wait){wake.receive()}
            }
        }}
    }
    companion object {
        fun notifyReady(ctx:Context)=QueueSignal.CHAT.notifyReady(ctx)
        fun file(ctx:Context,p:JSONObject):File?=p.optString("file").takeIf{it.matches(Regex("[a-f0-9]{32}"))}
            ?.let{Accounts.files(ctx).resolve("media/outbox/"+it)}
        suspend fun enqueue(ctx:Context,method:String,p:JSONObject,expectedOwner:String?=null)=withContext(Dispatchers.IO){
            val (number,ttl)=ExwaPrefs(ctx).sendSettings(p.optString("to"))
            if(expectedOwner!=null)check(Accounts.hash(number)==expectedOwner)
            if(method!="messages.react" && !p.optBoolean("once")){
                if(ttl!=null)p.put("expiration",ttl)
            }
            Outbox(ctx).use{it.add(number,method,p)}.also{notifyReady(ctx)}
        }
    }
}
