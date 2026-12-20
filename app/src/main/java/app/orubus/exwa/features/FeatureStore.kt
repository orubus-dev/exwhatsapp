package app.orubus.exwa.features

import app.orubus.exwa.Accounts

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * On-device store for the 0.2.0 feature matrix — reminders, notes, labels,
 * workflows, automation logs, privacy profiles. Android Keystore-backed
 * encryption (EncryptedSharedPreferences) = local encryption at rest: the
 * keys live in the hardware keystore, values never touch disk raw.
 */
class FeatureStore(context: Context) {

    private val prefs by lazy {
        val master = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context, Accounts.scoped("exwa_features"),
            master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // Move, rather than copy, the active thread on each switch. Keep the
    // old guestHistory key readable and commit both sides in a single edit.
    internal data class Archive(val id:String,val title:String)
    private fun archiveKey(owner:String)="guestThreads-"+owner
    private fun archive(owner:String):JSONObject {
        require(owner.isNotBlank())
        return JSONObject(prefs.getString(archiveKey(owner),"{}")?:"{}")
    }
    internal fun archivedThreads(owner:String):List<Archive>{
        val store=archive(owner)
        return store.keys().asSequence().map{key->
            val entry=store.getJSONObject(key)
            val title=entry.getJSONArray("turns").optJSONObject(0)?.optString("body").orEmpty()
                .replace('\n',' ').trim().take(70).ifBlank{"Conversation"}
            entry.optLong("saved") to Archive(key,title)
        }.sortedByDescending{it.first}.map{it.second}.toList()
    }
    internal fun switchThread(owner:String,id:String?):List<Pair<Boolean,String>> {
        val store=archive(owner)
        val next=id?.let{store.getJSONObject(it).also{entry->require(entry.getString("owner")==owner)}}
        if(id!=null)store.remove(id)
        val current=JSONObject(prefs.getString("guestHistory","{}")?:"{}")
        if(current.optString("owner")==owner && (current.optJSONArray("turns")?.length()?:0)>0){
            check(store.length()<12){"Archive full"}
            store.put(java.util.UUID.randomUUID().toString(),current.put("saved",System.currentTimeMillis()))
        }
        val edit=prefs.edit().putString(archiveKey(owner),store.toString())
        if(next==null)edit.remove("guestHistory") else edit.putString("guestHistory",next.toString())
        check(edit.commit())
        return guestHistory(owner)
    }
    internal fun deleteThread(owner:String,id:String){
        val store=archive(owner)
        require(store.remove(id)!=null)
        check(prefs.edit().putString(archiveKey(owner),store.toString()).commit())
    }
    internal fun clearCurrentThread(){check(prefs.edit().remove("guestHistory").commit())}

    internal fun guestHistory(owner:String):List<Pair<Boolean,String>> =
        loadOrubusTurns(owner).map{it.mine to it.text}
    internal fun loadOrubusTurns(owner:String):List<app.orubus.exwa.ui.screens.Turn>{
        if(owner.isBlank())return emptyList()
        val data=JSONObject(prefs.getString("guestHistory","{}")?:"{}")
        if(data.optString("owner")!=owner)return emptyList()
        val turns=data.getJSONArray("turns")
        return List(turns.length().coerceAtMost(60)){index->
            val entry=turns.getJSONObject(index)
            app.orubus.exwa.ui.screens.Turn(entry.getBoolean("mine"),entry.getString("body"),created=entry.optLong("created"))
        }
    }
    internal fun saveGuestHistory(owner:String,turns:List<Pair<Boolean,String>>,times:List<Long> = emptyList()){
        require(owner.isNotBlank())
        val array=JSONArray()
        val stamps=times.takeLast(60)
        turns.takeLast(60).forEachIndexed{i,(mine,value)->array.put(JSONObject().put("mine",mine)
            .put("body",value.take(16000)).put("created",stamps.getOrNull(i) ?: 0L))}
        val data=JSONObject().put("owner",owner).put("turns",array)
        check(prefs.edit().putString("guestHistory",data.toString()).commit())
    }
    internal fun assistantSettings(owner:String):List<String>{
        val data=JSONObject(prefs.getString("assistantSettings","{}")?:"{}")
        if(owner.isBlank() || data.optString("owner")!=owner)return List(4){""}
        val entries=data.optJSONArray("entries")
        return List(4){entries?.optString(it).orEmpty()}
    }
    internal fun configureAssistant(owner:String,entries:List<String>){
        require(owner.isNotBlank() && entries.size==4 && entries.all{it.length<=1200})
        if(entries.all{it.isBlank()})forgetAssistant()
        else check(prefs.edit().putString("assistantSettings",JSONObject().put("owner",owner)
            .put("entries",JSONArray(entries)).toString()).commit())
    }
    internal fun forgetAssistant(){check(prefs.edit().remove("assistantSettings").commit())}

    internal fun forgetGuestHistory(){
        val edit=prefs.edit().remove("guestHistory")
        prefs.all.keys.filter{it.startsWith("guestThreads-")}.forEach{edit.remove(it)}
        check(edit.commit())
    }

    // ---------------- reminders ----------------
    data class Reminder(val id: String, val chatId: String, val text: String, val atMs: Long, val done: Boolean)

    fun reminders(): List<Reminder> = parseList("reminders") {
        Reminder(
            it.optString("id"), it.optString("chatId"), it.optString("text"),
            it.optLong("at"), it.optBoolean("done")
        )
    }

    fun addReminder(chatId: String, text: String, atMs: Long) {
        val list = reminders().toMutableList()
        list.add(Reminder("R-${System.currentTimeMillis()}", chatId, text, atMs, false))
        saveList("reminders", list) {
            JSONObject().put("id", it.id).put("chatId", it.chatId)
                .put("text", it.text).put("at", it.atMs).put("done", it.done)
        }
    }

    fun completeReminder(id: String) {
        saveList("reminders", reminders().map { if (it.id == id) it.copy(done = true) else it }) {
            JSONObject().put("id", it.id).put("chatId", it.chatId)
                .put("text", it.text).put("at", it.atMs).put("done", it.done)
        }
    }

    // ---------------- conversation notes ----------------
    fun note(chatId: String): String = prefs.getString("note:$chatId", "") ?: ""

    fun setNote(chatId: String, text: String) {
        prefs.edit().putString("note:$chatId", text).apply()
    }

    fun allNotes(): List<Pair<String, String>> =
        prefs.all.entries.filter { it.key.startsWith("note:") }
            .map { it.key.removePrefix("note:") to (it.value as? String ?: "") }

    // ---------------- contact labels ----------------
    data class Label(val id: String, val name: String, val color: Int, val chats: List<String>)

    fun labels(): List<Label> = parseList("labels") {
        val chats = mutableListOf<String>()
        val arr = it.optJSONArray("chats") ?: JSONArray()
        for (i in 0 until arr.length()) chats.add(arr.optString(i))
        Label(it.optString("id"), it.optString("name"), it.optInt("color"), chats)
    }

    fun saveLabels(labels: List<Label>) {
        saveList("labels", labels) {
            val arr = JSONArray()
            it.chats.forEach { c -> arr.put(c) }
            JSONObject().put("id", it.id).put("name", it.name)
                .put("color", it.color).put("chats", arr)
        }
    }

    internal fun jobs(owner: String): List<LocalJob> {
        val data = JSONObject(prefs.getString("timedJobs", "{}") ?: "{}")
        if (data.optString("owner") != owner) return emptyList()
        val arr = data.getJSONArray("jobs")
        return List(arr.length()) { LocalJob.decode(arr.getJSONObject(it)) }
    }

    internal fun saveJobs(owner: String, jobs: List<LocalJob>) {
        require(owner.isNotBlank() && jobs.size <= 24)
        val arr = JSONArray()
        jobs.forEach { arr.put(it.encode()) }
        val data = JSONObject().put("owner", owner).put("jobs", arr)
        check(prefs.edit().putString("timedJobs", data.toString()).commit())
    }

    // ---------------- automation ----------------
    data class Workflow(
        val id: String,
        val name: String,
        val trigger: String,   // message | keyword | contact | schedule
        val condition: String, // keyword / contact jid / clock window
        val action: String,    // notify | log | autoReply
        val actionArg: String,
        val enabled: Boolean
    )

    data class RunLog(val id: String, val workflow: String, val atMs: Long, val ok: Boolean, val detail: String)

    fun workflows(): List<Workflow> = parseList("workflows") {
        Workflow(
            it.optString("id"), it.optString("name"), it.optString("trigger"),
            it.optString("condition"), it.optString("action"), it.optString("arg"),
            it.optBoolean("enabled")
        )
    }

    fun saveWorkflows(list: List<Workflow>) {
        saveList("workflows", list) {
            JSONObject().put("id", it.id).put("name", it.name).put("trigger", it.trigger)
                .put("condition", it.condition).put("action", it.action)
                .put("arg", it.actionArg).put("enabled", it.enabled)
        }
    }

    fun logs(): List<RunLog> = parseList("runlogs") {
        RunLog(it.optString("id"), it.optString("wf"), it.optLong("at"), it.optBoolean("ok"), it.optString("detail"))
    }

    fun logRun(workflow: String, ok: Boolean, detail: String) {
        val list = logs().toMutableList()
        list.add(0, RunLog("L-${System.currentTimeMillis()}", workflow, System.currentTimeMillis(), ok, detail))
        saveList("runlogs", list.take(200)) {
            JSONObject().put("id", it.id).put("wf", it.workflow).put("at", it.atMs)
                .put("ok", it.ok).put("detail", it.detail)
        }
    }

    /** Evaluate the workflows against an incoming message; returns actions. */
    fun evaluate(workflows: List<Workflow>, chatId: String, body: String): List<Pair<Workflow, Boolean>> {
        val nowMin = (System.currentTimeMillis() / 60000L % 1440L).toInt()
        return workflows.filter { it.enabled }.map { wf ->
            val hit = when (wf.trigger) {
                "keyword" -> body.contains(wf.condition, ignoreCase = true)
                "contact" -> chatId.contains(wf.condition, ignoreCase = true)
                "schedule" -> {
                    val parts = wf.condition.split("-")
                    val from = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
                    val to = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 1440
                    if (from <= to) nowMin in from until to else nowMin >= from || nowMin < to
                }
                "message" -> true
                else -> false
            }
            wf to hit
        }.filter { it.second }
    }

    // ---------------- scheduled privacy profiles ----------------
    data class PrivacyProfile(val id: String, val name: String, val fromMin: Int, val toMin: Int,
                              val hideRead: Boolean, val ghostLastSeen: Boolean, val dnd: Boolean)

    fun profiles(): List<PrivacyProfile> = parseList("profiles") {
        PrivacyProfile(it.optString("id"), it.optString("name"), it.optInt("from"), it.optInt("to"),
            it.optBoolean("hideRead"), it.optBoolean("ghost"), it.optBoolean("dnd"))
    }

    fun saveProfiles(list: List<PrivacyProfile>) {
        saveList("profiles", list) {
            JSONObject().put("id", it.id).put("name", it.name).put("from", it.fromMin)
                .put("to", it.toMin).put("hideRead", it.hideRead)
                .put("ghost", it.ghostLastSeen).put("dnd", it.dnd)
        }
    }

    /** Is any profile active right now? Returns it or null. */
    fun activeProfile(nowMin: Int): PrivacyProfile? =
        profiles().firstOrNull { p ->
            if (p.fromMin <= p.toMin) nowMin in p.fromMin until p.toMin
            else nowMin >= p.fromMin || nowMin < p.toMin
        }

    // ---------------- per-contact privacy / call blocking ----------------
    fun contactPrivacyJson(): JSONObject = runCatching {
        JSONObject(prefs.getString("contact_privacy", "{}") ?: "{}")
    }.getOrDefault(JSONObject())

    fun setContactPrivacy(jid: String, block: JSONObject?) {
        val all = contactPrivacyJson()
        if (block == null) all.remove(jid) else all.put(jid, block)
        prefs.edit().putString("contact_privacy", all.toString()).apply()
    }

    fun blockedNumbers(): List<String> {
        val arr = runCatching { JSONArray(prefs.getString("blocked_calls", "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }
    }

    fun setBlockedNumbers(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString("blocked_calls", arr.toString()).apply()
    }

    // ---------------- media collections ----------------
    fun collections(): List<String> {
        val arr = runCatching { JSONArray(prefs.getString("collections", "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }
    }

    fun addCollection(name: String) {
        val all = collections().toMutableList()
        if (name.isNotBlank() && !all.contains(name)) {
            all.add(name)
            val arr = JSONArray()
            all.forEach { arr.put(it) }
            prefs.edit().putString("collections", arr.toString()).apply()
        }
    }

    // ---------------- privacy dashboard counters ----------------
    fun dashboardJson(): JSONObject {
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("remindersPending", reminders().count { !it.done })
            .put("remindersDone", reminders().count { it.done })
            .put("workflows", workflows().count { it.enabled })
            .put("runsToday", logs().count { it.atMs > now - 24 * 3600_000L })
            .put("profiles", profiles().size)
            .put("blockedNumbers", blockedNumbers().size)
            .put("notes", allNotes().size)
            .put("labels", labels().size)
    }

    /** Vault secret hashing — SHA-256 with a per-install salt. */
    fun hashSecret(secret: String): String {
        val salt = prefs.getString("vault_salt", null) ?: run {
            val s = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val enc = Base64.encodeToString(s, Base64.NO_WRAP)
            prefs.edit().putString("vault_salt", enc).apply()
            enc
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt.toByteArray())
        md.update(secret.toByteArray())
        return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
    }

    // ---------------- media scanning helpers ----------------
    fun mediaRoots(ctx: Context): List<java.io.File> {
        val root = java.io.File(Accounts.files(ctx), "media")
        return listOf("images", "videos", "audios", "documents", "stickers")
            .map { java.io.File(root, it) }.filter { it.exists() && it.isDirectory }
    }

    fun allMedia(ctx: Context): List<java.io.File> {
        val out = mutableListOf<java.io.File>()
        mediaRoots(ctx).forEach { dir ->
            dir.listFiles()?.let { out.addAll(it.filter { f -> f.isFile }) }
        }
        return out.sortedByDescending { it.lastModified() }
    }

    fun humanSize(bytes: Long): String = when {
        bytes >= 1 shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
        bytes >= 1 shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        bytes >= 1 shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
        else -> "$bytes B"
    }

    /** SHA-1 based duplicate detection (same content = same hash). */
    fun duplicates(ctx: Context): Map<String, List<java.io.File>> {
        val byHash = HashMap<String, MutableList<java.io.File>>()
        allMedia(ctx).forEach { f ->
            runCatching {
                val md = MessageDigest.getInstance("SHA-1")
                f.inputStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                byHash.getOrPut(Base64.encodeToString(md.digest(), Base64.NO_WRAP)) { mutableListOf() }.add(f)
            }.onFailure { Log.w("FeatureStore", "hash failed ${f.name}") }
        }
        return byHash.filterValues { it.size > 1 }
    }

    private inline fun <T> parseList(key: String, map: (JSONObject) -> T): List<T> {
        return runCatching {
            val arr = JSONArray(prefs.getString(key, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(map) }
        }.getOrDefault(emptyList())
    }

    private inline fun <T> saveList(key: String, list: List<T>, to: (T) -> JSONObject) {
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(to(it)) }
            prefs.edit().putString(key, arr.toString()).apply()
        }
    }

    companion object {
        fun fmtTime(ms: Long): String =
            SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(java.util.Date(ms))

        fun fmtClock(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)
    }
}
