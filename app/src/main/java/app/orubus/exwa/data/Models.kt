package app.orubus.exwa.data

import org.json.JSONArray
import org.json.JSONObject

data class Chat(
    val id: String,
    val name: String,
    val lastMessage: String,
    val ts: Long,
    val unread: Int,
    val muted: Boolean = false,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val favorite: Boolean = false,
    val isGroup: Boolean = false,
    val hasContent: Boolean = true,
    val phone: String? = null,
    val profile: String = "",
    val localMatch: Boolean = false,
    val photoUri: String? = null,
    val customPhoto:Boolean=false,
    val previewReceipt:String="",
    val previewAuthor:PreviewAuthor?=null
)

data class PreviewAuthor(val id:String,val paired:String,val saved:String?,val fallback:String){
    fun label(group:String,opts:ExwaPrefs.Options,hidden:Set<String>,labels:Map<String,String>):String?{
        if(opts.on("previews",group) || listOf(group,id,paired).any{it in hidden || opts.concealed(it)})return null
        val text=(saved ?: labels[id] ?: labels[paired] ?: fallback).substringBefore('\n').trim()
        if(text.isBlank())return null
        return if(text.codePointCount(0,text.length)>26)text.substring(0,text.offsetByCodePoints(0,26))+"…" else text
    }
}

data class Message(
    val id: String,
    val chatId: String,
    val fromMe: Boolean,
    val ts: Long,
    val body: String,
    val kind: String = "text", // text | image | audio | video | document | sticker | call | status | reaction
    val deleted: Boolean = false,
    val viewOnce: Boolean = false,
    val status: String = "sent", // sent | delivered | read | played
    val meta: String = "",
    val sender: String = "",
    val edited: Boolean = false,
    val reactions: String = "",
    val senderName: String = ""
)

// Resolve the same label at every entry point, including a media item
// whose bubble is in the middle of a run and has no visible author row.
internal class ConversationAuthors(
    private val chat:String,
    private val title:String,
    private val senders:Map<String,String>,
    private val contacts:Map<String,String>,
    private val aliases:Map<String,String>,
    private val hidden:Set<String>?,
    private val options:ExwaPrefs.Options
){
    fun label(message:Message):String{
        if(message.fromMe)return "You"
        if(!chat.endsWith("@g.us"))return title
        val id=HistoryReader.base(message.sender)
        val linked=aliases[id]?.let(HistoryReader::base)
        if(id.isBlank() || id==chat || id.endsWith("@g.us") || hidden==null ||
            id in hidden || options.concealed(id) ||
            (linked!=null && (linked in hidden || options.concealed(linked))))return "Participant"
        val saved=senders[id]
        val contact=contacts[id] ?: linked?.let(contacts::get)
        val name=when{
            saved!=null && HistoryReader.usefulName(saved) -> saved
            contact!=null && HistoryReader.usefulName(contact) -> contact
            HistoryReader.usefulName(message.senderName) && !message.senderName.endsWith("@g.us") -> message.senderName
            else -> saved ?: HistoryReader.title(id,"")
        }
        return name.substringBefore('\n').trim().take(120).ifBlank{"Participant"}
    }
}

data class CallLog(
    val id: String,
    val name: String,
    val kind: String, // voice | video | missed
    val ts: Long,
    val outgoing: Boolean
)

object Json {

    fun chats(arr: JSONArray): List<Chat> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                Chat(
                    id = o.optString("id"),
                    name = o.optString("name", o.optString("id")),
                    lastMessage = o.optString("lastMessage"),
                    ts = o.optLong("ts"),
                    unread = o.optInt("unread"),
                    muted = o.optBoolean("muted"),
                    pinned = o.optBoolean("pinned"),
                    archived = o.optBoolean("archived"),
                    favorite = o.optBoolean("favorite"),
                    isGroup = o.optString("id").endsWith("@g.us")
                )
            )
        }
    }

    fun messages(arr: JSONArray): List<Message> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                Message(
                    id = o.optString("id"),
                    chatId = o.optString("chatId"),
                    fromMe = o.optBoolean("fromMe"),
                    ts = o.optLong("ts"),
                    body = app.orubus.exwa.call.CallWire.display(o.optString("body")),
                    kind = o.optString("kind", "text"),
                    deleted = o.optBoolean("deleted"),
                    viewOnce = o.optBoolean("viewOnce"),
                    status = o.optString("status", "sent"),
                    meta = o.optString("meta"),
                    sender = o.optString("sender"),
                    senderName = o.optString("senderName"),
                    edited = o.optBoolean("edited"),
                    reactions = o.optString("reactions")
                )
            )
        }
    }

    fun eventToMessage(data: JSONObject): Message = Message(
        id = data.optString("id"),
        chatId = data.optString("chatId", data.optString("from")),
        fromMe = data.optBoolean("fromMe"),
        ts = data.optLong("ts", System.currentTimeMillis()),
        body = app.orubus.exwa.call.CallWire.display(data.optString("body")),
        kind = data.optString("kind", "text"),
        deleted = data.optBoolean("deleted"),
        viewOnce = data.optBoolean("viewOnce") || data.optString("kind")=="view_once",
        status = data.optString("status", "sent"),
        meta = data.optString("meta"),
        sender = data.optString("sender"),
        edited = data.optBoolean("edited"),
        reactions = data.optString("reactions")
    )
}

object TimeFmt {
    fun inbox(ts:Long, now:Long=System.currentTimeMillis()):String {
        if(ts<=0L)return ""
        val day=java.util.Calendar.getInstance().apply{
            timeInMillis=now
            set(java.util.Calendar.HOUR_OF_DAY,0);set(java.util.Calendar.MINUTE,0)
            set(java.util.Calendar.SECOND,0);set(java.util.Calendar.MILLISECOND,0)
        }
        if(ts>=day.timeInMillis)return android.text.format.DateFormat.format("h:mm a",ts).toString()
        day.add(java.util.Calendar.DAY_OF_MONTH,-1)
        if(ts>=day.timeInMillis)return "Yesterday"
        day.add(java.util.Calendar.DAY_OF_MONTH,-5)
        return android.text.format.DateFormat.format(if(ts>=day.timeInMillis)"EEEE" else "dd/MM/yy",ts).toString()
    }

    fun short(ts: Long): String {
        if (ts <= 0) return ""
        val now = System.currentTimeMillis()
        val diff = now - ts
        val oneDay = 24L * 60 * 60 * 1000
        return when {
            diff < oneDay -> android.text.format.DateFormat.format("HH:mm", ts).toString()
            diff < 7 * oneDay -> android.text.format.DateFormat.format("EEE", ts).toString()
            else -> android.text.format.DateFormat.format("dd/MM/yy", ts).toString()
        }
    }
}
