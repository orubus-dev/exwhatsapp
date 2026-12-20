package app.orubus.exwa.features

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.notify.NotificationEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

// Untrusted model output can only prefill the editor. Never accept executable
// code, recipient IDs, URLs, absolute paths or storage permissions from a draft.
internal data class LocalJob(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val due: Long,
    val every: Int = 0,
    val theme: String = "",
    val notifyUser: Boolean = true,
    val enabled: Boolean = true,
    val last: String = "",
    val recipient: String = "",
    val body: String = ""
) {
    init {
        require(title.isNotBlank() && title.length <= 100 && title.none { it.isISOControl() })
        require(due > 0 && (every == 0 || every in 15..525600))
        require(theme in listOf("", "dark", "light", "system") && (notifyUser || theme.isNotEmpty() || recipient.isNotEmpty()))
        if (recipient.isEmpty()) require(body.isEmpty())
        else {
            require(app.orubus.exwa.call.CallWire.direct(recipient))
            require(body.isNotBlank() && body.length <= 2000 && every == 0)
            require(!body.contains('\u0000') && app.orubus.exwa.call.CallWire.decode(body) == null)
        }
    }

    fun after(now: Long): LocalJob {
        if (!enabled || due > now) return this
        if (every == 0) return copy(enabled = false)
        val interval = every * 60000L
        return copy(due = due + (1 + (now - due) / interval) * interval)
    }

    fun encode() = JSONObject().put("id", id).put("title", title).put("due", due)
        .put("every", every).put("theme", theme).put("notify", notifyUser)
        .put("enabled", enabled).put("last", last)
        .put("recipient", recipient).put("body", body)

    companion object {
        fun decode(o: JSONObject) = LocalJob(o.getString("id"), o.getString("title"), o.getLong("due"),
            o.getInt("every"), o.getString("theme"), o.getBoolean("notify"), o.getBoolean("enabled"), o.getString("last"),
            o.optString("recipient"), o.optString("body"))

        fun proposal(text: String, now: Long): LocalJob {
            require(text.length <= 1024)
            val o = JSONObject(text.trim().removePrefix("```json").removeSuffix("```"))
            require(o.keys().asSequence().toSet() == setOf("title", "minutes", "repeat", "theme", "notify"))
            val delay = o.get("minutes") as Int
            require(delay in 1..525600)
            return LocalJob(title = o.get("title") as String, due = now + delay * 60000L,
                every = o.get("repeat") as Int, theme = o.get("theme") as String, notifyUser = o.get("notify") as Boolean)
        }
    }
}

internal object LocalJobs {
    private val lock = Mutex()
    internal const val tick = "app.orubus.exwa.LOCAL_JOBS"

    private fun arm(ctx: Context, jobs: List<LocalJob>) {
        val alarms = requireNotNull(ctx.getSystemService(AlarmManager::class.java))
        val target = when (Accounts.slot) {
            2 -> SecondJobs::class.java
            3 -> ThirdJobs::class.java
            else -> JobReceiver::class.java
        }
        val alarm = PendingIntent.getBroadcast(ctx, Accounts.slot, Intent(ctx, target).setAction(tick),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val due = jobs.filter { it.enabled }.minOfOrNull { it.due }
        if (due == null) alarms.cancel(alarm)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, alarm)
    }

    suspend fun update(ctx: Context, change: (List<LocalJob>) -> List<LocalJob> = { it },
                       manual: String? = null, fire: Boolean = false): List<LocalJob> = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile = Accounts.profiles(ctx).firstOrNull { it.number == Accounts.slot && it.linked }
            if (profile == null) {
                arm(ctx, emptyList())
                return@withLock emptyList()
            }
            val owner = profile.fingerprint
            val store = FeatureStore(ctx.applicationContext)
            val old = store.jobs(owner)
            var jobs = change(old)
            require(manual == null || jobs.none { it.id == manual && it.recipient.isNotEmpty() })
            require(jobs.size <= 24 && jobs.distinctBy { it.id }.size == jobs.size)
            val now = System.currentTimeMillis()
            val due = jobs.filter { if (manual != null) it.id == manual else fire && it.enabled && it.due <= now }
            // Claim the occurrence before acting. A delayed or repeated broadcast
            // cannot run it twice, and a long sleep only triggers a single catch-up.
            jobs = jobs.map { job ->
                if (job !in due) job else (if (manual != null) job else job.after(now))
                    .copy(last = "Interrupted · " + FeatureStore.fmtTime(now))
            }
            if (jobs != old) store.saveJobs(owner, jobs)
            arm(ctx, jobs)
            for (job in due) {
                val result = try {
                    if (job.theme.isNotBlank()) {
                        val prefs = ExwaPrefs(ctx.applicationContext)
                        prefs.setDarkMode(job.theme)
                        check(prefs.darkMode.first() == job.theme)
                    }
                    if (job.notifyUser) {
                        val nm = requireNotNull(ctx.getSystemService(NotificationManager::class.java))
                        check(nm.areNotificationsEnabled() && nm.getNotificationChannel(NotificationEngine.CH_SYSTEM)
                            ?.importance != NotificationManager.IMPORTANCE_NONE)
                        NotificationEngine.post(ctx, job.id, "EXWA reminder", job.title, NotificationEngine.CH_SYSTEM)
                    }
                    if (job.recipient.isNotEmpty()) {
                        check(now - job.due in 0..3_600_000L)
                        app.orubus.exwa.data.Outbox.enqueue(ctx, "messages.send",
                            JSONObject().put("to", job.recipient).put("text", job.body)
                                .put("_scheduledUntil", job.due + 3_600_000L), owner)
                        "Queued · check chat for delivery"
                    } else "Completed"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    NotificationEngine.post(ctx, "failed-"+job.id, "Automation failed",
                        "Check Automations and notification permissions", NotificationEngine.CH_SYSTEM)
                    if(job.recipient.isEmpty()) "Failed · check permissions" else "Failed · check time, account and permissions"
                }
                store.logRun(job.title, !result.startsWith("Failed"), result)
                jobs = jobs.map { if (it.id == job.id) it.copy(last = result + " · " + FeatureStore.fmtTime(now)) else it }
                store.saveJobs(owner, jobs)
            }
            jobs
        }
    }
}

open class JobReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, LocalJobs.tick -> Unit
            else -> return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(8000) { LocalJobs.update(context.applicationContext, fire = true) }
            } catch (_: Exception) {
                NotificationEngine.post(context, "local-job-error", "Automation interrupted",
                    "Open Automations to check schedules", NotificationEngine.CH_SYSTEM)
            } finally {
                pending.finish()
            }
        }
    }
}
class SecondJobs : JobReceiver()
class ThirdJobs : JobReceiver()
