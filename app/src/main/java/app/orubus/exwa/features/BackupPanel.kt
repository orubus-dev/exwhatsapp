package app.orubus.exwa.features

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.features.LocalJobs.Recovery
import app.orubus.exwa.glass.LiquidAlertDialog
import kotlinx.coroutines.*

private data class RestoreReview(val action: Recovery, val copy: AutomationBackup, val ids: Set<String>)

@Composable
internal fun BackupPanel(ledger: WorkflowLedger, jobs: List<LocalJob>, disabled: Boolean, sync: suspend () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val owner = ledger.owner
    var expanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var copies by remember { mutableStateOf<List<AutomationBackup>?>(null) }
    var review by remember { mutableStateOf<RestoreReview?>(null) }
    var feedback by remember { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) }

    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide local backups" else "Local automation backups")
    }
    if (!expanded) return
    LaunchedEffect(owner, ledger.runs.firstOrNull()?.id, version) {
        copies = try {
            withContext(Dispatchers.IO) { FeatureStore(context).backups(owner) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            feedback = "Couldn’t read encrypted backups. Unlock this phone and try again."
            null
        }
    }
    fun apply(action: Recovery, pending: RestoreReview? = null) {
        if (loading || disabled) return
        review = null
        loading = true
        scope.launch {
            try {
                feedback = LocalJobs.recover(context, owner, action, pending?.copy, pending?.ids.orEmpty())
                if (action == Recovery.SCHEDULES) sync()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { feedback = "Couldn’t confirm the change. Check the account, backup and available slots." }
            finally { version++; loading = false }
        }
    }
    Text("Keep three encrypted versions on this phone. Includes reminders, themes and message rules. Excludes contact rules, texts, backup tasks, activity logs and chats.",
        style = MaterialTheme.typography.bodySmall)
    if (feedback.isNotEmpty()) Text(feedback, style = MaterialTheme.typography.bodyMedium)
    val ready = !loading && !disabled && copies != null
    OutlinedButton(onClick = { apply(Recovery.SAVE) }, enabled = ready) { Text("Back up now") }
    if (copies?.isEmpty() == true) Text("No local backups yet.")
    copies.orEmpty().forEach { copy ->
        val rules = copy.missingRules(ledger).map { it.id }.toSet()
        val tasks = copy.missingSchedules(jobs).map { it.id }.toSet()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(FeatureStore.fmtTime(copy.created), style = MaterialTheme.typography.titleSmall)
            Text("Rules · ${copy.ledger.rules.size}    Schedules · ${copy.schedules.size}", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (rules.isNotEmpty()) TextButton(enabled = ready, onClick = {
                    review = RestoreReview(Recovery.RULES, copy, rules)
                }) { Text("Recover rules (${rules.size})") }
                if (tasks.isNotEmpty()) TextButton(enabled = ready, onClick = {
                    review = RestoreReview(Recovery.SCHEDULES, copy, tasks)
                }) { Text("Recover schedules (${tasks.size})") }
                TextButton(enabled = ready, onClick = {
                    review = RestoreReview(Recovery.DELETE, copy, emptySet())
                }) { Text("Delete backup", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    review?.let { pending ->
        val delete = pending.action == Recovery.DELETE
        val names = if (pending.action == Recovery.RULES) pending.copy.ledger.rules
            .filter { it.id in pending.ids }.map { it.name }
        else pending.copy.schedules.filter { it.id in pending.ids }.map { it.title }
        LiquidAlertDialog(onDismissRequest = { review = null },
            title = { Text(if (delete) "Delete this backup?" else "Recover ${names.size} paused items?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(FeatureStore.fmtTime(pending.copy.created))
                    if (delete) Text("Current rules and schedules will stay unchanged.")
                    else {
                        Text(names.take(4).joinToString("\n") + if (names.size > 4) "\n+ ${names.size - 4} more" else "")
                        Text("Only missing items will be added. Review each one before resuming it.")
                    }
                }
            },
            confirmButton = { TextButton(enabled = ready, onClick = { apply(pending.action, pending) }) {
                Text(if (delete) "Delete" else "Recover paused")
            } },
            dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } })
    }
}
