package app.orubus.exwa

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.orubus.exwa.data.HistoryReader
import java.io.File
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import androidx.datastore.preferences.core.*
import app.orubus.exwa.ui.screens.NotePlayback
import app.orubus.exwa.ui.screens.NoteInput
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** A read-only playback snapshot must stop on the next barrier even at a page
 * boundary, with interleaved chats and duplicate message timestamps. */
internal suspend fun checkNoteQueue(ctx:Context){
    val file=File.createTempFile("note-queue-",".db",ctx.cacheDir)
    val chat="5@lid"
    try {
        SQLiteDatabase.openOrCreateDatabase(file,null).use{db->
            db.execSQL("""CREATE TABLE messages(id TEXT,chat_id TEXT,from_me INT,ts INT,
                body TEXT,kind TEXT,deleted INT,view_once INT,status TEXT,meta TEXT,sender TEXT,edited INT,reactions TEXT)""")
            fun add(id:String,ts:Long,kind:String="ptt",deleted:Int=0,once:Int=0,to:String=chat){
                db.execSQL("INSERT INTO messages VALUES(?,?,0,?,'body',?,?,?,'sent','{}','',0,'')",
                    arrayOf<Any>(id,to,ts,kind,deleted,once))
            }
            db.beginTransaction()
            try {
                add("other",1,to="7@lid")
                repeat(90){index->
                    add("n$index",index.toLong()/2)
                    add("x$index",index.toLong()/2,to="7@lid")
                }
                add("text",50,"text")
                add("after",51)
                add("protected",52,once=1)
                add("afterProtected",53)
                add("removed",54,deleted=1)
                add("afterRemoved",55)
                add("music",56,"audio")
                add("end",57)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        val reader=HistoryReader(ctx,file)
        for(index in listOf(0,1,78,79,80,88)){
            val next=checkNotNull(reader.nextVoiceNote(chat,"n$index"))
            check(next.id=="n"+(index+1) && next.chatId==chat)
        }
        for(id in listOf("n89","text","after","protected","afterProtected","removed",
                         "afterRemoved","music","end","other","unknown")){
            check(reader.nextVoiceNote(chat,id)==null)
        }
    }finally{SQLiteDatabase.deleteDatabase(file)}
}

// Never call setLinked(false) in a test, because unlinking purges account data.
// Borrow the test process' existing DataStore to scope just two fixture keys.
@Suppress("UNCHECKED_CAST")
internal fun Instrumentation.checkBackgroundNotePlayback(out:Bundle) {
    val ctx=targetContext
    check(ctx.packageName=="app.orubus.exwa.checks64" && Accounts.slot==1)
    val prefs=Class.forName("app.orubus.exwa.data.PrefsKt")
        .getDeclaredMethod("getDataStore",Context::class.java).apply{isAccessible=true}
        .invoke(null,ctx) as androidx.datastore.core.DataStore<Preferences>
    val linked=booleanPreferencesKey("linked")
    val phone=stringPreferencesKey("phone")
    val old=runBlocking{prefs.data.first()}
    check(old[linked]!=true && old[phone].orEmpty().none(Char::isDigit))
    val host=startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val playback=ctx.getSharedPreferences("voice_playback_1",Context.MODE_PRIVATE)
    val savedRate=playback.all["speed"] as? Float
    val chat="fixture-"+java.util.UUID.randomUUID()+"@lid"
    val root=Accounts.files(ctx)
    val file=File.createTempFile("voice-",".wav",root.resolve("media").apply{mkdirs()})
    try {
        val data=java.nio.ByteBuffer.allocate(64044).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(64036).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(64000)
        file.writeBytes(data.array())
        val dbPath=root.resolve("exwa.db")
        runBlocking{
            withTimeout(9000){
                while(!dbPath.isFile || runCatching {HistoryReader(ctx).quoted(chat,chat+"1")}.isFailure)
                    delay(150)
            }
        }
        SQLiteDatabase.openDatabase(dbPath.path,null,SQLiteDatabase.OPEN_READWRITE){}.use { db ->
            try {
                val meta=org.json.JSONObject().put("localPath",file.path).toString()
                for(i in 1..3)db.execSQL("INSERT INTO messages(id,chat_id,ts,from_me,kind,meta) VALUES(?,?,?,1,'ptt',?)",
                    arrayOf<Any>(chat+i,chat,System.currentTimeMillis()+i,meta))
                runBlocking {
                    prefs.edit{it[phone]="12025550111";it[linked]=true}
                    val first=checkNotNull(HistoryReader(ctx).quoted(chat,chat+"1"))
                    withContext(Dispatchers.Main){
                        playback.edit().putFloat("speed",1f).apply()
                        NotePlayback.start(ctx,chat+"/"+first.id,NoteInput(message=first))
                        withTimeout(8000){
                            while(NotePlayback.current?.playing!=true)delay(50)
                            val player=checkNotNull(NotePlayback.current)
                            repeat(2){player.speed()}
                            check(player.rate==2f && playback.getFloat("speed",0f)==2f)
                            player.toggle()
                            player.speed()
                            check(!player.playing && player.rate==2.5f)
                            player.stopSelf()
                            while(NotePlayback.current!=null)delay(50)
                        }
                        NotePlayback.start(ctx,chat+"/"+first.id,NoteInput(message=first))
                        withTimeout(8000){
                            while(NotePlayback.current?.playing!=true)delay(50)
                            check(NotePlayback.current?.rate==2.5f)
                            out.putString("voiceRateRestored","passed")
                            check(host.moveTaskToBack(true))
                            while(host.hasWindowFocus())delay(50)
                            for(i in 2..3){
                                while(NotePlayback.current?.key!=chat+"/"+chat+i || NotePlayback.current?.playing!=true)
                                    delay(50)
                                check(!host.hasWindowFocus())
                                check(NotePlayback.current?.rate==2.5f)
                            }
                            while(NotePlayback.current!=null)delay(50)
                        }
                    }
                }
                out.putString("backgroundVoiceQueue","passed")
            }finally{
                runOnMainSync{NotePlayback.current?.stopSelf()}
                if(savedRate==null)playback.edit().remove("speed").apply()
                else playback.edit().putFloat("speed",savedRate).apply()
                runBlocking{
                    prefs.edit{p->
                        old[phone]?.let{p[phone]=it} ?: p.remove(phone)
                        old[linked]?.let{p[linked]=it} ?: p.remove(linked)
                    }
                }
                db.delete("messages","chat_id=?",arrayOf(chat))
            }
        }
    } finally {runOnMainSync{host.finish()};file.delete()}
}
