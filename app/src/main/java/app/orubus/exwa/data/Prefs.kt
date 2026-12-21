package app.orubus.exwa.data

import kotlinx.coroutines.flow.first
import app.orubus.exwa.Accounts
import app.orubus.exwa.features.WorkflowLedger
import app.orubus.exwa.features.WorkflowVault
import kotlinx.coroutines.flow.flowOn

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.core.DataStore
import androidx.datastore.core.MultiProcessDataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.PreferencesSerializer
import okio.buffer
import okio.source
import okio.sink
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import app.orubus.exwa.engine.CrashNet

// A corrupt prefs file (force-stopped mid-write) used to THROW on every read
// and crash-loop the app on every launch — the "cleared storage, app keeps
// closing" bug. Now: corrupt file is replaced with clean defaults.
// The UI and notification service are separate processes. Keep the existing
// preferences protobuf and filename, with a shared cross-process coordinator.
private object PrefsCodec : Serializer<Preferences> {
    override val defaultValue = emptyPreferences()
    override suspend fun readFrom(input: java.io.InputStream): Preferences =
        PreferencesSerializer.readFrom(input.source().buffer())
    override suspend fun writeTo(t: Preferences, output: java.io.OutputStream) {
        val sink = output.sink().buffer()
        PreferencesSerializer.writeTo(t, sink)
        sink.flush()
    }
}

// Exactly one coordinator per account file in each process. Only the narrow
// reply-access methods below can address a profile other than the active one.
private val instances = java.util.concurrent.ConcurrentHashMap<Int,DataStore<Preferences>>()
private fun Context.storeFor(slot:Int):DataStore<Preferences> {
    require(slot in Accounts.range)
    val app=applicationContext
    return instances.computeIfAbsent(slot) {
        MultiProcessDataStoreFactory.create(
            serializer = PrefsCodec,
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { Accounts.root(app.filesDir,slot).resolve("datastore/exwa_prefs.preferences_pb") }
        )
    }
}
private val Context.dataStore:DataStore<Preferences> get()=storeFor(Accounts.slot)

/**
 * Local, on-device preferences. Nothing here leaves the phone.
 */
class ExwaPrefs(private val context: Context) {

    private object K {
        val options = stringPreferencesKey("moon_options_1")
        val accessName = stringPreferencesKey("ai_access_name")
        val accessPhoto = stringPreferencesKey("ai_access_photo")
        val aiReplies = booleanPreferencesKey("authorize_ai_replies")
        val aiAudit = stringPreferencesKey("ai_reply_events")
        val aiReviewOnly=booleanPreferencesKey("ai_review_only")
        val aiGrant=stringPreferencesKey("ai_grant_id")
        val aiEnabled = booleanPreferencesKey("ai_enabled")
        val wallpaper = stringPreferencesKey("wallpaper")
        val localMatches = stringPreferencesKey("local_matches")
        val labels = stringPreferencesKey("chat_labels")
        val phoneAliases = stringPreferencesKey("phone_aliases")
        val syncSummary = stringPreferencesKey("sync_summary")
        val linked = booleanPreferencesKey("linked")
        val phone = stringPreferencesKey("phone")
        val accent = stringPreferencesKey("accent")
        val darkMode = stringPreferencesKey("dark_mode") // system | dark | light
        val uiMode = stringPreferencesKey("ui_mode")    // glass | material
        val wizardDone = booleanPreferencesKey("wizard_done")
        val countryIso = stringPreferencesKey("country_iso")
        val pairPhone = stringPreferencesKey("pair_phone")      // full number being paired
        val pairNational = stringPreferencesKey("pair_national") // mid-typing snapshot
        val pairCode = stringPreferencesKey("pair_code")        // last linking code shown
        val pairCodeAt = longPreferencesKey("pair_code_at")     // epoch millis it was issued
        val pairRelaySid = stringPreferencesKey("pair_relay_sid")   // relay channel id (server-held linking)
        val pairRelayPin = stringPreferencesKey("pair_relay_pin")   // handoff pin for the relay session
        val uiTab = intPreferencesKey("ui_tab")                 // last tab the user was on
        val draftStatus = stringPreferencesKey("draft_status")  // status composer snapshot
        val antiDelete = booleanPreferencesKey("anti_delete")
        val viewOnce = booleanPreferencesKey("view_once")
        val hideReceipts = booleanPreferencesKey("hide_receipts")
        val ghostLastSeen = booleanPreferencesKey("ghost_last_seen")
        val statusBypass = booleanPreferencesKey("status_bypass")
        val stickerSound = booleanPreferencesKey("sticker_sound")
        val celebrated = booleanPreferencesKey("link_celebrated")
        val chatLocal = stringPreferencesKey("chat_local") // JSON map of per-chat local flags

        // ---- 0.2.0 feature matrix ------------------------------------
        val appLock = booleanPreferencesKey("app_lock")
        val statusAlerts = booleanPreferencesKey("status_alerts")
        val statusPreloadOwner = stringPreferencesKey("status_preload_owner")
        val statusPreloadMobile = booleanPreferencesKey("status_preload_mobile")
        val hiddenPreviews = booleanPreferencesKey("hidden_previews")
        val screenshotProtection = booleanPreferencesKey("screenshot_protection")
        val dndEnabled = booleanPreferencesKey("dnd_enabled")
        val dndFrom = intPreferencesKey("dnd_from")   // minutes of day
        val dndTo = intPreferencesKey("dnd_to")       // minutes of day
        val vaultEnabled = booleanPreferencesKey("vault_enabled")
        val vaultSecret = stringPreferencesKey("vault_secret") // keystore-encrypted PIN/pattern
        val vaultMethod = stringPreferencesKey("vault_method") // pin | pattern
        val vaultChats = stringPreferencesKey("vault_chats")   // JSON array of hidden chat ids
        val privacyProfiles = stringPreferencesKey("privacy_profiles") // JSON
        val contactPrivacy = stringPreferencesKey("contact_privacy")   // JSON per-contact overrides
        val blockedCalls = stringPreferencesKey("blocked_calls")       // JSON blocked numbers
        val unknownCallFilter = booleanPreferencesKey("unknown_call_filter")
        val incognitoStatus = booleanPreferencesKey("incognito_status")
        val focusUntil = longPreferencesKey("focus_until") // epoch millis
        val quietJson = stringPreferencesKey("quiet_periods") // JSON
    }

    private fun draftKey(chatId: String) = stringPreferencesKey("draft_v2_"+chatId)
    private fun legacyDraft(chatId:String)=stringPreferencesKey("draft_chat_"+chatId.hashCode())

    // ------------------------------------------------------------------
    //  the defusal layer — prefs can NEVER take the app down
    //
    //  ReplaceFileCorruptionHandler only covers CorruptionException. A raw
    //  IOException (disk full, EIO, a storage stack gone sick after a
    //  storage wipe) used to propagate straight into composition, where
    //  every collectAsStateWithLifecycle in MainActivity crashes the app —
    //  on EVERY install, on EVERY version, until the phone healed. This is
    //  the all-versions-broken loop. Reads now degrade to defaults and log
    //  the reason; writes are swallowed and logged. The app outlives the
    //  storage, always.
    // ------------------------------------------------------------------
    private val safeData: Flow<Preferences> = context.dataStore.data
        .catch { e ->
            CrashNet.log("prefs.read: ${e.javaClass.simpleName}: ${e.message ?: "-"}")
            emit(emptyPreferences())
        }

    private suspend fun edit(mutate: (MutablePreferences) -> Unit) {
        runCatching { context.dataStore.edit(mutate) }
            .onFailure { e ->
                CrashNet.log("prefs.write: ${e.javaClass.simpleName}: ${e.message ?: "-"}")
            }
    }

    private fun owner(data:Preferences):String?{
        if(data[K.linked]!=true)return null
        val number=data[K.phone].orEmpty().filter(Char::isDigit)
        return if(number.length in 1..20)Accounts.hash(number) else null
    }
    internal val automationOwner=safeData.map(::owner).distinctUntilChanged()
    private val vault by lazy{WorkflowVault(context.applicationContext)}
    private fun ledgerKey(owner:String)=stringPreferencesKey("automation_v1_"+owner)
    internal val automation=safeData.map{v->owner(v)?.let{it to v[ledgerKey(it)]}}
        .distinctUntilChanged().map{pair->pair?.let{vault.read(it.first,it.second)}}
        .flowOn(kotlinx.coroutines.Dispatchers.IO).catch{emit(null)}
    internal suspend fun updateAutomation(expected:String,category:Pair<String,String>?=null,change:(WorkflowLedger)->WorkflowLedger){
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            context.dataStore.edit{data->
                check(owner(data)==expected)
                val key=ledgerKey(expected)
                val old=vault.read(expected,data[key])
                val next=change(old)
                check(next.owner==expected)
                if(category!=null){
                    val (chat,label)=category
                    val options=Options(data[K.options]?:"{}")
                    check(!options.quiet(chat) && !options.on("previews",chat) && !options.silenced(chat))
                    check(data[K.appLock]!=true && data[K.hiddenPreviews]!=true)
                    if(options.get("matchedCategory",chat)!=label){
                        val json=org.json.JSONObject(data[K.options]?:"{}")
                        if(label.isBlank())json.remove("$chat|matchedCategory") else json.put("$chat|matchedCategory",label)
                        data[K.options]=json.toString()
                    }
                }
                if(next!=old)data[key]=vault.write(next)
            }
        }
    }

    // Read one consistent account + expiry snapshot for a send.
    internal suspend fun sendSettings(chat:String):Pair<String,Int?> {
        val data=safeData.first()
        check(data[K.linked]==true)
        val phone=data[K.phone].orEmpty().substringBefore('@').substringBefore(':').filter(Char::isDigit)
        return phone to Options(data[K.options]?:"{}").get("expiration",chat).toIntOrNull()
    }

    val linked: Flow<Boolean> = safeData.map { it[K.linked] ?: false }
    val phone: Flow<String> = safeData.map { it[K.phone] ?: "" }
    val accent: Flow<String> = safeData.map { it[K.accent] ?: "whatsapp" }
    val darkMode: Flow<String> = safeData.map { it[K.darkMode] ?: "dark" }
    val uiMode: Flow<String> = safeData.map { it[K.uiMode] ?: "glass" }
    val wizardDone: Flow<Boolean> = safeData.map { it[K.wizardDone] ?: (Accounts.slot>1) }
    val countryIso: Flow<String> = safeData.map { it[K.countryIso] ?: "NG" }
    val pairPhone: Flow<String> = safeData.map { it[K.pairPhone] ?: "" }
    val pairNational: Flow<String> = safeData.map { it[K.pairNational] ?: "" }
    val pairCode: Flow<String> = safeData.map { it[K.pairCode] ?: "" }
    val pairCodeAt: Flow<Long> = safeData.map { it[K.pairCodeAt] ?: 0L }
    val pairRelaySid: Flow<String> = safeData.map { it[K.pairRelaySid] ?: "" }
    val pairRelayPin: Flow<String> = safeData.map { it[K.pairRelayPin] ?: "" }
    val uiTab: Flow<Int> = safeData.map { it[K.uiTab] ?: 0 }
    val draftStatus: Flow<String> = safeData.map { it[K.draftStatus] ?: "" }

    class Options(raw: String="{}") {
        private val data = org.json.JSONObject(raw)
        fun get(key:String, chat:String="") = data.optString("$chat|$key",
            if(key=="interface" && chat.isEmpty() && !data.has("|rightControls")) "ios" else "")
        fun on(key:String, chat:String="", default:Boolean=false) =
            get(key,chat).toBooleanStrictOrNull() ?: default
        // The original setting belongs to ExWhatsApp. The iOS composer has its own layout.
        fun composerKey(ios:Boolean=get("interface")=="ios")=when(val id=get("interface")){
            "tide","sun","iris" -> "composer-"+id
            else -> if(ios)"iosRightControls" else "rightControls"
        }
        fun rightComposer(ios:Boolean=get("interface")=="ios")=on(composerKey(ios))
        fun concealed(chat:String) = on("locked",chat) || on("hidden",chat)
        // A linked device may report a different ID for the same person in
        // a message, group, Status and notification. Only use known pairings.
        fun privateAuthors(vault:String?,links:Map<String,String>):Set<String>? =
            privateAuthors(vault){links}

        internal inline fun privateAuthors(vault:String?,forPreload:Boolean=false,loadLinks:()->Map<String,String>):Set<String>?{
            val entries=runCatching{org.json.JSONArray(requireNotNull(vault))}.getOrNull() ?: return null
            val ids=hashSetOf<String>()
            for(i in 0 until entries.length())ids+=HistoryReader.base(entries.optString(i))
            for(key in data.keys()){
                val skipPreload=forPreload && (key.endsWith("|private") || key.endsWith("|mutedStatus"))
                if(!skipPreload && !key.endsWith("|locked") && !key.endsWith("|hidden"))continue
                val chat=key.substringBeforeLast('|')
                if(chat.isNotBlank() && (concealed(chat) || skipPreload && on(key.substringAfterLast('|'),chat)))
                    ids+=HistoryReader.base(chat)
            }
            ids.remove("")
            if(ids.isEmpty())return emptySet()
            val links=loadLinks()
            // Include all LIDs paired with a hidden phone, including a second
            // linked ID encountered earlier in the iteration.
            for((lid,phone) in links)if(HistoryReader.base(lid) in ids && HistoryReader.number(phone)!=null)
                ids+=HistoryReader.base(phone)
            for((lid,phone) in links)if(HistoryReader.base(phone) in ids && lid.endsWith("@lid"))
                ids+=HistoryReader.base(lid)
            return ids
        }
        fun quiet(chat:String) = on("ghost") || on("private",chat) || concealed(chat)
        fun showEdits(chat:String)=on("showEdits",chat,on("showEdits",default=true))
        fun receiptMode(chat:String)=get("receipt",chat).ifBlank{get("everyone").ifBlank{"inactive"}}
        fun receiptChats(vault:String):Map<String,String> {
            if(on("ghost"))return emptyMap()
            val allowed=setOf("quiet","read","delivery","inactive")
            val fallback=get("everyone").takeIf{it in allowed}?:"inactive"
            val modes=mutableMapOf<String,String>()
            if(fallback!="inactive")modes["*"]=fallback
            fun valid(id:String)=id.substringAfter('@',"") in setOf("lid","s.whatsapp.net") &&
                id.substringBefore('@').let{it.length in 1..20 && it.all{c->c in '0'..'9'}}
            val ids=data.keys().asSequence().map{it.substringBefore('|')}.filter(::valid).toMutableSet()
            val hidden=runCatching{org.json.JSONArray(vault)}.getOrNull()?:return emptyMap()
            for(i in 0 until hidden.length())hidden.optString(i).takeIf(::valid)?.let(ids::add)
            for(id in ids){
                val mode=if(quiet(id) || vault.contains(id))"inactive" else get("receipt",id)
                if(mode in allowed && mode!=fallback)modes[id]=mode
            }
            return modes
        }
        fun category(chat:String) = get("category",chat)
        fun muted(chat:String,sender:String) = on("mute:"+HistoryReader.base(sender),chat)
        fun muteUntil(chat:String,legacy:Boolean=false):Long=
            get("muteUntil",chat).toLongOrNull() ?: if(legacy || on("silence",chat))Long.MAX_VALUE else 0L
        fun silenced(chat:String,legacy:Boolean=false,now:Long=System.currentTimeMillis())=
            muteUntil(chat,legacy)>now || muteUntil("")>now
    }
    val options = safeData.map { it[K.options] ?: "{}" }.distinctUntilChanged().map { Options(it) }
    // Used when the UI must keep the editor open on write failure.
    suspend fun saveOption(key:String,value:String,chat:String="") {
        context.dataStore.edit {
            val obj=org.json.JSONObject(it[K.options] ?: "{}")
            if(value.isEmpty())obj.remove("$chat|$key") else obj.put("$chat|$key",value)
            it[K.options]=obj.toString()
        }
    }

    // Return the actual replaced wallpaper so the caller only removes a superseded copy.
    internal suspend fun changeWallpaper(slot:Int,collection:String?,name:String):String {
        require(slot==Accounts.slot)
        var previous=""
        context.storeFor(slot).edit { values->
            if(collection==null){
                previous=values[K.wallpaper].orEmpty()
                values[K.wallpaper]=name
            }else{
                val obj=org.json.JSONObject(values[K.options] ?: "{}")
                val key="|wall-$collection"
                previous=obj.optString(key)
                values[K.options]=obj.put(key,name).toString()
            }
        }
        return previous
    }

    suspend fun saveChatBackdrop(chat:String,name:String){
        require(chat.isNotBlank())
        context.dataStore.edit { values->
            val obj=org.json.JSONObject(values[K.options] ?: "{}")
            obj.remove("$chat|wallPhoto")
            if(name.isBlank())obj.remove("$chat|wall") else obj.put("$chat|wall",name)
            values[K.options]=obj.toString()
        }
    }

    internal suspend fun saveReplyRule(chat:String,keyword:String,answer:String,ai:Boolean,review:Boolean):Boolean{
        val word=keyword.trim()
        val text=answer.trim()
        require(chat.isNotBlank() && '|' !in chat && word.length in 2..64 && text.length in 1..500)
        require(!word.equals(text,true) && (!ai || word.none(Char::isDigit)))
        require(!text.startsWith(app.orubus.exwa.call.CallWire.PREFIX) && !text.contains('\u0000'))
        var requiresReview=review
        context.dataStore.edit{v->
            check(owner(v)!=null && (!ai || (v[K.aiEnabled]!=false && v[K.aiReplies]==true)))
            val options=Options(v[K.options]?:"{}")
            check(options.on("business",default=true) && !options.concealed(chat))
            requiresReview=review || (ai && v[K.aiReviewOnly]==true)
            val data=org.json.JSONObject(v[K.options]?:"{}")
            data.put("$chat|keyword",word).put("$chat|response",text).put("$chat|respond",true)
                .put("$chat|reviewReplies",review).put("$chat|autoAi",ai)
            data.remove("$chat|reviewDraft")
            data.remove("$chat|replyResult")
            v[K.options]=data.toString()
            if(ai)recordAccess(v,if(requiresReview)"Reply rule requires approval" else "Automatic reply rule enabled")
        }
        return requiresReview
    }

    internal data class ReplyPermit(val owner:String,val ai:Boolean,val grant:String,val reviewOnly:Boolean)
    private fun replyPermit(v:Preferences,ai:Boolean):ReplyPermit? {
        val current=owner(v)?:return null
        if(v[K.appLock]==true || v[K.hiddenPreviews]==true)return null
        if(ai && (v[K.aiEnabled]==false || v[K.aiReplies]!=true))return null
        return ReplyPermit(current,ai,if(ai)v[K.aiGrant].orEmpty() else "",ai && v[K.aiReviewOnly]==true)
    }
    internal suspend fun replyPermit(ai:Boolean)=replyPermit(context.dataStore.data.first(),ai)
    internal suspend fun reserveReply(permit:ReplyPermit,chat:String,id:String,eligible:(Options)->Boolean):Boolean{
        require(id.isNotBlank() && chat.isNotBlank())
        var claimed=false
        context.dataStore.edit{v->
            if(replyPermit(v,permit.ai)!=permit)return@edit
            val options=Options(v[K.options]?:"{}")
            val now=System.currentTimeMillis()
            if(!eligible(options) || now-(options.get("lastReply",chat).toLongOrNull()?:0)<600000L ||
                options.get("lastInbound",chat)==id)return@edit
            val json=org.json.JSONObject(v[K.options]?:"{}")
            json.put("$chat|lastInbound",id).put("$chat|lastReply",now)
            json.remove("$chat|reviewDraft")
            v[K.options]=json.toString()
            claimed=true
        }
        return claimed
    }
    internal suspend fun replyEvent(permit:ReplyPermit,chat:String,id:String,event:String,show:Boolean=true){
        context.dataStore.edit{v->
            if(replyPermit(v,permit.ai)!=permit)return@edit
            val options=Options(v[K.options]?:"{}")
            if(options.get("lastInbound",chat)!=id)return@edit
            if(permit.ai)recordAccess(v,event)
            if(show)v[K.options]=org.json.JSONObject(v[K.options]?:"{}").put("$chat|replyResult",event).toString()
        }
    }

    internal suspend fun offerReview(chat:String,id:String,answer:String,permit:ReplyPermit):Boolean{
        val ai=permit.ai
        require(id.isNotBlank() && answer.length in 1..500)
        var saved=false
        context.dataStore.edit {data->
            val json=org.json.JSONObject(data[K.options]?:"{}")
            val o=Options(json.toString())
            if(replyPermit(data,ai)!=permit || !o.on("respond",chat) || !(o.on("reviewReplies",chat) || permit.reviewOnly) ||
                o.concealed(chat) || o.quiet(chat) || o.get("lastInbound",chat)!=id ||
                o.on("autoAi",chat)!=ai || (ai && (data[K.aiEnabled]==false || data[K.aiReplies]!=true)))return@edit
            val pending=org.json.JSONObject().put("id",id).put("answer",answer).put("ai",ai)
                .put("at",System.currentTimeMillis())
            json.put("$chat|reviewDraft",pending.toString())
            data[K.options]=json.toString()
            saved=true
        }
        return saved
    }

    internal suspend fun takeReview(chat:String,raw:String,accept:Boolean):String?{
        var result:String?=null
        context.dataStore.edit {data->
            val opts=Options(data[K.options]?:"{}")
            if(raw.isEmpty() || opts.get("reviewDraft",chat)!=raw)return@edit
            val candidate=org.json.JSONObject(raw)
            val ai=candidate.optBoolean("ai")
            if(accept && data[K.linked]==true && opts.on("business",default=true) && opts.on("respond",chat) &&
                opts.on("autoAi",chat)==ai && (opts.on("reviewReplies",chat) || (ai && data[K.aiReviewOnly]==true)) &&
                opts.get("lastInbound",chat)==candidate.optString("id") && !opts.quiet(chat) && !opts.concealed(chat) &&
                System.currentTimeMillis()-candidate.optLong("at") in 0..86_400_000L &&
                (!ai || (data[K.aiEnabled]!=false && data[K.aiReplies]==true))){
                result=candidate.optString("answer").takeIf{it.length in 1..500}
            }
            val json=org.json.JSONObject(data[K.options]?:"{}")
            json.remove("$chat|reviewDraft")
            json.put("$chat|replyResult",if(result!=null)"Added to composer" else "Suggestion dismissed")
            data[K.options]=json.toString()
            if(ai)recordAccess(data,if(result!=null)"Moved to composer for review" else "Reply dismissed")
        }
        return result
    }

    suspend fun stageReply(chat:String,text:String):Boolean {
        if(text.isBlank())return false
        var saved=false
        context.dataStore.edit { data->
            val prior=data[draftKey(chat)] ?: data[legacyDraft(chat)]
            if(prior.isNullOrBlank()){
                data[draftKey(chat)]=text
                saved=true
            }
        }
        return saved
    }

    suspend fun option(key:String,value:Any,chat:String="") {
        edit {
            val json=org.json.JSONObject(it[K.options] ?: "{}")
            if(value=="") json.remove("$chat|$key") else json.put("$chat|$key",value.toString())
            it[K.options]=json.toString()
        }
    }
    data class DeliveryPrivacy(val antiDelete:Boolean, val hideReceipts:Boolean, val presence:Boolean,
        val keepStatus:Boolean,val anonymous:Boolean,val hideTyping:Boolean,val hideRecording:Boolean,val hidePlayed:Boolean,val inactive:Boolean,val selective:Boolean,val receiptChats:Map<String,String>)
    val deliveryPrivacy = safeData.map { p ->
        val o=Options(p[K.options] ?: "{}")
        val ghost=o.on("ghost")
        DeliveryPrivacy(p[K.antiDelete] ?: true, ghost || (p[K.hideReceipts] ?: true),
            ghost || (p[K.ghostLastSeen] ?: true),o.on("keepStatus",default=true),
            ghost || o.on("anonymous",default=true),ghost || o.on("typing",default=true),
            ghost || o.on("recording",default=true),ghost || o.on("played",default=true),
            ghost || o.on("inactive",default=true),o.on("selective"),
            if(o.on("selective"))o.receiptChats(p[K.vaultChats] ?: "[]") else emptyMap())
    }
    suspend fun privateRead(chat:String):Boolean {
        val p=safeData.first()
        val o=Options(p[K.options] ?: "{}")
        return o.quiet(chat) || (p[K.vaultChats] ?: "[]").contains(chat) ||
            if(o.on("selective")) !(chat.endsWith("@lid") || chat.endsWith("@s.whatsapp.net")) || o.receiptMode(chat)!="read" else (p[K.hideReceipts] ?: true)
    }
    val antiDelete: Flow<Boolean> = safeData.map { it[K.antiDelete] ?: true }
    val viewOnce: Flow<Boolean> = safeData.map { it[K.viewOnce] ?: true }
    val hideReceipts: Flow<Boolean> = safeData.map { it[K.hideReceipts] ?: true }
    val ghostLastSeen: Flow<Boolean> = safeData.map { it[K.ghostLastSeen] ?: true }
    val statusBypass: Flow<Boolean> = safeData.map { it[K.statusBypass] ?: true }
    val stickerSound: Flow<Boolean> = safeData.map { it[K.stickerSound] ?: true }
    val celebrated: Flow<Boolean> = safeData.map { it[K.celebrated] ?: false }
    val chatLocalJson: Flow<String> = safeData.map { it[K.chatLocal] ?: "{}" }

    val aiReplies = safeData.map { it[K.linked] == true && it[K.aiReplies] == true }
    val aiAudit = safeData.map { it[K.aiAudit].orEmpty().lines().filter(String::isNotBlank) }
    private fun recordAccess(values: MutablePreferences, event: String) {
        val entry = app.orubus.exwa.features.FeatureStore.fmtTime(System.currentTimeMillis()) + " · " + event
        values[K.aiAudit] = (listOf(entry) + values[K.aiAudit].orEmpty().lines()).take(30).joinToString("\n")
    }
    internal data class AccountAccess(val title:String, val photo:String, val approved:Boolean,
        val enabled:Boolean, val history:List<String>,val reviewOnly:Boolean)

    private fun matches(profile:Accounts.Profile, values:Preferences):Boolean =
        profile.linked && values[K.linked]==true && Accounts.hash(values[K.phone].orEmpty())==profile.fingerprint &&
            (profile.number==Accounts.slot || values[K.appLock]!=true)

    internal suspend fun cacheAccessProfile(title:String,photo:String) {
        if(title.isBlank() && photo.isBlank())return
        edit { values ->
            if(values[K.linked]!=true)return@edit
            if(title.isNotBlank())values[K.accessName]=title.take(120)
            if(photo.startsWith("https://") && photo.length<=2048)values[K.accessPhoto]=photo
            else values.remove(K.accessPhoto)
        }
    }

    internal fun access(profile:Accounts.Profile):Flow<AccountAccess?> = context.storeFor(profile.number).data.map { v ->
        if(!matches(profile,v))null else AccountAccess(v[K.accessName].orEmpty(),v[K.accessPhoto].orEmpty(),
            v[K.aiReplies]==true,v[K.aiEnabled]!=false,v[K.aiAudit].orEmpty().lines().filter(String::isNotBlank),v[K.aiReviewOnly]==true)
    }

    internal suspend fun setAccountAccess(profile:Accounts.Profile,allow:Boolean,reviewOnly:Boolean=true){
        context.storeFor(profile.number).edit { v ->
            check(matches(profile,v) && (!allow || v[K.aiEnabled]!=false))
            if(v[K.aiReplies]!=allow || allow && (v[K.aiReviewOnly]==true)!=reviewOnly){
                v[K.aiGrant]=java.util.UUID.randomUUID().toString()
                if(!allow)clearReviewSuggestions(v)
                v[K.aiReplies]=allow
                v[K.aiReviewOnly]=allow && reviewOnly
                recordAccess(v,when{!allow->"Permission revoked";reviewOnly->"AI drafts require approval";else->"AI replies follow chat settings"})
            }
        }
    }

    suspend fun authorizeReplies(allow: Boolean) {
        context.dataStore.edit {
            check(!allow || (it[K.linked] == true && it[K.aiEnabled] != false))
            if(!allow)clearReviewSuggestions(it)
            it[K.aiGrant]=java.util.UUID.randomUUID().toString()
            it[K.aiReviewOnly]=allow
            it[K.aiReplies] = allow
            recordAccess(it, if (allow) "AI replies authorized" else "Permission revoked")
        }
    }
    suspend fun auditReply(event: String) {
        edit { if (it[K.linked] == true) recordAccess(it, event) }
    }
    val aiEnabled = safeData.map { it[K.aiEnabled] ?: true }
    val wallpaper = safeData.map { it[K.wallpaper] ?: "Default" }
    val syncSummary = safeData.map { it[K.syncSummary] ?: "" }
    private fun clearReviewSuggestions(data:MutablePreferences){
        val json=org.json.JSONObject(data[K.options]?:"{}")
        json.keys().asSequence().filter{it.endsWith("|reviewDraft")}.toList().forEach{key->
            if(runCatching{org.json.JSONObject(json.getString(key)).optBoolean("ai")}.getOrDefault(true))json.remove(key)
        }
        data[K.options]=json.toString()
    }
    suspend fun setAiEnabled(enabled: Boolean) {
        edit {
            it[K.aiEnabled] = enabled
            if (!enabled && it[K.aiReplies] == true) {
                clearReviewSuggestions(it)
                it[K.aiGrant]=java.util.UUID.randomUUID().toString()
                it.remove(K.aiReviewOnly)
                it.remove(K.aiReplies)
                recordAccess(it,"AI disabled · permission revoked")
            }
        }
    }
    suspend fun setWallpaper(name: String) { edit { it[K.wallpaper] = name } }

    val localMatches = safeData.map { prefs ->
        val json = runCatching { org.json.JSONObject(prefs[K.localMatches] ?: "{}") }.getOrNull()
        json?.keys()?.asSequence()?.associateWith { key -> json.optString(key) }.orEmpty()
    }
    suspend fun matchNumber(chat: String, jid: String?) = edit {
        require(chat.endsWith("@lid"))
        val json = org.json.JSONObject(it[K.localMatches] ?: "{}")
        if (jid == null) json.remove(chat) else {
            require(HistoryReader.number(jid) != null)
            json.put(chat, jid)
        }
        it[K.localMatches] = json.toString()
    }
    val labels = safeData.map { prefs ->
        val json = runCatching { org.json.JSONObject(prefs[K.labels] ?: "{}") }.getOrNull()
        json?.keys()?.asSequence()?.associateWith { key -> json.optString(key) }.orEmpty()
    }
    suspend fun label(chat: String, name: String) = edit {
        val json = org.json.JSONObject(it[K.labels] ?: "{}")
        if (name.isBlank()) json.remove(chat) else json.put(chat, name.trim().take(80))
        it[K.labels] = json.toString()
    }
    val phoneAliases = safeData.map { prefs ->
        val json = runCatching { org.json.JSONObject(prefs[K.phoneAliases] ?: "{}") }.getOrNull()
        json?.keys()?.asSequence()?.associateWith { key -> json.optString(key) }.orEmpty()
    }
    private fun changeReplyOwner(data:MutablePreferences,phone:String){
        val old=data[K.phone].orEmpty().filter(Char::isDigit)
        val next=phone.filter(Char::isDigit)
        if(old==next)return
        data.remove(K.statusPreloadOwner)
        data.remove(K.statusPreloadMobile)
        // Preserve the previous owner's templates privately. A returning owner must
        // explicitly enable each rule again. Never transfer responders or drafts.
        val json=org.json.JSONObject(data[K.options]?:"{}")
        val archive=org.json.JSONObject()
        val saved=setOf("keyword","response","autoAi","reviewReplies")
        val transient=setOf("respond","reviewDraft","lastInbound","lastReply","replyResult","matchedCategory")
        json.keys().asSequence().toList().forEach{key->
            val field=key.substringAfterLast('|')
            if(field in saved)archive.put(key,json.get(key))
            if(field in saved || field in transient)json.remove(key)
        }
        if(old.isNotEmpty())data[stringPreferencesKey("reply_templates_"+Accounts.hash(old))]=archive.toString()
        if(next.isNotEmpty()){
            val restored=org.json.JSONObject(data[stringPreferencesKey("reply_templates_"+Accounts.hash(next))]?:"{}")
            restored.keys().asSequence().filter{it.substringAfterLast('|') in saved}.forEach{json.put(it,restored.get(it))}
        }
        data[K.options]=json.toString()
    }
    suspend fun completeLink(phone: String, summary: String, aliases: String = "{}") {
        edit {
            if (it[K.phone] != phone) {
                changeReplyOwner(it,phone)
                it[K.aiGrant]=java.util.UUID.randomUUID().toString()
                it.remove(K.aiReviewOnly)
                it.remove(K.aiReplies)
                it.remove(K.aiAudit)
                it.remove(K.accessName)
                it.remove(K.accessPhoto)
            }
            it[K.linked] = true
            it[K.phone] = phone
            it[K.celebrated] = false
            it[K.syncSummary] = summary
            it[K.phoneAliases] = aliases
            // Keep private conversations protected across a same-account relink.
            it.remove(K.pairRelaySid)
            it.remove(K.pairRelayPin)
            it.remove(K.pairCode)
            it.remove(K.pairPhone)
            it.remove(K.pairCodeAt)
        }
        Accounts.publish(context,phone,true)
    }

    suspend fun setLinked(v: Boolean, phone: String = "") {
        if(!v)kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            runCatching{app.orubus.exwa.features.FeatureStore(context).forgetGuestHistory()}
            runCatching{app.orubus.exwa.features.FeatureStore(context).forgetAssistant()}
            context.getSharedPreferences(Accounts.scoped("reading_positions"),0).edit().clear().apply()
            StatusQueue(context).use{it.clear()};Outbox(context).use{it.clear()};context.cacheDir.resolve(Accounts.scoped("status_art")).deleteRecursively(); Accounts.files(context).resolve("stickers").deleteRecursively();context.cacheDir.resolve(Accounts.scoped("portraits")).deleteRecursively();context.cacheDir.resolve(Accounts.scoped("playback")).deleteRecursively()}
        edit {
            it[K.linked] = v
            if (!v) {
                it.remove(K.statusPreloadOwner)
                it.remove(K.statusPreloadMobile)
                it[K.aiGrant]=java.util.UUID.randomUUID().toString()
                it.remove(K.aiReviewOnly)
                it.remove(K.aiReplies)
                it.remove(K.aiAudit)
                it.remove(K.accessName)
                it.remove(K.accessPhoto)
                it[K.aiEnabled]=false
                val opts=org.json.JSONObject(it[K.options] ?: "{}")
                opts.keys().asSequence().filter{it.endsWith("|reviewDraft") || it.endsWith("|respond")}.toList().forEach{key->opts.remove(key)}
                opts.remove("|guestHistory")
                opts.remove("|guestContext")
                opts.put("|business","false")
                opts.keys().asSequence().filter { key -> key.endsWith("|receipt") || key=="|selective" || key=="|everyone" || key=="|statusAudience" || key.endsWith("|muteUntil") || key.startsWith("sticker:") }.toList().forEach { key -> opts.remove(key) }
                it[K.options]=opts.toString()
                it.remove(K.draftStatus)
                it.remove(K.syncSummary)
                it.remove(K.phoneAliases)
                it.remove(K.labels)
                it.remove(K.localMatches)
            }
            if (phone.isNotEmpty() && phone!=it[K.phone]) {
                changeReplyOwner(it,phone)
                it[K.aiGrant]=java.util.UUID.randomUUID().toString()
                it.remove(K.aiReviewOnly)
                it.remove(K.aiReplies)
                it.remove(K.aiAudit)
                it.remove(K.accessName)
                it.remove(K.accessPhoto)
                it[K.phone] = phone
            }
        }
    }

    internal suspend fun applyLook(style:app.orubus.exwa.features.Look)=edit {
        it[K.accent]=style.color.id
        it[K.darkMode]=style.dark
        it[K.wallpaper]=style.wall
        it[K.options]=org.json.JSONObject(it[K.options]?:"{}").put("|round",style.rounded.toString()).toString()
    }
    suspend fun setAccent(v: String) { edit { it[K.accent] = v } }
    suspend fun setDarkMode(v: String) { edit { it[K.darkMode] = v } }
    suspend fun setUiMode(v: String) { edit { it[K.uiMode] = v } }
    suspend fun setWizardDone() { edit { it[K.wizardDone] = true } }
    suspend fun setCountryIso(v: String) { edit { it[K.countryIso] = v } }

    /** Snapshot of the half-typed national number — survives app exit. */
    suspend fun setPairNational(v: String) { edit { it[K.pairNational] = v } }

    /** Last opened tab — the app resumes exactly where the user left it. */
    suspend fun setUiTab(v: Int) { edit { it[K.uiTab] = v } }

    /** Per-chat composer draft, saved as the user types. */
    val draftPreviews = safeData.map { prefs ->
        prefs.asMap().entries.mapNotNull { (k,v) ->
            if(k.name.startsWith("draft_v2_") && v is String && v.isNotBlank())
                k.name.removePrefix("draft_v2_") to v.take(160).replace('\n',' ') else null
        }.toMap()
    }.distinctUntilChanged()

    fun chatDraft(chatId: String): Flow<String> =
        safeData.map { it[draftKey(chatId)] ?: it[legacyDraft(chatId)] ?: "" }

    suspend fun setChatDraft(chatId: String, text: String) {
        edit { it.remove(legacyDraft(chatId)); it[draftKey(chatId)] = text }
    }

    suspend fun clearChatDraft(chatId: String) {
        edit { it.remove(legacyDraft(chatId)); it.remove(draftKey(chatId)) }
    }

    /** Status composer draft. */
    suspend fun clearSubmittedDraft(value:String){edit{if(it[K.draftStatus]==value)it.remove(K.draftStatus)}}
    suspend fun setStatusDraft(v: String) { edit { it[K.draftStatus] = v } }

    /** Persist the pairing attempt so it survives the app going to the background. */
    suspend fun setPairing(phone: String, code: String) {
        edit {
            it[K.pairPhone] = phone
            it[K.pairCode] = code
            it[K.pairCodeAt] = System.currentTimeMillis()
        }
    }

    /** Remember the relay channel so a relaunch resumes the server-held linking. */
    suspend fun setPairRelay(sid: String, pin: String) {
        edit {
            it[K.pairCodeAt] = System.currentTimeMillis()
            it[K.pairRelaySid] = sid
            it[K.pairRelayPin] = pin
        }
    }

    suspend fun clearPairing() {
        edit {
            it[K.pairCode] = ""
            it[K.pairPhone] = ""
            it[K.pairCodeAt] = 0L
            it[K.pairRelaySid] = ""
            it[K.pairRelayPin] = ""
        }
    }

    suspend fun setPrivacy(antiDelete: Boolean? = null, viewOnce: Boolean? = null,
                           hideReceipts: Boolean? = null, ghostLastSeen: Boolean? = null,
                           statusBypass: Boolean? = null, stickerSound: Boolean? = null) {
        edit {
            if (antiDelete != null) it[K.antiDelete] = antiDelete
            if (viewOnce != null) it[K.viewOnce] = viewOnce
            if (hideReceipts != null) it[K.hideReceipts] = hideReceipts
            if (ghostLastSeen != null) it[K.ghostLastSeen] = ghostLastSeen
            if (statusBypass != null) it[K.statusBypass] = statusBypass
            if (stickerSound != null) it[K.stickerSound] = stickerSound
        }
    }

    /** Shown once after a successful link. */
    suspend fun markCelebrated() { edit { it[K.celebrated] = true } }

    /** Per-chat local flags (muted / pinned / archived / unread-mark / favorite). */
    suspend fun setChatLocalJson(v: String) { edit { it[K.chatLocal] = v } }

    // ---------------- 0.2.0 feature flows ----------------
    val appLock: Flow<Boolean> = safeData.map { it[K.appLock] ?: false }
    val statusAlerts = safeData.map { it[K.statusAlerts] ?: false }
    suspend fun setStatusAlerts(v: Boolean) { edit { it[K.statusAlerts] = v } }

    // Consent belongs to the linked number in this slot, including in the engine process.
    internal data class PreloadPolicy(val owner:String,val mobile:Boolean)
    private fun preloadPolicy(data:Preferences):PreloadPolicy? {
        val account=owner(data) ?:return null
        if(data[K.statusPreloadOwner]!=account)return null
        return PreloadPolicy(account,data[K.statusPreloadMobile]==true)
    }
    internal val statusPreload=safeData.map(::preloadPolicy).distinctUntilChanged()
    internal suspend fun setStatusPreload(enabled:Boolean)=edit { data ->
        val account=owner(data)
        if(enabled && account!=null)data[K.statusPreloadOwner]=account else data.remove(K.statusPreloadOwner)
        // Enabling background downloads always starts on unmetered Wi-Fi.
        data.remove(K.statusPreloadMobile)
    }
    internal suspend fun setMobileStatusPreload(expected:PreloadPolicy,enabled:Boolean)=edit { data ->
        if(preloadPolicy(data)==expected)data[K.statusPreloadMobile]=enabled
    }
    internal suspend fun statusPreloadExclusions(expected:PreloadPolicy):Set<String>? {
        val data=safeData.first()
        if(preloadPolicy(data)!=expected)return null
        return Options(data[K.options]?:"{}").privateAuthors(data[K.vaultChats]?:"[]",forPreload=true) {
            fun links(raw:String?):Map<String,String>{
                val json=org.json.JSONObject(raw?:"{}")
                return json.keys().asSequence().associateWith{json.getString(it)}
            }
            links(data[K.localMatches])+links(data[K.phoneAliases])
        }
    }
    val hiddenPreviews: Flow<Boolean> = safeData.map { it[K.hiddenPreviews] ?: false }
    val screenshotProtection: Flow<Boolean> = safeData.map { it[K.screenshotProtection] ?: false }
    val dndEnabled: Flow<Boolean> = safeData.map { it[K.dndEnabled] ?: false }
    val dndFrom: Flow<Int> = safeData.map { it[K.dndFrom] ?: 22 * 60 }
    val dndTo: Flow<Int> = safeData.map { it[K.dndTo] ?: 7 * 60 }
    val vaultEnabled: Flow<Boolean> = safeData.map { it[K.vaultEnabled] ?: false }
    val vaultSecret: Flow<String> = safeData.map { it[K.vaultSecret] ?: "" }
    val vaultMethod: Flow<String> = safeData.map { it[K.vaultMethod] ?: "pin" }
    val vaultChats: Flow<String> = safeData.map { it[K.vaultChats] ?: "[]" }
    val privacyProfiles: Flow<String> = safeData.map { it[K.privacyProfiles] ?: "[]" }
    val contactPrivacy: Flow<String> = safeData.map { it[K.contactPrivacy] ?: "{}" }
    val blockedCalls: Flow<String> = safeData.map { it[K.blockedCalls] ?: "[]" }
    val unknownCallFilter: Flow<Boolean> = safeData.map { it[K.unknownCallFilter] ?: false }
    val incognitoStatus: Flow<Boolean> = safeData.map { it[K.incognitoStatus] ?: false }
    val focusUntil: Flow<Long> = safeData.map { it[K.focusUntil] ?: 0L }
    val quietJson: Flow<String> = safeData.map { it[K.quietJson] ?: "[]" }

    suspend fun setAppLock(v: Boolean) { edit { it[K.appLock] = v } }
    suspend fun setHiddenPreviews(v: Boolean) { edit { it[K.hiddenPreviews] = v } }
    suspend fun setScreenshotProtection(v: Boolean) { edit { it[K.screenshotProtection] = v } }
    suspend fun setDnd(enabled: Boolean, from: Int, to: Int) {
        edit { it[K.dndEnabled] = enabled; it[K.dndFrom] = from; it[K.dndTo] = to }
    }
    suspend fun setVault(enabled: Boolean, secret: String, method: String) {
        edit { it[K.vaultEnabled] = enabled; it[K.vaultSecret] = secret; it[K.vaultMethod] = method }
    }
    suspend fun setVaultChats(v: String) { edit { it[K.vaultChats] = v } }
    suspend fun setPrivacyProfiles(v: String) { edit { it[K.privacyProfiles] = v } }
    suspend fun setContactPrivacy(v: String) { edit { it[K.contactPrivacy] = v } }
    suspend fun setBlockedCalls(v: String) { edit { it[K.blockedCalls] = v } }
    suspend fun setUnknownCallFilter(v: Boolean) { edit { it[K.unknownCallFilter] = v } }
    suspend fun setIncognitoStatus(v: Boolean) { edit { it[K.incognitoStatus] = v } }
    suspend fun setFocusUntil(v: Long) { edit { it[K.focusUntil] = v } }
    suspend fun setQuietJson(v: String) { edit { it[K.quietJson] = v } }
}
