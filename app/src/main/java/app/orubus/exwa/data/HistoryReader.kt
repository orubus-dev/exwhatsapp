package app.orubus.exwa.data

import org.json.JSONObject
import kotlinx.coroutines.flow.first
import app.orubus.exwa.Accounts
import app.orubus.exwa.call.CallWire

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The engine owns every write. Read the indexed history in short, read-only snapshots. */
class HistoryReader(private val context: Context, private val file: File = Accounts.historyFile(context)) {
    companion object {
        private const val VISIBLE = "(kind <> 'text' OR trim(body, char(9,10,13,32,160)) <> '' OR deleted <> 0 OR view_once <> 0)"
        private const val PAGE = 80
        fun number(jid: String): String? {
            if (jid.substringAfter('@') !in setOf("s.whatsapp.net", "c.us")) return null
            val raw = jid.substringBefore('@').substringBefore(':')
            return if (raw.length in 7..15 && raw.all { it in '0'..'9' }) "+$raw" else null
        }
        fun base(jid: String) = jid.replaceBefore('@',jid.substringBefore('@').substringBefore(':'))

        fun formatted(phone: String): String =
            PhoneNumberUtils.formatNumber(phone, Locale.getDefault().country) ?: phone

        private val numericLabel=Regex("[+()0-9 .-]+")
        fun usefulName(s:String):Boolean {
            val value=s.trim()
            return value.isNotEmpty() && value!="null" && !value.endsWith("@lid") &&
                !value.endsWith("@s.whatsapp.net") && !value.endsWith("@c.us") &&
                !value.startsWith("Contact · ") && !value.matches(numericLabel)
        }

        fun title(jid: String, name: String, phone: String? = number(jid)): String {
            val real = name.trim().takeUnless { it.isBlank() || it == "null" || it == jid || it.endsWith("@lid") }
            if (real != null) return real.take(120)
            if (phone != null) return formatted(phone)
            val type = when {
                jid.endsWith("@g.us") -> "Group"
                jid.endsWith("@newsletter") -> "Channel"
                jid.endsWith("@broadcast") -> "Broadcast"
                else -> "Contact"
            }
            return "$type · ${jid.substringBefore('@').takeLast(4)}"
        }
        fun preview(kind: String, text: String, deleted: Boolean, once: Boolean): String = when {
            text.startsWith(CallWire.PREFIX) -> "exwa call"
            deleted && kind == "text" && text.isNotBlank() && !once -> "Deleted · " + text.take(120)
            deleted -> "Message deleted"
            once -> "View once"
            kind == "sticker" -> "Sticker"
            kind == "ptt" -> "Voice message"
            text.isNotBlank() -> text.replace('\n', ' ').trim()
            kind == "image" -> "Photo"
            kind == "text" || kind.isBlank() -> "Message unavailable"
            else -> kind.replaceFirstChar { it.uppercaseChar() }
        }
    }

    private suspend fun <T> read(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        // Do not let Android's default corruption handler remove another process's store.
        SQLiteDatabase.openDatabase(file.path, null, flags) { }.use(block)
    }

    // Match only phone numbers explicitly shared by WhatsApp. A LID is never a phone number.
    private data class Saved(val name: String, val photo: String?)
    private var previousQuery: Set<String> = emptySet()
    private var previousResult: Map<String,Saved> = emptyMap()
    private var validUntil = 0L
    private val bookRevision=java.util.concurrent.atomic.AtomicLong()
    private var resolvedRevision=-1L

    // Never wait on the Contacts provider's monitor on the UI thread.
    fun refreshNames(){bookRevision.incrementAndGet()}

    @Synchronized
    private fun savedNames(numbers: Set<String>): Map<String,Saved> {
        if (numbers.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyMap()
        val now = android.os.SystemClock.elapsedRealtime()
        val revision=bookRevision.get()
        if (revision==resolvedRevision && now < validUntil && previousQuery.containsAll(numbers)) return previousResult
        val result = mutableMapOf<String,Saved>()
        runCatching {
            numbers.chunked(200).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI),
                    ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER + " IN ($placeholders)",
                    chunk.toTypedArray(), null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(1).orEmpty().trim()
                        if (name.isNotBlank()) result[cur.getString(0)] = Saved(name,
                            cur.getString(2)?.takeIf { it.startsWith("content://com.android.contacts/") })
                    }
                }
            }
        }
        // Some SIM and locally stored entries have no normalized column.
        // Compare full international numbers only. Never guess from a suffix.
        if (result.size < numbers.size) runCatching {
            val telephony = context.getSystemService(android.telephony.TelephonyManager::class.java)
            val country = telephony?.simCountryIso.orEmpty().ifBlank {
                telephony?.networkCountryIso.orEmpty()
            }.ifBlank { Locale.getDefault().country }.uppercase(Locale.ROOT)
            val missing = numbers - result.keys
            val ambiguous = mutableSetOf<String>()
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER,ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI),
                "(data4 IS NULL OR data4='')",null,null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val raw = cursor.getString(0) ?: continue
                    val key = PhoneNumberUtils.formatNumberToE164(raw,country) ?: continue
                    if (key !in missing) continue
                    val name = cursor.getString(1).orEmpty().trim()
                    if (name.isBlank()) continue
                    if (result[key]?.name?.let { it != name } == true) ambiguous += key
                    result[key] = Saved(name, cursor.getString(2)?.takeIf { it.startsWith("content://com.android.contacts/") })
                }
            }
            ambiguous.forEach { result.remove(it) }
        }
        previousQuery = numbers
        previousResult = result
        resolvedRevision = revision
        validUntil = android.os.SystemClock.elapsedRealtime() + 30000
        return result
    }

    data class Contact(val jid: String, val name: String, val number: String)

    // Push names identify a sender. Only linked address-book entries and exact
    // device contact matches belong to the default Status audience.
    suspend fun statusContacts(options:ExwaPrefs.Options,vault:String,own:String):List<StatusContact> = read { db ->
        val hidden=org.json.JSONArray(vault)
        val blocked=(0 until hidden.length()).mapTo(hashSetOf()){base(hidden.getString(it))}
        fun excluded(id:String)=id in blocked || options.concealed(id) || options.on("private",id)
        val names=linkedMapOf<String,String>()
        val saved=hashSetOf<String>()
        fun canonical(jid:String)=number(jid)?.drop(1)?.plus("@s.whatsapp.net")
        db.rawQuery("SELECT jid FROM chats",null).use { c->
            while(c.moveToNext()) canonical(c.getString(0))?.let{names[it]=""}
        }
        db.rawQuery("""SELECT k,v FROM prefs WHERE k LIKE 'address:%' OR k LIKE 'contact:%'
            OR k LIKE 'number:%' ORDER BY k DESC""",null).use {c->
            while(c.moveToNext()){
                val key=c.getString(0)
                val source=base(key.substringAfter(':'))
                val alias=key.startsWith("number:")
                val value=c.getString(1).orEmpty().trim()
                val id=canonical(if(alias)value else source) ?: continue
                if(excluded(source))blocked.add(id)
                if(alias)names.putIfAbsent(id,"")
                else if(value.isNotEmpty()){
                    names[id]=value.take(120)
                    if(key.startsWith("address:"))saved.add(id)
                }
            }
        }
        val device=savedNames(names.keys.mapNotNullTo(hashSetOf()){number(it)})
        names.mapNotNull{(id,name)->
            val phone=number(id) ?: return@mapNotNull null
            if(phone.drop(1)==own.filter(Char::isDigit) || excluded(id))return@mapNotNull null
            StatusContact(id,device[phone]?.name ?: title(id,name),id in saved || phone in device)
        }.sortedBy{it.name.lowercase()}
    }

    suspend fun contacts(): List<Contact> = read { db ->
        val contacts = mutableListOf<Contact>()
        db.rawQuery("""SELECT substr(k,9),v FROM prefs WHERE
            (k LIKE 'contact:%@s.whatsapp.net' OR k LIKE 'address:%@s.whatsapp.net')
            AND trim(v)<>'' ORDER BY k ASC""",null).use {
            while (it.moveToNext()) {
                val jid = it.getString(0)
                val phone = number(jid) ?: continue
                contacts += Contact(jid, it.getString(1).trim().take(120),phone)
            }
        }
        val device=savedNames(contacts.mapTo(mutableSetOf()){it.number})
        contacts.distinctBy { it.number }.map { c->device[c.number]?.let{c.copy(name=it.name)}?:c }.sortedBy { it.name.lowercase() }
    }

    private fun dbHasMappings(db: SQLiteDatabase) =
        db.rawQuery("SELECT 1 FROM prefs WHERE k LIKE 'number:%' LIMIT 1",null).use { it.moveToFirst() }

    private fun SQLiteDatabase.fetch(prefix:String,keys:Set<String>,store:MutableMap<String,String>){
        for(batch in keys.chunked(150)){
            val slots=batch.joinToString(","){"?"}
            rawQuery("SELECT k,v FROM prefs WHERE k IN ($slots)",batch.map{prefix+it}.toTypedArray()).use{c->
                while(c.moveToNext()){
                    val id=c.getString(0).removePrefix(prefix)
                    val v=c.getString(1).orEmpty().trim()
                    if(prefix=="number:"){
                        if(id.endsWith("@lid") && number(v)!=null)store[id]=base(v)
                    }else if(usefulName(v))store[id]=v.take(120)
                }
            }
        }
    }

    suspend fun chats(aliases: Map<String,String> = emptyMap(),
                      matches: Map<String,String> = emptyMap(), firstScreen:Boolean=false): List<Chat> = read { db ->
        // Materialize the shortlist BEFORE fetching previews. Otherwise SQLite can
        // run the correlated message and preference lookups for the entire inbox.
        val source=if(firstScreen)"""(SELECT * FROM chats
            WHERE jid<>'status@broadcast' AND EXISTS (SELECT 1 FROM messages WHERE chat_id=chats.jid)
            ORDER BY archived,pinned DESC,(SELECT ts FROM messages WHERE chat_id=chats.jid AND $VISIBLE ORDER BY ts DESC,rowid DESC LIMIT 1) DESC,jid LIMIT 10)""" else "chats"
        val sql = """
            SELECT c.jid, coalesce(nullif(trim(c.name),''), n.v, ''), c.ts,
                   c.unread,c.muted,c.pinned,c.archived,c.favorite,
                   m.ts,substr(m.body,1,180),m.kind,m.deleted,m.view_once, a.v, ab.v, n.v, m.from_me, m.status, m.sender
            FROM $source c LEFT JOIN prefs n ON n.k='contact:'||c.jid
            LEFT JOIN prefs ab ON ab.k='address:'||c.jid
            LEFT JOIN prefs a ON a.k='number:'||c.jid
            LEFT JOIN messages m ON m.rowid=(
                SELECT rowid FROM messages WHERE chat_id=c.jid AND $VISIBLE
                ORDER BY ts DESC,rowid DESC LIMIT 1)
            WHERE c.jid<>'status@broadcast'
        """.trimIndent()
        val authors=mutableMapOf<String,String>()
        val rows = mutableListOf<Chat>()
        val imported = mutableMapOf<String,String>()
        val address = mutableMapOf<String,String>()
        if (!firstScreen && (aliases.isNotEmpty() || matches.isNotEmpty() || dbHasMappings(db))) {
            db.rawQuery("SELECT substr(k,9),v FROM prefs WHERE k LIKE 'address:%' AND trim(v)<>''",null).use {
                while (it.moveToNext()) address[it.getString(0)] = it.getString(1)
            }
            db.rawQuery("SELECT substr(k,9),v FROM prefs WHERE k LIKE 'contact:%' AND trim(v)<>''",null).use {
                while (it.moveToNext()) imported[it.getString(0)] = it.getString(1)
            }
        }
        db.rawQuery(sql,null).use { c ->
            while (c.moveToNext()) {
                val jid = c.getString(0)
                c.getString(14)?.let{address[jid]=it}
                c.getString(15)?.let{imported[jid]=it}
                val hasContent = !c.isNull(8)
                val text = if (hasContent) preview(c.getString(10), c.getString(9).orEmpty(), c.getInt(11)!=0, c.getInt(12)!=0)
                    else "No messages in this transfer"
                val known = number(jid) ?: if (jid.endsWith("@lid"))
                    c.getString(13)?.let(::number) ?: aliases[jid]?.let(::number) else null
                val local = if (known == null && jid.endsWith("@lid")) matches[jid]?.let(::number) else null
                if(jid.endsWith("@g.us") && hasContent && c.getInt(16)==0 && c.getInt(11)==0 && c.getInt(12)==0){
                    val author=base(c.getString(18).orEmpty())
                    if(author.endsWith("@lid") || number(author)!=null)authors[jid]=author
                }
                rows += Chat(jid, c.getString(1), text, if (hasContent) c.getLong(8) else c.getLong(2),
                    c.getInt(3), c.getInt(4)!=0,c.getInt(5)!=0,c.getInt(6)!=0,c.getInt(7)!=0,
                    jid.endsWith("@g.us"),hasContent, known ?: local, localMatch = local != null,
                    previewReceipt=if(hasContent && c.getInt(16)!=0 && c.getInt(11)==0)c.getString(17).orEmpty() else "")
            }
        }
        // Collect participants with the inbox, including authors without a
        // direct thread. Share the existing Android Contacts lookup.
        val senders=authors.values.toSet()
        val links=mutableMapOf<String,String>()
        db.fetch("number:",senders.filter{it.endsWith("@lid")}.toSet(),links)
        val paired=senders.associateWith{id->links[id] ?: aliases[id] ?: matches[id] ?: id}
        val ids=senders+paired.values
        db.fetch("contact:",ids-imported.keys,imported)
        db.fetch("address:",ids-address.keys,address)
        val names=savedNames(rows.mapNotNull{it.phone}.toSet()+paired.values.mapNotNull(::number))
        val bySender=paired.mapValues{(id,pair)->
            val phone=number(pair)
            val book=sequenceOf(address[id],address[pair]).filterNotNull().firstOrNull(::usefulName)
            val profile=sequenceOf(imported[id],imported[pair]).filterNotNull().firstOrNull(::usefulName)
            PreviewAuthor(id,pair,names[phone]?.name,book ?: profile?.let{"~"+it.removePrefix("~")}
                ?: phone?.let(::formatted).orEmpty())
        }
        rows.map { row ->
            val contact = row.phone?.let { names[it] }
            val fromAlias = row.phone?.let { imported[it.drop(1) + "@s.whatsapp.net"] }.orEmpty()
            val profile = sequenceOf(row.name,imported[row.id].orEmpty(),fromAlias).map { it.trim().take(120) }.firstOrNull {
                it.isNotBlank() && it != row.id && it != "null" && !it.endsWith("@lid") &&
                    !it.endsWith("@s.whatsapp.net") && (row.phone == null || it.filter(Char::isDigit) != row.phone.drop(1))
            }.orEmpty()
            val book=address[row.id] ?: row.phone?.let{address[it.drop(1)+"@s.whatsapp.net"]}
            // User labels are applied by MainActivity. Never write a push name to Android Contacts.
            val name=if(row.isGroup)row.name else contact?.name ?: book?.takeIf{it.isNotBlank()}
                ?: if(row.localMatch)fromAlias.ifBlank{profile} else profile
            row.copy(name = title(row.id, name, row.phone), profile = profile, photoUri = contact?.photo,
                previewAuthor=bySender[authors[row.id]])
        }
            .sortedWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.ts }.thenBy { it.id })
    }

    // Resolve people without requiring a direct chat. Only verified number pairs
    // or explicit local matches may associate a private identity with a phone.
    suspend fun people(ids:Set<String>,prefs:ExwaPrefs):Map<String,String>{
        val wanted=ids.map(::base).filter{it.isNotBlank()}.toSet()
        if(wanted.isEmpty())return emptyMap()
        val labels=prefs.labels.first()
        val links=prefs.phoneAliases.first().toMutableMap()
        val matches=prefs.localMatches.first()
        return read{db->
            val profile=mutableMapOf<String,String>()
            val address=mutableMapOf<String,String>()
            db.fetch("number:",wanted.filter{it.endsWith("@lid")}.toSet(),links)
            val paired=wanted.associateWith{id->if(id.endsWith("@lid"))links[id]?:matches[id] else id}
            val all=wanted+paired.values.filterNotNull()
            db.fetch("contact:",all,profile)
            db.fetch("address:",all,address)
            // Fetch the conversation subject alongside the author in one history snapshot.
            val subjects=mutableMapOf<String,String>()
            for(batch in wanted.filter{it.endsWith("@g.us")}.chunked(150)){
                val slots=batch.joinToString(","){"?"}
                db.rawQuery("SELECT jid,name FROM chats WHERE jid IN ($slots)",batch.toTypedArray()).use{c->
                    while(c.moveToNext()){
                        val name=c.getString(1).orEmpty().trim()
                        if(name.isNotBlank() && name!="null" && !name.endsWith("@g.us"))
                            subjects[c.getString(0)]=name.take(120)
                    }
                }
            }
            val phones=paired.mapValues{it.value?.let(::number)}
            val device=savedNames(phones.values.filterNotNull().toSet())
            wanted.mapNotNull{id->
                val pair=paired[id]
                val local=device[phones[id]]?.name
                val value=local ?: labels[id] ?: labels[pair] ?: subjects[id] ?: address[id] ?: address[pair] ?: profile[id] ?: profile[pair]
                value?.takeIf{it.isNotBlank()}?.let{id to it}
            }.toMap()
        }
    }

    // A sender may never have had a direct chat. Read the actual author,
    // including device-qualified JIDs, rather than using the group title.
    suspend fun groupSenders(group: String, aliases: Map<String,String>,
                             matches: Map<String,String>, labels: Map<String,String>): Map<String,String> = read { db ->
        val senders = mutableSetOf<String>()
        db.rawQuery("SELECT DISTINCT sender FROM messages WHERE chat_id=? AND from_me=0 AND sender<>''",
            arrayOf(group)).use { c -> while(c.moveToNext()) senders += base(c.getString(0)) }
        val profiles = mutableMapOf<String,String>()
        val address = mutableMapOf<String,String>()
        val pairs = aliases.toMutableMap()
        db.rawQuery("SELECT k,v FROM prefs WHERE k LIKE 'contact:%' OR k LIKE 'number:%' OR k LIKE 'address:%' ORDER BY k DESC",null).use { c ->
            while(c.moveToNext()) {
                val key = c.getString(0)
                val id = base(key.substringAfter(':'))
                val v = c.getString(1).trim()
                if (key.startsWith("number:")) {
                    if (id.endsWith("@lid") && number(v)!=null) pairs[id] = base(v)
                } else if (usefulName(v)){
                    if(key.startsWith("address:"))address[id]=v.take(120)
                    else profiles[id]=v.take(120)
                }
            }
        }
        val phones = senders.associateWith { id ->
            number(id) ?: if (id.endsWith("@lid")) (pairs[id] ?: matches[id])?.let(::number) else null
        }
        val saved = savedNames(phones.values.filterNotNull().toSet())
        senders.associateWith { id ->
            val phone = phones[id]
            val linked = pairs[id] ?: matches[id]
            val profile = profiles[id] ?: profiles[linked]
            val name = saved[phone]?.name ?: labels[id] ?: labels[linked] ?: address[id] ?: address[linked]
            if(!name.isNullOrBlank())return@associateWith name
            val display = profile?.let { "~" + it.removePrefix("~") }
            when {
                phone == null -> display ?: title(id,"")
                display == null || display.filter(Char::isDigit) == phone.drop(1) -> formatted(phone)
                else -> formatted(phone) + "  " + display
            }
        }
    }

    internal suspend fun incoming(chat:String,id:String):CallWire? = read { db ->
        db.rawQuery("""SELECT body,ts FROM messages WHERE chat_id=? AND id=? AND deleted=0
            AND view_once=0 AND from_me=0 AND kind='text'""",arrayOf(chat,id)).use {c->
            if(!c.moveToFirst()) null else CallWire.message(org.json.JSONObject().put("chatId",chat)
                .put("kind","text").put("ts",c.getLong(1)).put("body",c.getString(0)))
        }
    }

    internal suspend fun cachedCalls():List<Message> = read { db ->
        val result=mutableListOf<Message>()
        db.rawQuery("""SELECT id,chat_id,from_me,ts,body,meta FROM messages
            WHERE kind='call' AND deleted=0 AND view_once=0 ORDER BY ts DESC,rowid DESC LIMIT 200""",null).use { c ->
            while(c.moveToNext()) result+=Message(c.getString(0),c.getString(1),c.getInt(2)!=0,c.getLong(3),
                c.getString(4).orEmpty(),"call",meta=c.getString(5).orEmpty())
        }
        result
    }

    internal suspend fun directLog():List<Message> = read { db ->
        val signals=mutableListOf<app.orubus.exwa.call.CallRecord>()
        db.rawQuery("""SELECT m.id,m.chat_id,m.from_me,m.ts,m.body,p.v FROM messages m
            LEFT JOIN prefs p ON p.k='number:'||m.chat_id
            WHERE m.deleted=0 AND m.view_once=0 AND m.kind='text' AND m.body LIKE ?
            ORDER BY m.ts DESC,m.rowid DESC LIMIT 450""",arrayOf(CallWire.PREFIX+"%")).use {c->
            while(c.moveToNext()) {
                val chat=c.getString(1)
                if(!CallWire.direct(chat))continue
                val signal=CallWire.decode(c.getString(4)) ?: continue
                val canonical=c.getString(5)?.takeIf{chat.endsWith("@lid") && number(it)!=null} ?:chat
                signals+=app.orubus.exwa.call.CallRecord(c.getString(0),chat,canonical,c.getInt(2)!=0,
                    c.getLong(3),signal.kind,signal.id,signal.video)
            }
        }
        app.orubus.exwa.call.callHistory(signals,System.currentTimeMillis()).take(150)
    }

    data class Anchor(val timestamp: Long, val row: Long)
    data class Page(val messages: List<Message>, val older: Anchor?)
    // A busy sender must not displace everyone else from the last 24 hours.
    suspend fun statusFeed(now:Long):List<Message>{
        val posts=mutableListOf<Message>()
        val cutoff=now-86_400_000L
        var cursor:Anchor?=null
        do {
            val chunk=page("status@broadcast",cursor)
            posts+=chunk.messages.asReversed().filter{it.ts>cutoff && it.kind=="status" && !it.viewOnce}
            cursor=chunk.older
        }while(cursor!=null && (chunk.messages.firstOrNull()?.ts ?: 0L)>cutoff)
        return posts
    }

    internal data class Revision(val body:String,val time:Long)
    internal suspend fun versions(chat:String,id:String):List<Revision> = read{db->
        db.rawQuery("""SELECT e.body,e.since_ms FROM edit_history e JOIN messages m ON m.id=e.mid AND m.chat_id=e.chat
            WHERE m.chat_id=? AND m.id=? AND m.deleted=0 AND m.view_once=0 AND m.edited=1
            ORDER BY e.seq DESC""",arrayOf(chat,id)).use{c->
            buildList{while(c.moveToNext())add(Revision(c.getString(0),c.getLong(1)))}
        }
    }

    internal suspend fun statusQuote(reply:Message,id:String,now:Long):Message? {
        if(reply.deleted || reply.viewOnce || !CallWire.direct(reply.chatId))return null
        val story=quoted("status@broadcast",id) ?:return null
        if(story.kind!="status" || story.deleted || story.viewOnce || now-story.ts !in 0 until 86400000L ||
            reply.ts-story.ts !in -60000L until 86400000L)return null
        if(reply.fromMe){
            if(story.fromMe)return null
            val author=base(story.sender)
            val destination=base(reply.chatId)
            if(!CallWire.direct(author))return null
            if(author!=destination){
                // Only the server's explicit link can join a LID and phone.
                // Never substitute a manually matched address-book contact.
                val linked=read { db ->
                    val pair=mutableMapOf<String,String>()
                    db.fetch("number:",setOf(author,destination).filter{it.endsWith("@lid")}.toSet(),pair)
                    pair[author]==destination || pair[destination]==author
                }
                if(!linked)return null
            }
        }else if(!story.fromMe)return null
        return story
    }

    internal data class StatusAnswer(val id:String,val time:Long,val preview:String)
    internal data class Interaction(val peer:String,val thread:String,val seen:Long=0,val replied:Long=0,
        val reaction:String="",val replies:List<StatusAnswer> = emptyList())
    internal suspend fun activity(posts:List<Message>,excluded:Set<String>,options:ExwaPrefs.Options,now:Long):Map<String,List<Interaction>> = read{db->
        val live=posts.filter{it.fromMe && it.chatId=="status@broadcast" && it.kind=="status" &&
            !it.deleted && !it.viewOnce && now-it.ts in 0 until 86400000L}.associateBy{it.id}
        if(live.isEmpty())return@read emptyMap()
        val events=mutableMapOf<String,MutableList<Interaction>>()
        fun add(post:String,event:Interaction){
            if(post in live && CallWire.direct(event.peer))events.getOrPut(post){mutableListOf()}.add(event)
        }
        val start=live.values.minOf{it.ts}-60000L
        db.rawQuery("SELECT post,viewer,seen FROM status_views WHERE seen>=?",arrayOf(start.toString())).use{c->
            while(c.moveToNext())add(c.getString(0),Interaction(base(c.getString(1)),c.getString(1),seen=c.getLong(2)))
        }
        db.rawQuery("""SELECT chat_id,ts,meta,id,kind,substr(body,1,300) FROM messages WHERE ts>=? AND from_me=0 AND deleted=0
            AND view_once=0 AND chat_id<>'status@broadcast' AND meta LIKE '%"quoted"%'""",
            arrayOf(start.toString())).use{c->
            while(c.moveToNext()){
                val q=runCatching{JSONObject(c.getString(2)).getJSONObject("quoted")}.getOrNull()?:continue
                val id=q.optString("stanzaId")
                if(c.getLong(1)-(live[id]?.ts?:continue) !in -60000L until 86400000L)continue
                val thread=c.getString(0)
                if(options.on("previews",thread)) {
                    add(id,Interaction(base(thread),thread,replied=c.getLong(1),replies=listOf(StatusAnswer(c.getString(3),c.getLong(1),"Reply"))))
                    continue
                }
                val answer=StatusAnswer(c.getString(3),c.getLong(1),preview(c.getString(4),c.getString(5).orEmpty(),false,false))
                add(id,Interaction(base(thread),thread,replied=answer.time,replies=listOf(answer)))
            }
        }
        // Reactions can arrive as updates to a direct thread. Re-read current
        // reactions for these posts so a stale carousel cannot mask an unlike.
        val current=mutableMapOf<String,String>()
        for(batch in live.keys.chunked(150)){
            val ids=batch.joinToString(","){"?"}
            db.rawQuery("""SELECT id,reactions,deleted,view_once FROM messages
                WHERE chat_id='status@broadcast' AND from_me=1 AND kind='status' AND id IN ($ids)""",
                batch.toTypedArray()).use{c->
                while(c.moveToNext()){
                    val id=c.getString(0)
                    if(c.getInt(2)!=0 || c.getInt(3)!=0){
                        events.remove(id)
                        current[id]=""
                    }else current[id]=c.getString(1).orEmpty()
                }
            }
        }
        for((id,post) in live)for(line in (current[id] ?:post.reactions).lineSequence()){
            val emoji=line.substringAfterLast(':',"").take(16)
            if(emoji.isNotBlank()){
                val who=base(line.substringBeforeLast(':'))
                add(id,Interaction(who,who,reaction=emoji))
            }
        }
        val links=mutableMapOf<String,String>()
        db.fetch("number:",events.values.flatten().map{it.peer}.filter{it.endsWith("@lid")}.toSet(),links)
        fun privatePeer(id:String)=id in excluded || options.concealed(id) || options.on("private",id)
        events.mapValues{(_,rows)->
            rows.groupBy{links[it.peer]?:it.peer}.mapNotNull{(id,items)->
                if(privatePeer(id) || items.any{privatePeer(it.peer)})return@mapNotNull null
                val recent=items.maxBy{it.replied}
                val hidePreview=options.on("previews",id) || items.any{options.on("previews",it.peer)}
                Interaction(id,base(recent.thread),items.map{it.seen}.filter{it>0L}.minOrNull()?:0L,recent.replied,
                    items.firstOrNull{it.reaction.isNotEmpty()}?.reaction.orEmpty(),
                    items.flatMap{it.replies}.distinctBy{it.id}.sortedByDescending{it.time}
                        .map{if(hidePreview)it.copy(preview="Reply") else it})
            }.sortedByDescending{maxOf(it.replied,it.seen)}
        }
    }

    // Select the immediate neighbour before checking its type. Filtering to
    // voice notes in SQL would silently jump past intervening conversations.
    internal suspend fun nextVoiceNote(chat:String,id:String):Message?=read{db->
        if(chat=="status@broadcast")return@read null
        db.rawQuery("""SELECT n.id,n.chat_id,n.from_me,n.ts,n.body,n.kind,n.deleted,n.view_once,
                   n.status,n.meta,n.sender,n.edited,n.reactions,n.rowid,NULL
            FROM messages a JOIN messages n ON n.chat_id=a.chat_id
            WHERE a.chat_id=? AND a.id=? AND a.kind='ptt' AND a.view_once=0 AND a.deleted=0
              AND n.ts>=a.ts AND (n.ts>a.ts OR n.rowid>a.rowid)
              AND (n.kind<>'text' OR trim(n.body,char(9,10,13,32,160))<>'' OR n.deleted<>0 OR n.view_once<>0)
            ORDER BY n.ts,n.rowid LIMIT 1""",arrayOf(chat,id)).use { c->
            if(c.moveToFirst() && c.getString(5)=="ptt" && c.getInt(6)==0 && c.getInt(7)==0)
                c.historyMessage() else null
        }
    }

    internal suspend fun quoted(chat:String,id:String):Message?=read{db->
        db.rawQuery("""SELECT id,chat_id,from_me,ts,body,kind,deleted,view_once,status,meta,sender,edited,reactions,
            (SELECT v FROM prefs WHERE k='contact:'||sender) FROM messages
            WHERE chat_id=? AND id=? AND $VISIBLE LIMIT 1""",arrayOf(chat,id)).use{c->
            if(!c.moveToFirst())return@use null
            val masked=c.getInt(6)!=0 || c.getInt(7)!=0
            Message(c.getString(0),chat,c.getInt(2)!=0,c.getLong(3),if(masked)"" else CallWire.display(c.getString(4)),
                c.getString(5),c.getInt(6)!=0,c.getInt(7)!=0,c.getString(8),if(masked)"" else c.getString(9),
                c.getString(10),c.getInt(11)!=0,c.getString(12),c.getString(13).orEmpty())
        }
    }

    // Match Store.read_visible. A historical "sent" row outside the unread
    // suffix must never win over a new arrival, even at identical timestamps.
    data class UnreadBoundary(val id: String, val count: Int) {
        val label: String get() = if (count == 1) "1 unread message" else "$count unread messages"
    }
    suspend fun unreadBoundary(chat:String):UnreadBoundary? = read { db ->
        db.rawQuery("""SELECT id FROM messages WHERE chat_id=?1 AND from_me=0 AND
            status NOT IN ('read','played') AND $VISIBLE ORDER BY ts DESC,rowid DESC LIMIT
            (SELECT max(0,coalesce((SELECT unread FROM chats WHERE jid=?1),0)))""",
            arrayOf(chat)).use { if(it.moveToLast()) UnreadBoundary(it.getString(0), it.count) else null }
    }

    // Start at an indexed bookmark instead of replaying every page between it
    // and the latest conversation. rowid is the tie breaker for equal timestamps.
    internal data class ReadingPage(val start:Anchor,val messages:List<Message>,val next:Anchor?)
    internal suspend fun readingPage(chat:String,saved:String?,unread:String?,after:Anchor?=null):ReadingPage?=read{db->
        fun find(id:String?,bookmark:Boolean):Anchor?{
            if(id.isNullOrEmpty())return null
            val live=if(bookmark)" AND deleted=0" else ""
            return db.rawQuery("SELECT ts,rowid FROM messages WHERE chat_id=? AND id=? AND $VISIBLE$live LIMIT 1",
                arrayOf(chat,id)).use {c-> if(c.moveToFirst())Anchor(c.getLong(0),c.getLong(1)) else null}
        }
        val start=after ?: find(saved,true) ?: find(unread,false) ?:return@read null
        val compare=if(after==null)">=" else ">"
        val args=arrayOf(chat,start.timestamp.toString(),start.timestamp.toString(),start.row.toString())
        val query="""SELECT id,chat_id,from_me,ts,body,kind,deleted,view_once,status,meta,sender,edited,reactions,rowid,
            (SELECT v FROM prefs WHERE k='contact:'||sender)
            FROM messages WHERE chat_id=? AND ts>=? AND (ts>? OR rowid $compare ?) AND $VISIBLE
            ORDER BY ts,rowid LIMIT ${PAGE+1}"""
        val rows=mutableListOf<Message>()
        var next:Anchor?=null
        db.rawQuery(query,args).use {c->
            while(rows.size<PAGE && c.moveToNext()){
                rows+=c.historyMessage()
                if(rows.size==PAGE && !c.isLast)next=Anchor(c.getLong(3),c.getLong(13))
            }
        }
        ReadingPage(start,rows,next)
    }

    private fun android.database.Cursor.historyMessage()=Message(getString(0),getString(1),getInt(2)!=0,getLong(3),
        CallWire.display(getString(4)),getString(5),getInt(6)!=0,getInt(7)!=0,getString(8),getString(9),
        getString(10),getInt(11)!=0,getString(12),getString(14).orEmpty())

    suspend fun page(chat: String, before: Anchor? = null): Page = read { db ->
        val condition = if (before == null) "" else "AND (ts < ? OR (ts = ? AND rowid < ?))"
        val args = if (before == null) arrayOf(chat) else arrayOf(chat, before.timestamp.toString(),before.timestamp.toString(),before.row.toString())
        val sql = """SELECT id,chat_id,from_me,ts,body,kind,deleted,view_once,status,meta,sender,edited,reactions,rowid,
            (SELECT v FROM prefs WHERE k='contact:'||sender)
            FROM messages WHERE chat_id=? AND $VISIBLE $condition ORDER BY ts DESC,rowid DESC LIMIT ${PAGE+1}"""
        val items = mutableListOf<Message>()
        var anchor: Anchor? = null
        db.rawQuery(sql,args).use { c ->
            while (c.moveToNext()) {
                if (items.size == PAGE) break
                items += c.historyMessage()
                if (items.size == PAGE && !c.isLast) anchor = Anchor(c.getLong(3),c.getLong(13))
            }
        }
        Page(items.asReversed(),anchor)
    }
    suspend fun visibleFiles(o:ExwaPrefs.Options,hidden:Set<String>):Set<File> = read { db ->
        val files=mutableSetOf<File>()
        db.rawQuery("""SELECT chat_id,meta FROM messages WHERE view_once=0 AND deleted=0
            AND kind IN ('image','video','audio','ptt','sticker') AND meta LIKE '%localPath%'""",null).use {c->
            while(c.moveToNext()){
                val chat=c.getString(0)
                if(o.concealed(chat) || o.on("private",chat) || base(chat) in hidden || chat=="status@broadcast")continue
                val path=runCatching {org.json.JSONObject(c.getString(1)).optString("localPath")}.getOrNull() ?: continue
                app.orubus.exwa.ui.screens.localMedia(context,path)?.let {files.add(it)}
            }
        }
        files
    }
    internal suspend fun incomingStickers(id:String?=null):List<Message> = read{db->
        val rows=mutableListOf<Message>()
        val filter=if(id==null)" AND meta LIKE '%localPath%' ORDER BY ts DESC LIMIT 500" else " AND id=? LIMIT 1"
        db.rawQuery("SELECT id,chat_id,ts,meta FROM messages WHERE kind='sticker' AND deleted=0 AND view_once=0 AND from_me=0"+filter,
            id?.let{arrayOf(it)}).use{c->
            while(c.moveToNext())rows+=Message(c.getString(0),c.getString(1),false,c.getLong(2),"","sticker",meta=c.getString(3))
        }
        rows
    }
    suspend fun recentStickers(o:ExwaPrefs.Options,hidden:String):List<Message> = read{db->
        val list=mutableListOf<Message>()
        db.rawQuery("SELECT k,v FROM prefs WHERE k GLOB 'pack:favorite:*' OR k GLOB 'pack:recent:*'",null).use{c->
            while(c.moveToNext()){
                val key=c.getString(0)
                val raw=c.getString(1)
                val meta=runCatching{org.json.JSONObject(raw)}.getOrNull()?:continue
                if(meta.optString("directPath").isBlank() || meta.optString("mediaKey").isBlank())continue
                list+=Message(key,"",false,meta.optLong("sent"),"","sticker",meta=raw)
            }
        }
        list.sortWith(compareByDescending<Message>{it.id.startsWith("pack:favorite:")}.thenByDescending{it.ts})
        db.rawQuery("SELECT id,chat_id,ts,meta FROM messages WHERE kind='sticker' AND deleted=0 AND view_once=0 ORDER BY ts DESC LIMIT 500",null).use{c->
            while(c.moveToNext()){
                val id=c.getString(1)
                if(!hidden.contains(id) && !o.concealed(id) && !o.on("private",id) && id!="status@broadcast")
                    list+=Message(c.getString(0),id,false,c.getLong(2),"","sticker",meta=c.getString(3))
            }
        }
        list.distinctBy{m->runCatching{org.json.JSONObject(m.meta).optString("digest")}.getOrNull()
            ?.takeIf{it.length==64}?:m.meta}
    }

    internal data class DocumentRow(val message:Message,val row:Long)
    internal data class DocumentAccess(val options:ExwaPrefs.Options,val hidden:Set<String>)
    internal suspend fun documents(chat:String?,term:String,older:DocumentRow?=null,access:DocumentAccess?=null):List<DocumentRow> = read{db->
        require(if(chat==null)access!=null else chat.isNotBlank() && chat!="status@broadcast")
        val needle=term.take(90).trim()
        val args=mutableListOf<String>()
        val where=if(chat==null)"chat_id<>'status@broadcast'" else {args+=chat;"chat_id=?"}
        val seek=if(older!=null){
            args+=older.message.ts.toString()
            args+=older.message.ts.toString()
            args+=older.row.toString()
            " AND (ts<? OR (ts=? AND rowid<?))"
        }else ""
        val result=ArrayList<DocumentRow>(40)
        db.rawQuery("""SELECT rowid,id,from_me,ts,body,meta,chat_id FROM messages
            WHERE $where AND kind='document' AND deleted=0 AND view_once=0 $seek
            ORDER BY ts DESC,rowid DESC""",args.toTypedArray()).use{cursor->
            while(result.size<40 && cursor.moveToNext()){
                val room=cursor.getString(6).orEmpty()
                if(room.isBlank() || access!=null && (base(room) in access.hidden ||
                    access.options.concealed(room) || access.options.on("private",room)))continue
                val meta=cursor.getString(5).orEmpty()
                val body=cursor.getString(4).orEmpty()
                if(needle.isNotEmpty() && !body.contains(needle,true) &&
                    runCatching{org.json.JSONObject(meta).optString("fileName").contains(needle,true)}.getOrDefault(false)==false)continue
                result.add(DocumentRow(Message(cursor.getString(1),room,cursor.getInt(2)!=0,cursor.getLong(3),body,"document",meta=meta),cursor.getLong(0)))
            }
        }
        result
    }

    suspend fun library(chat:String,mode:String,o:ExwaPrefs.Options):List<Message> = read { db ->
        val filter=if(mode=="Media") "AND kind IN ('image','video','sticker','document','ptt','audio')" else ""
        val result=mutableListOf<Message>()
        db.rawQuery("""SELECT id,from_me,ts,body,kind,meta FROM messages
            WHERE chat_id=? AND deleted=0 AND view_once=0 $filter ORDER BY ts DESC,rowid DESC""",arrayOf(chat)).use { c ->
            while(c.moveToNext() && result.size<250) {
                val id=c.getString(0)
                if(mode=="Pinned" && !o.on("pin:"+id,chat)) continue
                if(mode=="Collections" && o.get("book:"+id,chat).isBlank()) continue
                result.add(Message(id,chat,c.getInt(1)!=0,c.getLong(2),CallWire.display(c.getString(3)),c.getString(4),meta=c.getString(5)))
            }
        }
        result
    }
    suspend fun votes(chat:String,id:String,count:Int):IntArray=read {db->
        require(chat.endsWith("@g.us") && id.isNotBlank() && count in 2..10)
        val seen=hashSetOf<String>()
        val totals=IntArray(count)
        val aliases=hashMapOf<String,String>()
        db.rawQuery("SELECT k,v FROM prefs WHERE k LIKE 'number:%@lid'",null).use { c->
            while(c.moveToNext()) {
                val pn=c.getString(1)
                if(number(pn)!=null)aliases[c.getString(0).removePrefix("number:")]=base(pn)
            }
        }
        db.rawQuery("""SELECT from_me,sender,trim(body),meta FROM messages WHERE chat_id=?
            AND deleted=0 AND view_once=0 AND kind='text' AND length(trim(body)) BETWEEN 1 AND 2
            AND meta LIKE '%quoted%' ORDER BY ts DESC,rowid DESC""",arrayOf(chat)).use{c->
            while(c.moveToNext()) {
                val value=c.getString(2)
                val choice=value.toIntOrNull() ?: continue
                if(choice !in 1..count || choice.toString()!=value)continue
                val quote=runCatching {org.json.JSONObject(c.getString(3)).optJSONObject("quoted")?.optString("stanzaId")}.getOrNull()
                if(quote!=id)continue
                val who=if(c.getInt(0)==1)"self" else base(c.getString(1).orEmpty())
                if(who.isNotEmpty() && seen.add(aliases[who]?:who))totals[choice-1]++
            }
        }
        totals
    }

    data class Totals(val chats: Long,val messages: Long,val empty: Long,val archived: Long)
    suspend fun totals(): Totals = read { db ->
        db.rawQuery("""SELECT count(*),
            (SELECT count(*) FROM messages WHERE chat_id<>'status@broadcast' AND $VISIBLE),
            coalesce(sum(CASE WHEN NOT EXISTS(SELECT 1 FROM messages WHERE chat_id=c.jid AND $VISIBLE) THEN 1 ELSE 0 END),0),
            coalesce(sum(archived),0) FROM chats c WHERE c.jid<>'status@broadcast'""",null).use {
            check(it.moveToFirst())
            Totals(it.getLong(0),it.getLong(1),it.getLong(2),it.getLong(3))
        }
    }
}
