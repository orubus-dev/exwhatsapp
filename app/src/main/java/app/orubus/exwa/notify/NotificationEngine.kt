package app.orubus.exwa.notify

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
                ledger = ctx.getSharedPreferences("exwa_notify", Context.MODE_PRIVATE)
                runCatching { postedIds.addAll(loadLedger()) }
            }
            CoreBus.events.collect { ev -> handle(ev, ctx, prefs) }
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
                val code = data.optString("code", "")
                val phone = data.optString("phone", "")
                if (code.isNotBlank()) {
                    // the CPU must not sleep while the user is away typing
                    // the code into WhatsApp — that is the exact failure the
                    // "something went wrong" bubble came from
                    PairGuard.begin(ctx)
                    post(
                        ctx,
                        id = "pair-code-$code",
                        title = "Enter this code in WhatsApp",
                        text = formatCode(code) + (if (phone.isNotBlank()) " · keep exwa in background" else " · keep exwa in background"),
                        channel = CH_SYSTEM
                    )
                }
            }
            "pair.linked" -> {
                PairGuard.end()
                val jid = data.optString("jid", "")
                post(
                    ctx,
                    id = "pair-linked",
                    title = "exwa",
                    text = "Linked" + (if (jid.isNotBlank()) " · +${jid.substringBefore('@')}" else ""),
                    channel = CH_SYSTEM
                )
            }
            "pair.failed" -> {
                PairGuard.end()
                post(
                    ctx,
                    id = "pair-failed",
                    title = "exwa",
                    text = "Linking failed — open exwa to try again",
                    channel = CH_SYSTEM
                )
            }
            "message.update" -> {
                if (data.optBoolean("deleted") && !data.optBoolean("kept"))
                    ctx.getSystemService(NotificationManager::class.java)?.cancel("msg-" + data.optString("id"),2)
            }
            "call.alert", "message.new" -> {
                val call = event == "call.alert"
                val status = data.optBoolean("isStatus")
                val rawId = data.optString("id")
                if (rawId.isBlank() || data.optBoolean("fromMe")) return
                if (call && !data.optBoolean("ringing")) {
                    ctx.getSystemService(NotificationManager::class.java)?.cancel("call-$rawId",2)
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
                    val hidePreview = flags.hiddenPreviews || data.optBoolean("viewOnce")
                    if (call) {
                        post(ctx,id,if (data.optBoolean("video")) "Incoming video call" else "Incoming voice call",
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
                        channel = "messages"
                    )
                    if (hidePreview) return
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
                                else -> true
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

    private fun formatCode(code: String): String = code.chunked(4).joinToString("-")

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
        ongoing: Boolean = false
    ) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val call = channel == "calls"
        val destination = if (call) ctx.packageManager.getLaunchIntentForPackage("com.whatsapp") else null
        val notification: Notification = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setTimeoutAfter(if (call) 45000L else 0L)
            .setCategory(if (call) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, id.hashCode(),
                    destination ?: Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
        runCatching { nm.notify(id, 2, notification) }
    }
}
