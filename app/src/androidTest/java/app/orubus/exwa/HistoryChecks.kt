package app.orubus.exwa

import app.orubus.exwa.notify.NotificationEngine
import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.ui.screens.StickerMedia
import app.orubus.exwa.data.ExwaPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

// Only expose aggregate metrics. Never export identifiers, keys, message text or media.
class HistoryChecks : Instrumentation() {
    private var sampleMedia = false
    private var counts = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        sampleMedia = arguments?.getString("sampleMedia") == "yes"
        counts = arguments?.getString("localCounts") == "yes"
        start()
    }
    private suspend fun synthetic(out: Bundle) {
        val file = java.io.File.createTempFile("history-test", ".db", targetContext.cacheDir)
        val chat = "2345678999@lid"
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE chats(jid text, name text, ts int, unread int, muted int, pinned int, archived int, favorite int)")
                db.execSQL("CREATE TABLE prefs(k text,v text)")
                db.execSQL("CREATE TABLE messages(id text,chat_id text,from_me int,ts int,body text,kind text,deleted int,view_once int,status text,meta text,sender text,edited int,reactions text)")
                db.execSQL("INSERT INTO chats VALUES(?, '',1,0,0,0,1,0),('123456@lid','',1,0,0,0,0,0),('status@broadcast','',1,0,0,0,0,0)", arrayOf(chat))
                db.execSQL("INSERT INTO prefs VALUES(?, 'Test name')",arrayOf("contact:$chat"))
                db.beginTransaction()
                try {
                    repeat(206) { i ->
                        db.execSQL("INSERT INTO messages VALUES(?,?,0,?,?,?,0,0,'read','','',0,'')",
                            arrayOf(i.toString(),chat, i / 100, if (i<204) "text" else "", if (i==204) "sticker" else "text"))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            val reader = HistoryReader(targetContext,file)
            val list = reader.chats()
            check(list.size == 2 && list.first().name == "Test name" && list.first().archived)
            check(list.first().phone == null && list.first().lastMessage == "Sticker")
            check(!list.last().hasContent && list.last().name == "Contact · 3456")
            check(HistoryReader.number("12025550122:8@s.whatsapp.net") == "+12025550122")
            check(HistoryReader.number("12025550122@lid") == null)
            check(reader.totals() == HistoryReader.Totals(2,205,1,1))
            val alias = mapOf(chat to "12025550122@s.whatsapp.net")
            check(reader.chats(alias).first().phone == "+12025550122")
            check(reader.chats(matches=alias).first().localMatch)
            check(HistoryReader.preview("text","sample",true,false) == "Deleted · sample")
            check(HistoryReader.preview("text","sample",true,true) == "Message deleted")
            out.putString("contacts","passed")
            val first = reader.page(chat)
            val second = reader.page(chat,requireNotNull(first.older))
            val last = reader.page(chat,requireNotNull(second.older))
            check(last.older == null && (last.messages + second.messages + first.messages).map { it.id.toInt() } == (0..204).toList())
            out.putString("paging","passed")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("UPDATE messages SET sender='2345678999:4@lid' WHERE id='0'")
                db.execSQL("INSERT INTO prefs VALUES('number:2345678999@lid','12025550122@s.whatsapp.net')")
            }
            val sender = reader.groupSenders(chat,emptyMap(),emptyMap(),emptyMap()).getValue(chat)
            check(sender.filter(Char::isDigit)=="12025550122" && sender.contains("Test name"))
            out.putString("groupLabels","passed")
            val nm = targetContext.getSystemService(android.app.NotificationManager::class.java)
            val settings = ExwaPrefs(targetContext)
            val testId = java.util.UUID.randomUUID().toString()
            suspend fun emit(kind: String, payload: org.json.JSONObject) {
                NotificationEngine.handle(org.json.JSONObject().put("event",kind)
                    .put("data",payload.put("id",testId)),targetContext,settings)
                kotlinx.coroutines.delay(350)
            }
            fun active(tag: String) = nm.activeNotifications.any { it.tag == "$tag-$testId" }
            try {
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("muted",true))
                check(!active("msg"))
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("body","Local notification test"))
                check(active("msg"))
                emit("message.update",org.json.JSONObject().put("deleted",true))
                check(!active("msg"))
                emit("call.alert",org.json.JSONObject().put("ringing",true))
                check(active("call"))
                emit("call.alert",org.json.JSONObject().put("ringing",false))
                check(!active("call"))
                out.putString("alerts","passed")
            } finally {
                nm.cancel("msg-$testId",2)
                nm.cancel("call-$testId",2)
            }
            val key = ByteArray(32) { 9 }
            // Independently generated HKDF/AES-CBC/HMAC vector.
            val vector = android.util.Base64.decode("EmfjfFlQ/xO2lL/4dvJ0e6eW+eLG8kb1szE=",0)
            check(String(StickerMedia.open(key,vector)) == "test sticker")
            val audio = android.util.Base64.decode("S+w/+DVQIKgHwjCJOTxdzvSenNDL10LV2/Y=",0)
            check(String(StickerMedia.open(key,audio,true)) == "test audio")
            check(runCatching { StickerMedia.open(key,audio) }.isFailure)
            out.putString("audio","passed")
            vector[4] = 1
            check(runCatching { StickerMedia.open(key,vector) }.isFailure)
            val dir = targetContext.filesDir.resolve("media").apply { mkdirs() }
            val webp = java.io.File.createTempFile("test", ".webp",dir)
            try {
                val bmp = android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
                webp.outputStream().use { check(bmp.compress(android.graphics.Bitmap.CompressFormat.WEBP,90,it)) }
                val msg = first.messages.last().copy(meta = org.json.JSONObject().put("localPath",webp.path).toString())
                check(StickerMedia.load(targetContext,msg).intrinsicWidth > 0)
                check(runCatching { StickerMedia.load(targetContext,msg.copy(viewOnce=true)) }.isFailure)
                check(runCatching { StickerMedia.load(targetContext,msg.copy(deleted=true)) }.isFailure)
                out.putString("media","passed")
            } finally { webp.delete() }
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    override fun onStart() {
        val out = Bundle()
        try {
            if (!counts) runBlocking { synthetic(out) }
            else {
                val file = targetContext.filesDir.resolve("exwa.db")
                val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                SQLiteDatabase.openDatabase(file.path, null, flags) { }.use { db ->
                    fun count(name: String, sql: String) {
                        db.rawQuery(sql, null).use { check(it.moveToFirst()); out.putLong(name, it.getLong(0)) }
                    }
                    val chats = " FROM chats WHERE jid != 'status@broadcast'"
                    count("conversations", "SELECT COUNT(*)" + chats)
                    count("archived", "SELECT COUNT(*)" + chats + " AND archived=1")
                    count("groupAuthors", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender<>''")
                    count("groupPhones", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender LIKE '%@s.whatsapp.net'")
                    count("groupMissing", "SELECT count(*) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender=''")
                    count("groupMapped", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender LIKE '%@lid' AND EXISTS (SELECT 1 FROM prefs WHERE k='number:'||sender)")
                    count("groups", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@g.us'")
                    count("phoneIds", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@s.whatsapp.net'")
                    count("privateIds", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@lid'")
                    count("unnamed", "SELECT COUNT(*)" + chats + " AND trim(name)=''")
                    count("noPreview", "SELECT COUNT(*)" + chats + " AND trim(last_message)=''")
                    val active = " AND EXISTS(SELECT 1 FROM messages WHERE chat_id=jid AND (trim(body)<>'' OR kind<>'text' OR deleted<>0 OR view_once<>0))"
                    count("activePhones", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@s.whatsapp.net'")
                    count("activePrivate", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid'")
                    count("unresolved", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid' AND trim(name)='' AND NOT EXISTS(SELECT 1 FROM prefs WHERE k='contact:'||jid AND trim(v)<>'')")
                    count("numberMappings", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'number:%@lid' AND v LIKE '%@s.whatsapp.net'")
                    count("numberContacts", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@s.whatsapp.net'")
                    count("privateContacts", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@lid'")
                    count("pairedNumbers", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@lid' AND v LIKE '%@s.whatsapp.net'")
                    count("inboxPhones", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@s.whatsapp.net' AND archived=0")
                    count("inboxPrivate", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid' AND archived=0")
                    count("deleted", "SELECT COUNT(*) FROM messages WHERE deleted<>0")
                    count("kept", "SELECT COUNT(*) FROM messages WHERE deleted<>0 AND trim(body)<>''")
                    count("noRows", "SELECT COUNT(*)" + chats + " AND NOT EXISTS(SELECT 1 FROM messages WHERE chat_id=jid)")
                    count("noVisibleRows", "SELECT COUNT(*)" + chats + " AND NOT EXISTS(SELECT 1 FROM messages WHERE chat_id=jid AND (trim(body)<>'' OR kind<>'text' OR deleted<>0 OR view_once<>0))")
                    count("over100", "SELECT COUNT(*)" + chats + " AND (SELECT COUNT(*) FROM messages WHERE chat_id=jid)>100")
                    count("rows", "SELECT COUNT(*) FROM messages")
                    count("status", "SELECT COUNT(*) FROM messages WHERE chat_id='status@broadcast'")
                    count("blankText", "SELECT COUNT(*) FROM messages WHERE kind='text' AND trim(body)=''")
                    count("voiceNotes", "SELECT COUNT(*) FROM messages WHERE kind IN ('ptt','audio')")
                    count("stickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker'")
                    count("localStickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker' AND meta LIKE '%localPath%'")
                    count("fetchableStickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker' AND meta LIKE '%directPath%' AND meta LIKE '%mediaKey%'")
                    count("noChat", "SELECT COUNT(*) FROM messages WHERE NOT EXISTS(SELECT 1 FROM chats WHERE jid=chat_id)")
                    count("knownNames", "SELECT COUNT(*)" + chats + " AND EXISTS(SELECT 1 FROM prefs WHERE k='contact:'||jid AND trim(v)<>'')")
                }
                if (sampleMedia) {
                    // Use the same CDN and authenticated decoder as a visible sticker. Return counts only.
                    val metadata = SQLiteDatabase.openDatabase(file.path,null,flags) { }.use { db ->
                        db.rawQuery("""SELECT meta FROM messages WHERE kind='sticker' AND deleted=0 AND view_once=0
                            ORDER BY ts DESC LIMIT 3""", null).use { cursor ->
                            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                        }
                    }
                    val audio = SQLiteDatabase.openDatabase(file.path,null,flags) { }.use { db ->
                        db.rawQuery("""SELECT meta FROM messages WHERE kind IN ('ptt','audio') AND deleted=0
                            AND view_once=0 AND meta LIKE '%mediaKey%' ORDER BY ts DESC LIMIT 1""",null).use {
                            if (it.moveToFirst()) it.getString(0) else null
                        }
                    }
                    if(audio!=null) {
                        val msg = app.orubus.exwa.data.Message("", "",false,0,"","ptt",meta=audio)
                        val verified = runCatching { runBlocking { StickerMedia.mediaBytes(targetContext,msg).isNotEmpty() } }
                        out.putBoolean("audioVerified",verified.getOrDefault(false))
                    }
                    out.putInt("sampleSize",metadata.size)
                    runBlocking {
                        metadata.forEach { meta ->
                            val result = try {
                                val msg = app.orubus.exwa.data.Message("", "",false,0,"","sticker",meta=meta)
                                StickerMedia.load(targetContext,msg)
                                "decoded"
                            } catch (e: Exception) { e.javaClass.simpleName }
                            out.putInt(result,out.getInt(result)+1)
                        }
                    }
                }
                val reader = HistoryReader(targetContext)
                val labels = runBlocking { reader.chats() }
                out.putInt("activeNumbers", labels.count { it.hasContent && it.phone != null })
                out.putInt("savedNames", labels.count { it.hasContent && it.phone != null && !it.name.startsWith("+") })
                val totals = runBlocking { reader.totals() }
                out.putLong("displayable",totals.messages)
                out.putLong("visibleChats",totals.chats - totals.empty)
                val summary = runBlocking { ExwaPrefs(targetContext).syncSummary.first() }
                out.putString("transfer",when {
                    summary.startsWith("Partial") -> "partial"
                    summary.startsWith("Imported") -> "no_omission_reported"
                    else -> "unknown"
                })
            }
            val intent = android.content.Intent(targetContext, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySync(intent)
            val ping = runBlocking { app.orubus.exwa.data.CoreBus.request("ping") }
            check(ping.optBoolean("ok"))
            out.putString("ipc","passed")
            out.putBoolean("registered",ping.getJSONObject("result").optBoolean("registered"))
            finish(Activity.RESULT_OK,out)
        } catch (e: Throwable) {
            out.putString("error",e.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED,out)
        }
    }
}
