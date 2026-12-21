package app.orubus.exwa.features

import org.json.JSONArray
import org.json.JSONObject

/** Device-local recovery points for non-sending automations. Restoring a
 * backup never resurrects an approval, an enabled flag or a queued text. */
internal data class AutomationBackup private constructor(
    val created: Long,
    val ledger: WorkflowLedger,
    val schedules: List<LocalJob>
) {
    init {
        require(created > 0 && ledger.owner.isNotBlank() && ledger.runs.isEmpty())
        require(ledger.rules.all { !it.enabled && it.trigger != "contact" && WorkflowPolicy.valid(it) })
        require(schedules.size <= 24 && schedules.distinctBy { it.id }.size == schedules.size)
        require(schedules.all { !it.enabled && !it.backup && it.recipient.isEmpty() &&
            it.body.isEmpty() && it.last.isEmpty() && it.id.isNotBlank() })
        require(ledger.rules.isNotEmpty() || schedules.isNotEmpty())
    }

    fun encode(): JSONObject = JSONObject().put("v", 1).put("created", created)
        .put("ledger", JSONObject(ledger.encode()))
        .put("schedules", JSONArray().also { list -> schedules.forEach { list.put(it.encode()) } })

    fun missingRules(current: WorkflowLedger): List<FeatureStore.Workflow> {
        require(current.owner == ledger.owner)
        return ledger.rules.filter { old -> current.rules.none { it.id == old.id } }
    }

    fun missingSchedules(current: List<LocalJob>) =
        schedules.filter { old -> current.none { it.id == old.id } }

    // Advancing a recurring job by whole intervals is not a policy change.
    private fun scheduleIdentity() = schedules.map {
        if (it.every == 0) it else it.copy(due = 1L + it.due % (it.every * 60_000L))
    }

    /** Keep the three most recent distinct configurations, even if an hourly
     * task runs unchanged for days. Never replace an older backup with nothing. */
    fun prepend(previous: List<AutomationBackup>): List<AutomationBackup> {
        require(previous.all { it.ledger.owner == ledger.owner })
        return listOf(this) + previous.filterNot {
            it.ledger == ledger && it.scheduleIdentity() == scheduleIdentity()
        }.take(2)
    }

    companion object {
        fun capture(now: Long, ledger: WorkflowLedger, jobs: List<LocalJob>): AutomationBackup? {
            val rules = ledger.rules.filterNot { it.trigger == "contact" }.map { it.copy(enabled = false) }
            val schedules = jobs.filter { !it.backup && it.recipient.isEmpty() }
                .map { it.copy(enabled = false, last = "") }
            if (rules.isEmpty() && schedules.isEmpty()) return null
            return AutomationBackup(now, WorkflowLedger(ledger.owner).reviewed(emptyList(), rules), schedules)
        }

        fun decode(owner: String, data: JSONObject): AutomationBackup {
            require(data.getInt("v") == 1)
            val list = data.getJSONArray("schedules")
            require(list.length() <= 24)
            return AutomationBackup(data.getLong("created"),
                WorkflowLedger.decode(owner, data.getJSONObject("ledger").toString()),
                List(list.length()) { LocalJob.decode(list.getJSONObject(it)) })
        }
    }
}
