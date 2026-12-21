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
    val body: String = "",
    val backup: Boolean = false
) {
    init {
        require(title.isNotBlank() && title.length <= 100 && title.none { it.isISOControl() })
        require(due > 0 && (every == 0 || every in 15..525600))
        require(theme in listOf("", "dark", "light", "system") && (notifyUser || theme.isNotEmpty() || recipient.isNotEmpty() || backup))
        if (backup) require(recipient.isEmpty() && (every == 0 || every >= 60))
        if (recipient.isEmpty()) require(body.isEmpty())
        else {
            require(app.orubus.exwa.call.CallWire.direct(recipient))
            require(body.isNotBlank() && body.length <= 2000 && every == 0)
            require(!body.contains('\u0000') && app.orubus.exwa.call.CallWire.decode(body) == null)
        }
    }

    fun canQueue(now:Long,hidden:Set<String>?,options:ExwaPrefs.Options):Boolean =
        recipient.isNotEmpty() && enabled && every==0 && now-due in 0L..3_600_000L &&
            hidden!=null && recipient !in hidden && !options.concealed(recipient) && !options.on("private",recipient)

    fun after(now: Long): LocalJob {
        if (!enabled || due > now) return this
        if (every == 0) return copy(enabled = false)
        val interval = every * 60000L
        return copy(due = due + (1 + (now - due) / interval) * interval)
    }

    fun encode() = JSONObject().put("id", id).put("title", title).put("due", due)
        .put("every", every).put("theme", theme).put("notify", notifyUser)
        .put("enabled", enabled).put("last", last)
        .put("recipient", recipient).put("body", body).put("backup", backup)

    companion object {
        fun decode(o: JSONObject) = LocalJob(o.getString("id"), o.getString("title"), o.getLong("due"),
            o.getInt("every"), o.getString("theme"), o.getBoolean("notify"), o.getBoolean("enabled"), o.getString("last"),
            o.optString("recipient"), o.optString("body"), o.optBoolean("backup", false))

        fun proposal(text: String, now: Long): LocalJob {
            require(text.length <= 1024)
            val o = JSONObject(text.trim().removePrefix("```json").removeSuffix("```"))
            val required = setOf("title", "minutes", "repeat", "theme", "notify")
            val fields = o.keys().asSequence().toSet()
            require(fields == required || fields == required + "backup")
            val delay = o.get("minutes") as Int
            require(delay in 1..525600)
            return LocalJob(title = o.get("title") as String, due = now + delay * 60000L,
                every = o.get("repeat") as Int, theme = o.get("theme") as String, notifyUser = o.get("notify") as Boolean,
                backup = if ("backup" in fields) o.get("backup") as Boolean else false)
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

    private fun snapshot(store: FeatureStore, ledger: WorkflowLedger, jobs: List<LocalJob>): Boolean {
        val copy = AutomationBackup.capture(System.currentTimeMillis(), ledger, jobs) ?: return false
        store.saveBackups(ledger.owner, copy.prepend(store.backups(ledger.owner)))
        return true
    }

    enum class Recovery { SAVE, RULES, SCHEDULES, DELETE }

    /** Keep restores under the scheduler lock. Verify that the reviewed
     * recovery point still exists before changing either store. */
    suspend fun recover(ctx: Context, owner: String, action: Recovery, selected: AutomationBackup?, reviewed: Set<String>): String =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(Accounts.profiles(ctx).any { it.linked && it.number == Accounts.slot && it.fingerprint == owner })
                val prefs = ExwaPrefs(ctx.applicationContext)
                val ledger = checkNotNull(prefs.automation.first()).also { check(it.owner == owner) }
                val store = FeatureStore(ctx.applicationContext)
                val copies = store.backups(owner)
                val copy = if (action == Recovery.SAVE) null else copies.single { it == selected }
                val jobs = store.jobs(owner)
                check(prefs.automationOwner.first() == owner)
                val detail = when (action) {
                    Recovery.SAVE -> if (snapshot(store, ledger, jobs)) "Encrypted backup saved"
                        else "No eligible rules or schedules to back up"
                    Recovery.DELETE -> {
                        store.saveBackups(owner, copies - checkNotNull(copy))
                        "Backup deleted"
                    }
                    Recovery.RULES -> {
                        val missing = checkNotNull(copy).missingRules(ledger)
                        check(missing.map { it.id }.toSet() == reviewed && ledger.rules.size + missing.size <= 48)
                        val message = "Rules restored paused · " + missing.size
                        prefs.updateAutomation(owner) {
                            it.reviewed(ledger.rules, ledger.rules + missing).logged("Local backup", true, message)
                        }
                        return@withLock message
                    }
                    Recovery.SCHEDULES -> {
                        val missing = checkNotNull(copy).missingSchedules(jobs)
                        check(missing.map { it.id }.toSet() == reviewed && jobs.size + missing.size <= 24)
                        store.saveJobs(owner, jobs + missing)
                        "Schedules restored paused · " + missing.size
                    }
                }
                try { prefs.updateAutomation(owner) { it.logged("Local backup", true, detail) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return@withLock "$detail · Log unavailable" }
                detail
            }
        }

    suspend fun update(ctx: Context, change: (List<LocalJob>) -> List<LocalJob> = { it },
                       manual: String? = null, fire: Boolean = false,expectedOwner:String?=null): List<LocalJob> = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile = Accounts.profiles(ctx).firstOrNull { it.number == Accounts.slot && it.linked }
            if (profile == null) {
                arm(ctx, emptyList())
                return@withLock emptyList()
            }
            val owner = profile.fingerprint
            require(expectedOwner==null || expectedOwner==owner)
            val prefs=ExwaPrefs(ctx.applicationContext)
            if(prefs.automationOwner.first()!=owner){
                arm(ctx, emptyList())
                return@withLock emptyList()
            }
            val store = FeatureStore(ctx.applicationContext)
            val old = store.jobs(owner)
            var jobs = change(old)
            require(manual == null || jobs.any { it.id == manual && it.recipient.isEmpty() })
            require(jobs.size <= 24 && jobs.distinctBy { it.id }.size == jobs.size)
            val now = System.currentTimeMillis()
            val due = jobs.filter { if (manual != null) it.id == manual else fire && it.enabled && it.due <= now }
            if(jobs!=old)store.saveJobs(owner,jobs)
            arm(ctx,jobs)
            for (job in due) {
                // Claim just this occurrence. If the receiver is stopped between jobs,
                // the next alarm still covers every unclaimed item.
                if(prefs.automationOwner.first()!=owner){arm(ctx,emptyList());return@withLock emptyList()}
                val claimed=(if(manual!=null)job else job.after(now)).copy(last="Interrupted · "+FeatureStore.fmtTime(now))
                jobs=jobs.map{if(it.id==job.id)claimed else it}
                store.saveJobs(owner,jobs)
                arm(ctx,jobs)
                val failures=mutableListOf<String>()
                var queued=false
                var backupResult=""
                suspend fun step(name:String,action:suspend()->Unit){
                    try{
                        check(prefs.automationOwner.first()==owner)
                        action()
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){failures+=name}
                }
                if(job.backup)step("backup"){
                    val current = checkNotNull(prefs.automation.first())
                    check(current.owner == owner)
                    backupResult = if (snapshot(store, current, jobs)) "Encrypted backup saved"
                        else "No eligible rules or schedules to back up"
                }
                if(job.theme.isNotBlank())step("theme"){
                    prefs.setDarkMode(job.theme)
                    check(prefs.darkMode.first()==job.theme)
                }
                if(job.notifyUser)step("reminder"){
                    val nm=requireNotNull(ctx.getSystemService(NotificationManager::class.java))
                    check(nm.areNotificationsEnabled() && (nm.getNotificationChannel(NotificationEngine.CH_SYSTEM)
                        ?.importance?:0)>NotificationManager.IMPORTANCE_NONE)
                    NotificationEngine.post(ctx,job.id,"EXWA reminder",job.title,NotificationEngine.CH_SYSTEM)
                }
                if(job.recipient.isNotEmpty())step("text"){
                    val options=prefs.options.first()
                    val hidden=options.privateAuthors(prefs.vaultChats.first()){prefs.localMatches.first()+prefs.phoneAliases.first()}
                    check(job.canQueue(System.currentTimeMillis(),hidden,options))
                    app.orubus.exwa.data.Outbox.enqueue(ctx,"messages.send",
                        JSONObject().put("to",job.recipient).put("text",job.body)
                            .put("_scheduledUntil",job.due+3_600_000L),owner)
                    queued=true
                }
                val result=buildList{
                    if(backupResult.isNotEmpty())add(backupResult)
                    if(queued)add("Text queued · check chat for delivery")
                    if(failures.isNotEmpty())add("Failed · "+failures.joinToString())
                    if(isEmpty())add("Completed")
                }.joinToString(" · ")
                if(failures.isNotEmpty())NotificationEngine.post(ctx,"failed-"+job.id,"Automation needs attention",
                    "Check Automations for details",NotificationEngine.CH_SYSTEM)
                try{prefs.updateAutomation(owner){it.logged(job.title,failures.isEmpty(),result)}}
                catch(e:CancellationException){throw e}
                catch(_:Exception){ /* Per-job status is also retained below. */ }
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
