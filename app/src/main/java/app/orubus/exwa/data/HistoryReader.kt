package app.orubus.exwa.data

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
class HistoryReader(private val context: Context, private val file: File = context.filesDir.resolve("exwa.db")) {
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

    @Synchronized
    private fun savedNames(numbers: Set<String>): Map<String,Saved> {
        if (numbers.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyMap()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < validUntil && previousQuery == numbers) return previousResult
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
        validUntil = now + 30000
        return result
    }

    data class Contact(val jid: String, val name: String, val number: String)

    suspend fun contacts(): List<Contact> = read { db ->
        val contacts = mutableListOf<Contact>()
        db.rawQuery("SELECT substr(k,9),v FROM prefs WHERE k LIKE 'contact:%@s.whatsapp.net' AND trim(v)<>''",null).use {
            while (it.moveToNext()) {
                val jid = it.getString(0)
                val phone = number(jid) ?: continue
                contacts += Contact(jid, it.getString(1).trim().take(120),phone)
            }
        }
        contacts.distinctBy { it.number }.sortedBy { it.name.lowercase() }
    }

    private fun dbHasMappings(db: SQLiteDatabase) =
        db.rawQuery("SELECT 1 FROM prefs WHERE k LIKE 'number:%' LIMIT 1",null).use { it.moveToFirst() }

    suspend fun chats(aliases: Map<String,String> = emptyMap(),
                      matches: Map<String,String> = emptyMap()): List<Chat> = read { db ->
        val sql = """
            SELECT c.jid, coalesce(nullif(trim(c.name),''), n.v, ''), c.ts,
                   c.unread,c.muted,c.pinned,c.archived,c.favorite,
                   m.ts,substr(m.body,1,180),m.kind,m.deleted,m.view_once, a.v
            FROM chats c LEFT JOIN prefs n ON n.k='contact:'||c.jid
            LEFT JOIN prefs a ON a.k='number:'||c.jid
            LEFT JOIN messages m ON m.rowid=(
                SELECT rowid FROM messages WHERE chat_id=c.jid AND $VISIBLE
                ORDER BY ts DESC,rowid DESC LIMIT 1)
            WHERE c.jid<>'status@broadcast'
        """.trimIndent()
        val rows = mutableListOf<Chat>()
        val imported = mutableMapOf<String,String>()
        if (aliases.isNotEmpty() || matches.isNotEmpty() || dbHasMappings(db)) {
            db.rawQuery("SELECT substr(k,9),v FROM prefs WHERE k LIKE 'contact:%' AND trim(v)<>''",null).use {
                while (it.moveToNext()) imported[it.getString(0)] = it.getString(1)
            }
        }
        db.rawQuery(sql,null).use { c ->
            while (c.moveToNext()) {
                val jid = c.getString(0)
                val hasContent = !c.isNull(8)
                val text = if (hasContent) preview(c.getString(10), c.getString(9).orEmpty(), c.getInt(11)!=0, c.getInt(12)!=0)
                    else "No messages in this transfer"
                val known = number(jid) ?: if (jid.endsWith("@lid"))
                    c.getString(13)?.let(::number) ?: aliases[jid]?.let(::number) else null
                val local = if (known == null && jid.endsWith("@lid")) matches[jid]?.let(::number) else null
                rows += Chat(jid, c.getString(1), text, if (hasContent) c.getLong(8) else c.getLong(2),
                    c.getInt(3), c.getInt(4)!=0,c.getInt(5)!=0,c.getInt(6)!=0,c.getInt(7)!=0,
                    jid.endsWith("@g.us"),hasContent, known ?: local, localMatch = local != null)
            }
        }
        val names = savedNames(rows.mapNotNull { it.phone }.toSet())
        rows.map { row ->
            val contact = row.phone?.let { names[it] }
            val fromAlias = row.phone?.let { imported[it.drop(1) + "@s.whatsapp.net"] }.orEmpty()
            val profile = sequenceOf(row.name,fromAlias).map { it.trim().take(120) }.firstOrNull {
                it.isNotBlank() && it != row.id && it != "null" && !it.endsWith("@lid") &&
                    !it.endsWith("@s.whatsapp.net") && (row.phone == null || it.filter(Char::isDigit) != row.phone.drop(1))
            }.orEmpty()
            // A push name is self-reported. Unsaved people are identified by the
            // shared number. Only a saved contact or user label takes priority.
            val name = contact?.name ?: when {
                row.localMatch -> fromAlias
                row.phone != null -> ""
                else -> profile
            }
            row.copy(name = title(row.id, name, row.phone), profile = profile, photoUri = contact?.photo)
        }
            .sortedWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.ts }.thenBy { it.id })
    }

    // A sender may never have had a direct chat. Read the actual author,
    // including device-qualified JIDs, rather than using the group title.
    suspend fun groupSenders(group: String, aliases: Map<String,String>,
                             matches: Map<String,String>, labels: Map<String,String>): Map<String,String> = read { db ->
        val senders = mutableSetOf<String>()
        db.rawQuery("SELECT DISTINCT sender FROM messages WHERE chat_id=? AND from_me=0 AND sender<>''",
            arrayOf(group)).use { c -> while(c.moveToNext()) senders += base(c.getString(0)) }
        val profiles = mutableMapOf<String,String>()
        val pairs = aliases.toMutableMap()
        db.rawQuery("SELECT k,v FROM prefs WHERE k LIKE 'contact:%' OR k LIKE 'number:%'",null).use { c ->
            while(c.moveToNext()) {
                val key = c.getString(0)
                val id = base(key.substringAfter(':'))
                val v = c.getString(1).trim()
                if (key.startsWith("number:")) {
                    if (id.endsWith("@lid") && number(v)!=null) pairs[id] = base(v)
                } else if (v.isNotBlank() && v != "null" && !v.endsWith("@lid") &&
                    !v.endsWith("@s.whatsapp.net")) profiles[id] = v.take(120)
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
            val name = labels[id] ?: labels[linked] ?: saved[phone]?.name
            val display = name ?: profile?.let { "~" + it.removePrefix("~") }
            when {
                phone == null -> display ?: title(id,"")
                display == null || display.filter(Char::isDigit) == phone.drop(1) -> formatted(phone)
                else -> formatted(phone) + "  " + display
            }
        }
    }

    data class Anchor(val timestamp: Long, val row: Long)
    data class Page(val messages: List<Message>, val older: Anchor?)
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
                items += Message(c.getString(0),c.getString(1),c.getInt(2)!=0,c.getLong(3),c.getString(4),
                    c.getString(5),c.getInt(6)!=0,c.getInt(7)!=0,c.getString(8),c.getString(9),
                    c.getString(10),c.getInt(11)!=0,c.getString(12),c.getString(14).orEmpty())
                if (items.size == PAGE && !c.isLast) anchor = Anchor(c.getLong(3),c.getLong(13))
            }
        }
        Page(items.asReversed(),anchor)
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
