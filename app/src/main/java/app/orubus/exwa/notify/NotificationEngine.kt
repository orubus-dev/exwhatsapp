package app.orubus.exwa.notify

import app.orubus.exwa.Accounts
import app.orubus.exwa.call.*

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import app.orubus.exwa.MainActivity
import app.orubus.exwa.R
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.PairGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The exwa notification engine.
 *
 * Listens to the core socket feed and pastes every needed notification into
 * the Android system — like WhatsApp does: the moment data is on, the engine
 * connects, the session receives the latest traffic and each event is
 * mirrored to a system notification. A rolling id ledger guarantees anything
 * WhatsApp already pushed never shows twice.
 */
object NotificationEngine {

    const val CH_SYSTEM = "system"

    private const val LEDGER_KEY = "notified_ids"
    private const val LEDGER_MAX = 250

    private var scope: CoroutineScope? = null

    @Volatile
    private var ledger: SharedPreferences? = null
    private val postedIds = ArrayDeque<String>()

    fun start(context: Context, prefs: ExwaPrefs) {
        if (scope != null) return
        val ctx = context.applicationContext
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = s
        // the ledger lives on disk — load it on a worker, never on the main
        // thread. Startup I/O on main is exactly what wedged every launch
        // once the storage layer went sick (the all-versions ANR).
        s.launch {
            if (ledger == null) {
                ledger = ctx.getSharedPreferences(Accounts.scoped("exwa_notify"), Context.MODE_PRIVATE)
                runCatching { postedIds.addAll(loadLedger()) }
            }
            CoreBus.events.collect { ev ->
                try { handle(ev,ctx,prefs) }
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){android.util.Log.w("exwa","Notification skipped")}
            }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
    }

    internal suspend fun handle(ev: JSONObject, ctx: Context, prefs: ExwaPrefs) {
        val event = ev.optString("event")
        val data = ev.optJSONObject("data") ?: JSONObject()
        when (event) {
            "pair.code" -> {
                if (data.optString("code").isNotBlank()) {
                    PairGuard.begin(ctx)
                    post(ctx,"pairing","Link WhatsApp","Open exwa to view your pairing code.",CH_SYSTEM)
                }
            }
            "pair.linked" -> {
                PairGuard.end()
                post(ctx,"pairing","exwa","WhatsApp linked",CH_SYSTEM)
            }
            "pair.failed" -> {
                PairGuard.end()
                post(
                    ctx,
                    id = "pairing",
                    title = "exwa",
                    text = "Linking failed — open exwa to try again",
                    channel = CH_SYSTEM
                )
            }
            "message.update" -> {
                if (data.optBoolean("deleted") && !data.optBoolean("kept"))
                    ctx.getSystemService(NotificationManager::class.java)?.cancel(Accounts.scoped("msg-" + data.optString("id")),2)
            }
            "call.alert", "message.new" -> {
                val signal=data.optString("body").startsWith(CallWire.PREFIX)
                val rtc=if(signal) CallWire.message(data) ?: return else null
                if(rtc!=null && rtc.kind!="offer"){
                    if(rtc.kind=="end"){
                        CallInbox.record(ctx,data,rtc)
                        ctx.getSystemService(NotificationManager::class.java)?.cancel(Accounts.scoped("rtc-"+rtc.id),2)
                    }
                    return
                }
                val call = event == "call.alert" || rtc!=null
                val status = data.optBoolean("isStatus")
                val rawId = data.optString("id")
                if (rawId.isBlank() || data.optBoolean("fromMe")) return
                if (call && rtc==null && !data.optBoolean("ringing")) {
                    ctx.getSystemService(NotificationManager::class.java)?.cancel(Accounts.scoped("call-$rawId"),2)
                    return
                }
                if (status && !prefs.statusAlerts.first()) return
                if (!status && data.optBoolean("muted")) return
                val id = if (call) "call-$rawId" else rawId
                val chatId = data.optString("chatId")
                val body = data.optString("body")
                val sender = data.optString("sender", chatId)
                val kind = data.optString("kind", "text")
                if (id.isNotBlank() && id !in postedIds) {
                    remember(id)
                    val flags = runCatching { snapshot(prefs) }.getOrNull() ?: return
                    // Do Not Disturb / scheduled profiles / focus session hold
                    // the notification (silent log only)
                    val nowMin = java.util.Calendar.getInstance().run {
                        get(java.util.Calendar.HOUR_OF_DAY) * 60 + get(java.util.Calendar.MINUTE)
                    }
                    val inDnd = flags.dndEnabled && (
                        if (flags.dndFrom <= flags.dndTo) nowMin in flags.dndFrom until flags.dndTo
                        else nowMin >= flags.dndFrom || nowMin < flags.dndTo
                        )
                    val inFocus = flags.focusUntil > System.currentTimeMillis()
                    val profile = runCatching {
                        app.orubus.exwa.features.FeatureStore(ctx).activeProfile(nowMin)
                    }.getOrNull()
                    val holdAll = inDnd || inFocus || (profile?.dnd == true)
                    // per-contact overrides + vault-hidden chats stay silent
                    val hiddenChats = runCatching {
                        val arr = JSONArray(flags.vaultChats)
                        (0 until arr.length()).map { arr.optString(it) }
                    }.getOrDefault(emptyList())
                    val vaultChat = chatId in hiddenChats

                    val author = app.orubus.exwa.data.HistoryReader.base(sender.ifBlank { chatId })
                    if (holdAll || vaultChat || author in hiddenChats ||
                        app.orubus.exwa.data.ChatLocal(prefs).flags(if (status) author else chatId).muted) {
                        // held: no system notification at all
                        return
                    }
                    val options=prefs.options.first()
                    if(options.concealed(chatId) || options.concealed(author) || options.muted(chatId,author) ||
                        options.on("silence",chatId) && !call) return
                    val hidePreview = flags.hiddenPreviews || prefs.appLock.first() || options.on("previews",chatId) ||
                        (kind!="text" && options.on("hideMedia")) || data.optBoolean("viewOnce")
                    if (call) {
                        if(rtc!=null && !options.on("calls",default=true))return
                        val video=rtc?.video ?: data.optBoolean("video")
                        if(options.on("silentUnknown")) {
                            val number=app.orubus.exwa.data.HistoryReader.number(chatId) ?:
                                prefs.phoneAliases.first()[chatId]?.let {app.orubus.exwa.data.HistoryReader.number(it)}
                            if(number==null || !isSaved(ctx,number)) return
                        }
                        if(options.on("muteCalls",chatId) || options.on("muteCalls",author) ||
                            options.on(if(video) "silentVideo" else "silentVoice")) return
                        if(rtc!=null) {
                            CallInbox.record(ctx,data,rtc)
                            post(ctx,"rtc-"+rtc.id,if(video)"Incoming exwa video call" else "Incoming exwa voice call",
                                "Tap to answer in exwa","calls")
                            return
                        }
                        post(ctx,id,if (video) "Incoming video call" else "Incoming voice call",
                            "Open WhatsApp to answer","calls")
                        return
                    }
                    if (status) {
                        post(ctx,"status-$id","New status update","Open exwa to view","statuses")
                        return
                    }
                    val who = if (chatId.endsWith("@g.us") && sender.isNotBlank()) author else chatId
                    val title = if (hidePreview) "exwa" else
                        app.orubus.exwa.data.HistoryReader.title(who, data.optString("pushName"))
                    val bodyText = when {
                        hidePreview -> "New message"
                        kind != "text" && body.isBlank() -> "[$kind]"
                        else -> body
                    }
                    post(
                        ctx,
                        id = "msg-$id",
                        title = title,
                        text = bodyText.ifBlank { "New message" },
                        channel = options.get("channel",chatId).ifBlank { "messages" },
                        icon=if(options.on("chatIcon")) R.drawable.ic_exwa_chat else R.mipmap.ic_launcher
                    )
                    if (hidePreview) return
                    if(kind=="text" && body.isNotBlank() && options.on("respond",chatId)) scope?.launch {
                        try { BusinessRules.respond(prefs,chatId,body,data.optLong("ts"),id) }
                        catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(_:Exception){prefs.option("replyResult","Reply unconfirmed",chatId)}
                    }
                    // automation evaluation (notify/log actions run here)
                    runCatching {
                        val st = app.orubus.exwa.features.FeatureStore(ctx)
                        val hits = st.evaluate(st.workflows(), chatId, body)
                        hits.forEach { (wf, _) ->
                            val ok = when (wf.action) {
                                "notify" -> {
                                    post(
                                        ctx, id = "wf-${System.currentTimeMillis()}",
                                        title = "Workflow · ${wf.name}",
                                        text = body.take(80).ifBlank { "triggered" },
                                        channel = CH_SYSTEM
                                    )
                                    true
                                }
                                else -> wf.action=="log"
                            }
                            st.logRun(wf.name, ok, wf.action)
                        }
                    }
                }
            }
        }
    }

    /** One-shot prefs read for notification decisions (worker thread only). */
    private suspend fun snapshot(prefs: ExwaPrefs): Snapshot = Snapshot(
        hiddenPreviews = prefs.hiddenPreviews.first(),
        dndEnabled = prefs.dndEnabled.first(),
        dndFrom = prefs.dndFrom.first(),
        dndTo = prefs.dndTo.first(),
        focusUntil = prefs.focusUntil.first(),
        vaultChats = prefs.vaultChats.first(),
    )

    private data class Snapshot(
        val hiddenPreviews: Boolean = false,
        val dndEnabled: Boolean = false,
        val dndFrom: Int = 0,
        val dndTo: Int = 0,
        val focusUntil: Long = 0,
        val vaultChats: String = "[]",
    )

    private fun isSaved(ctx:Context,number:String):Boolean = runCatching {
        val uri=android.net.Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(number))
        ctx.contentResolver.query(uri,arrayOf(android.provider.ContactsContract.PhoneLookup.NORMALIZED_NUMBER),null,null,null)
            ?.use { c->while(c.moveToNext()){if(c.getString(0)==number) return@use true};false } ?: false
    }.getOrDefault(false)



    private fun remember(id: String) {
        postedIds.add(id)
        while (postedIds.size > LEDGER_MAX) {
            postedIds.removeFirstOrNull()
        }
        val arr = JSONArray()
        postedIds.forEach { arr.put(it) }
        ledger?.edit()?.putString(LEDGER_KEY, arr.toString())?.apply()
    }

    private fun loadLedger(): List<String> = runCatching {
        val raw = ledger?.getString(LEDGER_KEY, null)
        if (raw.isNullOrBlank()) emptyList()
        else {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it, null) }
        }
    }.getOrDefault(emptyList())

    fun post(
        ctx: Context,
        id: String,
        title: String,
        text: String,
        channel: String,
        ongoing: Boolean = false,
        icon:Int=R.mipmap.ic_launcher
    ) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val call = channel == "calls"
        val destination = if (call && !id.startsWith("rtc-")) ctx.packageManager.getLaunchIntentForPackage("com.whatsapp") else null
        val notification: Notification = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(icon)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setTimeoutAfter(if (call) 45000L else 0L)
            .setCategory(if (call) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
            .setContentTitle(title)
            .setSubText("Account "+Accounts.slot)
            .setContentText(text)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, id.hashCode(),
                    destination ?: Intent(ctx, Accounts.activity()),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
        runCatching { nm.notify(Accounts.scoped(id), 2, notification) }
    }
}
