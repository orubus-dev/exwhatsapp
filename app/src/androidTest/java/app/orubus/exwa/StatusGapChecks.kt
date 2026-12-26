package app.orubus.exwa

import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.Message
import app.orubus.exwa.ui.screens.statusLiked
import app.orubus.exwa.ui.screens.statusReaction
import java.io.File
import org.json.JSONObject

// Exercise a direct-thread event and an unchanged carousel, without reading an account.
internal suspend fun Instrumentation.statusGapChecks(out:Bundle){
    val fixture=File.createTempFile("status-gap-", ".db",targetContext.cacheDir)
    val now=System.currentTimeMillis()
    val phone="12025550155@s.whatsapp.net"
    val lid="559988@lid"
    val own=Message("my-post","status@broadcast",true,now-30000L,"Day","status")
    val post=own.copy(id="post",fromMe=false,sender="559988:2@lid")
    val like=checkNotNull(post.statusReaction(true,now))
    check(like.getString("chatId")==lid && like.getString("id")==post.id && like.getString("emoji")=="❤️")
    check(!like.has("text") && !like.has("audience") && !like.has("toggle"))
    check(post.statusReaction(false,now)?.getString("emoji")=="")
    check(post.copy(reactions=phone+":❤️").statusLiked() && post.copy(reactions=phone+":💚").statusLiked())
    check(!post.copy(reactions=phone+":❤️‍🔥").statusLiked())
    check(listOf(own,post.copy(deleted=true),post.copy(viewOnce=true),post.copy(sender="42@g.us"),
        post.copy(chatId=phone),post.copy(ts=now-86400000L)).all{it.statusReaction(true,now)==null})
    out.putString("privateStatusLike","passed")
    val reader=HistoryReader(targetContext,fixture)
    try {
        SQLiteDatabase.openOrCreateDatabase(fixture,null).use{db->
            db.execSQL("CREATE TABLE prefs(k text PRIMARY KEY,v text)")
            db.execSQL("CREATE TABLE status_views(post text, viewer text, seen integer)")
            db.execSQL("CREATE TABLE messages(id text,chat_id text,from_me integer,ts integer,body text,kind text,deleted integer,view_once integer,status text,meta text,sender text,edited integer,reactions text)")
            db.execSQL("INSERT INTO prefs VALUES(?,?)",arrayOf("number:"+lid,phone))
            db.execSQL("INSERT INTO status_views VALUES(?,?,?)",arrayOf(own.id,"559988:2@lid",now-20000L))
            db.execSQL("INSERT INTO messages VALUES(?, ?,1,?,?,'status',0,0,'sent','{}','',0,?)",
                arrayOf(own.id,own.chatId,own.ts,own.body,phone+":❤️"))
            db.execSQL("INSERT INTO messages VALUES('other-post','status@broadcast',0,?,'Ocean','status',0,0,'read','{}',?,0,'')",
                arrayOf(own.ts,lid))
            val metadata=JSONObject().put("quoted",JSONObject().put("status",true).put("stanzaId",own.id))
            db.execSQL("INSERT INTO messages VALUES('a',?,0,?,'Private reply','text',0,0,'read',?,'',0,'')",
                arrayOf(lid,now-5000L,metadata.toString()))
            val policy=ExwaPrefs.Options(JSONObject().put(phone+"|previews","true").toString())
            val first=reader.activity(listOf(own),emptySet(),policy,now).getValue(own.id).single()
            check(first.peer==phone && first.thread==lid && first.seen==now-20000L)
            check(first.reaction=="❤️" && first.replies.single().preview=="Reply")
            db.execSQL("UPDATE messages SET reactions='' WHERE id=?",arrayOf(own.id))
            val after=reader.activity(listOf(own.copy(reactions=phone+":❤️")),emptySet(),policy,now)
            check(after.getValue(own.id).single().reaction.isEmpty())
            check(reader.activity(listOf(own),setOf(phone),policy,now)[own.id].orEmpty().isEmpty())
            out.putString("liveStatusReactions","passed")
            val reply=Message("b",phone,true,now-4000L,"Response")
            check(reader.statusQuote(reply,"other-post",now)?.body=="Ocean")
            check(reader.statusQuote(reply.copy(chatId="12025550156@s.whatsapp.net"),"other-post",now)==null)
            db.execSQL("DELETE FROM prefs")
            check(reader.statusQuote(reply,"other-post",now)==null)
            out.putString("linkedStatusQuote","passed")
            val room="12025550188@s.whatsapp.net"
            db.execSQL("CREATE TABLE chats(jid text PRIMARY KEY,unread integer)")
            db.execSQL("INSERT INTO chats VALUES(?,2200)",arrayOf(room))
            db.execSQL("CREATE INDEX ordered_messages ON messages(chat_id,ts)")
            db.execSQL("CREATE UNIQUE INDEX lookup_message ON messages(chat_id,id)")
            db.beginTransaction()
            try {
                repeat(2200){i->
                    db.execSQL("INSERT INTO messages VALUES(?,?,0,?,'Read me','text',0,0,'sent','{}','',0,'')",
                        arrayOf("gap-$i",room,now+i/180))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            val boundary=requireNotNull(reader.unreadBoundary(room))
            check(boundary.id=="gap-0" && boundary.count==2200)
            val page=requireNotNull(reader.readingPage(room,boundary.id))
            check(page.messages.size==80 && page.messages.first().id==boundary.id)
            check(reader.readingPage(room,"a")==null) // different chat
            check(reader.readingPage(room,"missing")==null)
            db.execSQL("UPDATE messages SET status='read' WHERE chat_id=? AND rowid<(SELECT rowid FROM messages WHERE id='gap-13')",arrayOf(room))
            db.execSQL("UPDATE chats SET unread=2187 WHERE jid=?",arrayOf(room))
            val resumed=checkNotNull(reader.unreadBoundary(room))
            check(resumed.id=="gap-13" && resumed.count==2187)
            check(reader.readingPage(room,resumed.id)?.messages?.first()?.id=="gap-13")
            // Even if historical deliveries still show 'sent', a zero badge
            // must take us to the latest page. No scroll bookmark can win.
            db.execSQL("UPDATE chats SET unread=0 WHERE jid=?",arrayOf(room))
            check(reader.unreadBoundary(room)==null && reader.readingPage(room,null)==null)
            check(reader.page(room).messages.last().id=="gap-2199")
            db.execSQL("UPDATE chats SET unread=1 WHERE jid=?",arrayOf(room))
            check(reader.unreadBoundary(room)?.id=="gap-2199")
            out.putString("chatReentry","passed")
            val keys=page.messages.mapTo(mutableListOf()){it.id}
            var cursor=page.next
            while(cursor!=null){
                val more=requireNotNull(reader.readingPage(room,null,cursor))
                check(more.messages.isNotEmpty() && more.messages.size<=80 && more.next!=cursor)
                keys+=more.messages.map{it.id}
                cursor=more.next
            }
            check(keys==List(2200){"gap-$it"})
            out.putString("deepUnreadSeek","passed")
            db.beginTransaction()
            try{
                repeat(45){i->
                    db.execSQL("INSERT INTO messages VALUES(?,?,0,?,'Notes','document',?,?,'sent',?,'',0,'')",
                        arrayOf("doc-$i",room,now,if(i==42)1 else 0,if(i==43)1 else 0,
                            JSONObject().put("fileName","report-$i.pdf").toString()))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            val front=reader.documents(room,"")
            val rest=reader.documents(room,"",front.last())
            check(front.size==40 && rest.size==3)
            check((front+rest).map{it.message.id}.toSet().size==43)
            check(reader.documents(room,"REPORT-4.PDF").single().message.id=="doc-4")
            check(reader.documents(room,"report-43.pdf").isEmpty())
            val allowed=HistoryReader.DocumentAccess(ExwaPrefs.Options(),emptySet())
            check(reader.documents(null,"report-4.pdf",access=allowed).single().message.chatId==room)
            check(reader.documents(null,"report-4.pdf",access=allowed.copy(hidden=setOf(HistoryReader.base(room)))).isEmpty())
            val locked=ExwaPrefs.Options(JSONObject().put("$room|locked",true).toString())
            check(reader.documents(null,"report-4.pdf",access=allowed.copy(options=locked)).isEmpty())
            out.putString("documentSearch","passed")
        }
    }finally{SQLiteDatabase.deleteDatabase(fixture)}
}
