package app.orubus.exwa

import app.orubus.exwa.notify.NotificationEngine
import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.ui.screens.StickerMedia
import app.orubus.exwa.ui.screens.OpusNote
import app.orubus.exwa.ui.screens.verifiedCallId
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
            val base=targetContext.packageName
            check(Accounts.slotOf(base,base)==1)
            for(i in 2..3) {
                check(Accounts.slotOf(base+":account"+i,base)==i)
                check(Accounts.slotOf(base+":engine"+i,base)==i)
            }
            check(runCatching{Accounts.slotOf(base+":invalid",base)}.isFailure)
            check(Accounts.range.map{Accounts.root(targetContext.filesDir,it).canonicalPath}.distinct().size==3)
            check(Accounts.root(targetContext.filesDir,1)==targetContext.filesDir)
            out.putString("accountPaths","passed")
            val proof=app.orubus.exwa.engine.HandoffProof
            val sid="ab".repeat(16)
            val firstProof=proof.derive(sid,"123456",1)
            check(firstProof.matches(Regex("[0-9a-f]{64}")))
            check(firstProof==proof.derive(sid,"123456",1))
            check(firstProof!=proof.derive(sid,"123456",2))
            check(firstProof!=proof.derive(sid,"654321",1))
            check(firstProof!=proof.derive("bc".repeat(16),"123456",1))
            check(runCatching{proof.derive("bad","123456",1)}.isFailure)
            // A test-only digest, never the handoff secret. The second test
            // launch must reproduce it after a full process restart.
            val marker=targetContext.cacheDir.resolve("proof-fixture-v1")
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(firstProof.toByteArray())
            if(marker.exists()) {
                check(marker.readBytes().contentEquals(digest))
                out.putString("handoffRestart","passed")
            } else marker.writeBytes(digest)
            out.putString("handoff","passed")
            val activity=org.json.JSONObject().put("chatId","12@lid").put("online",true)
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"12@lid",50000L)=="Online")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"42@lid",50000L)==null)
            activity.put("online",false).put("last","deny")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"12@lid",50000L)=="")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity.put("last",20),"12@lid",50000L)!!.startsWith("Last seen"))
            out.putString("presence","passed")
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
            val head="OpusHead".toByteArray()+byteArrayOf(1,1,56,1,-128,-69,0,0,0,0,0)
            val tags="OpusTags".toByteArray()+ByteArray(8)
            val ogg=java.io.ByteArrayOutputStream()
            ogg.write(OpusNote.page(head,7,0,0,2))
            ogg.write(OpusNote.page(tags,7,1,0,0))
            repeat(400){i->ogg.write(OpusNote.page(byteArrayOf(-8,-1,-2),7,i+2,(i+1)*960L,if(i==399)4 else 0))}
            val bytes=ogg.toByteArray()
            val clip=OpusNote.normalize(bytes)
            check(clip.seconds==8 && OpusNote.normalize(clip.data).data.contentEquals(clip.data))
            check(runCatching { OpusNote.normalize(bytes.copyOf(bytes.size-2)) }.isFailure)
            bytes[bytes.lastIndex]=0
            check(runCatching { OpusNote.normalize(bytes) }.isFailure)
            val player=android.media.MediaPlayer()
            try {
                player.setDataSource(app.orubus.exwa.ui.screens.VoiceSource(clip.data))
                player.prepare()
                check(player.duration in 7800..8200)
                player.setVolume(0f,0f)
                player.start()
                kotlinx.coroutines.delay(800)
                check(player.currentPosition>0)
            } finally {player.release()}
            out.putString("opusPlayback","passed")
            val wave=java.io.File.createTempFile("wav-test",".wav",targetContext.cacheDir)
            try {
                app.orubus.exwa.ui.screens.writeWave(clip.data,wave)
                check(wave.length() in 740000L..780000L)
                check(wave.inputStream().use{it.read()==82})
                out.putString("wav","passed")
                check(app.orubus.exwa.ui.screens.OfflineSpeech.transcribe(targetContext,wave).isBlank())
                out.putString("offlineSpeech","passed")
                val sound=java.io.File.createTempFile("testclip",".mp4",targetContext.cacheDir)
                val art=android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
                val probe=android.media.MediaMetadataRetriever()
                try {
                    app.orubus.exwa.features.makeSoundClip(art,wave,sound)
                    probe.setDataSource(sound.path)
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes")
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 7700..8400)
                    check(probe.frameAtTime!=null)
                    out.putString("soundClip","passed")
                } finally {probe.release();art.recycle();sound.delete()}
            } finally {wave.delete()}
            val caption="x".repeat(649)+"🌙".repeat(400)
            val split=app.orubus.exwa.ui.screens.statusChunks(caption)
            check(split.joinToString("")==caption && split.none{it.last().isHighSurrogate()})
            val input=android.graphics.Bitmap.createBitmap(16,12,android.graphics.Bitmap.Config.ARGB_8888)
            val double=app.orubus.exwa.features.composePicture(listOf(input),true)
            check(double.width==32 && double.height==24)
            val collage=app.orubus.exwa.features.composePicture(listOf(input,double,input),false)
            check(collage.width==1080 && collage.height==1920)
            collage.recycle();double.recycle();input.recycle()
            out.putString("studio","passed")
            val ids=listOf(7L to "12025550122@s.whatsapp.net")
            check(verifiedCallId(ids,"+12025550122")==7L && verifiedCallId(ids,"+12025550123")==null)
            check(verifiedCallId(ids+listOf(8L to "12025550122@s.whatsapp.net"),"+12025550122")==null)
            out.putString("callMatching","passed")
            val opts=ExwaPrefs.Options(org.json.JSONObject().put("$chat|pin:17","true")
                .put("$chat|book:14","Work").put("$chat|locked","true").toString())
            check(opts.concealed(chat) && opts.quiet(chat) && !opts.concealed("other"))
            check(reader.library(chat,"Pinned",opts).single().id=="17")
            check(reader.library(chat,"Collections",opts).single().id=="14")
            check(reader.library(chat,"Media",opts).single().id=="204")
            out.putString("chatTools","passed")
            val automatic=ExwaPrefs.Options(org.json.JSONObject().put("$chat|keyword","hours")
                .put("$chat|response","Open weekdays").put("$chat|respond","true").toString())
            val rules=app.orubus.exwa.notify.BusinessRules
            check(rules.match(automatic,chat,"HOURS",345)!=null)
            check(rules.match(automatic,chat,"hours tomorrow",345)==null)
            check(rules.match(automatic,chat,"hours",60001)==null)
            check(rules.match(automatic,"other@lid","hours",345)==null)
            check(rules.match(opts,chat,"hours",345)==null)
            out.putString("rules","passed")
            var testId = java.util.UUID.randomUUID().toString()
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
                testId=java.util.UUID.randomUUID().toString()
                settings.option("locked",true,chat)
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("body","Private test"))
                check(!active("msg"))
                settings.option("locked","",chat)
                settings.option("silentVoice",true)
                emit("call.alert",org.json.JSONObject().put("chatId",chat).put("ringing",true))
                check(!active("call"))
                settings.option("silentVoice","")
                settings.option("ghost",true)
                check(settings.deliveryPrivacy.first().let {it.hidePlayed && it.anonymous && it.hideReceipts && it.hideTyping && it.hideRecording && it.presence})
                settings.option("ghost","")
                out.putString("privacy","passed")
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
                val kept=msg.copy(fromMe=false,deleted=true)
                check(app.orubus.exwa.ui.screens.permanentBytes(targetContext,kept).contentEquals(webp.readBytes()))
                check(!app.orubus.exwa.ui.screens.permanentEligible(kept.copy(viewOnce=true)))
                check(!app.orubus.exwa.ui.screens.permanentEligible(kept.copy(fromMe=true)))
                check(app.orubus.exwa.ui.screens.permanentBytes(targetContext,kept.copy(kind="text",body="test")).decodeToString()=="test")
                out.putString("permanentCopy","passed")
                out.putString("media","passed")
                val zip=java.io.ByteArrayOutputStream()
                check(app.orubus.exwa.ui.screens.saveBatch(targetContext,msg.chatId,listOf(msg),zip){_,_->}==1)
                java.util.zip.ZipInputStream(zip.toByteArray().inputStream()).use {
                    check(it.nextEntry.name=="exwa-001.webp")
                    check(it.readBytes().contentEquals(webp.readBytes()))
                }
                for(invalid in listOf(msg.copy(chatId="other"),msg.copy(deleted=true),msg.copy(viewOnce=true))) {
                    check(runCatching {app.orubus.exwa.ui.screens.saveBatch(targetContext,msg.chatId,listOf(invalid),zip){_,_->}}.isFailure)
                }
                out.putString("batch","passed")
            } finally { webp.delete() }
            val poll=app.orubus.exwa.ui.screens.ReplyPoll("Where?",listOf("Here","There"))
            check(app.orubus.exwa.ui.screens.ReplyPoll.parse(poll.encode())==poll)
            check(!poll.copy(choices=listOf("Yes","yes")).valid)
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use {db->
                fun vote(n:Int,who:String,v:Int,group:String="12@g.us",quote:String="Q",deleted:Int=0){
                    db.execSQL("INSERT INTO messages VALUES(?,?,0,?,?,'text',?,0,'read',?,?,0,'')",arrayOf(
                        "vote"+n,group,n,v.toString(),deleted,org.json.JSONObject().put("quoted",org.json.JSONObject().put("stanzaId",quote)).toString(),who))
                }
                vote(1,"123@lid",1);vote(2,"123:1@lid",2);vote(3,"456@lid",2)
                vote(4,"789@lid",1,deleted=1);vote(5,"100@lid",1,group="13@g.us");vote(6,"100@lid",1,quote="R")
            }
            check(reader.votes("12@g.us","Q",2).contentEquals(intArrayOf(0,2)))
            out.putString("polls","passed")
            val source=java.io.File.createTempFile("source",".mp4",targetContext.cacheDir)
            val resized=java.io.File.createTempFile("output",".mp4",targetContext.cacheDir)
            try {
                context.assets.open("gradient.mp4").use {src->source.outputStream().use {src.copyTo(it)}}
                kotlinx.coroutines.withTimeout(45000) {
                    app.orubus.exwa.features.convertVideo(targetContext,android.net.Uri.fromFile(source),resized,false){}
                }
                val probe=android.media.MediaMetadataRetriever()
                try {
                    probe.setDataSource(resized.path)
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)=="480")
                    check(probe.frameAtTime!=null)
                } finally {probe.release()}
                out.putString("video","passed")
            } finally {source.delete();resized.delete()}
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    override fun onStart() {
        val out = Bundle()
        try {
            if (!counts) runBlocking {
                synthetic(out)
                if(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu")){
                    peerCheck(targetContext,false)
                    out.putString("voiceRTC","passed")
                    peerCheck(targetContext,true)
                    out.putString("videoRTC","passed")
                }
            }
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
            if(!counts) android.util.Log.e("LabFixture","Synthetic failure",e)
            finish(Activity.RESULT_CANCELED,out)
        }
    }
}
