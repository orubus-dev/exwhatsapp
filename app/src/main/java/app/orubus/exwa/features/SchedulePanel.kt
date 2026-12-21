package app.orubus.exwa.features

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import app.orubus.exwa.call.CallWire
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.Chat
import app.orubus.exwa.exwaActivity
import app.orubus.exwa.ui.screens.AiTask
import app.orubus.exwa.ui.screens.OrubusPlugin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable
internal fun SchedulePanel(ledger:WorkflowLedger) {
    val owner=ledger.owner
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf(emptyList<LocalJob>()) }
    var editing by remember { mutableStateOf<LocalJob?>(null) }
    var removing by remember { mutableStateOf<LocalJob?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var linked by remember { mutableStateOf(false) }

    suspend fun refresh(manual: String? = null, fire: Boolean = manual == null, change: (List<LocalJob>) -> List<LocalJob> = { it }) {
        if (busy) return
        busy = true
        try {
            linked = withContext(Dispatchers.IO) {
                Accounts.profiles(app).any { it.number == Accounts.slot && it.linked && it.fingerprint==owner }
            }
            check(linked)
            jobs = LocalJobs.update(app, change, manual, fire = fire,expectedOwner=owner)
            editing = null
            status = ""
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = if (linked) "Couldn’t confirm this schedule. Reopen Automations to check." else "Link this account to schedule jobs."
        } finally { busy = false }
    }
    LaunchedEffect(Unit) { refresh() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("On this phone", style = MaterialTheme.typography.titleMedium)
        Text("Android may delay a reminder while idle. Missed repeats run once when the phone wakes.",
            style = MaterialTheme.typography.bodySmall)
        if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.error)
        jobs.forEach { job ->
            val timing = when {
                !job.enabled -> "Inactive"
                else -> FeatureStore.fmtTime(job.due)
            }
            val details = listOfNotNull(timing, if (job.every == 0) "Once" else "Every ${job.every} min",
                job.theme.ifEmpty { null }, if(job.backup) "Local backup" else null, if(job.recipient.isNotEmpty()) "Scheduled text" else null, if (job.notifyUser) "Reminder" else null).joinToString(" · ")
            FeatureRow(job.title, details + if (job.last.isBlank()) "" else "\n" + job.last)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = !busy, onClick = { editing = job }) { Text("Edit") }
                if(job.recipient.isEmpty() || job.last.isBlank())TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        refresh { list -> list.map {
                            if (it.id != job.id) it else {
                                check(it==job)
                                it.copy(enabled=!it.enabled,due=if(!it.enabled)maxOf(it.due,System.currentTimeMillis()+60000)else it.due)
                            }
                        } }
                    }
                }) { Text(if (job.enabled) "Pause" else "Resume") }
                if(job.recipient.isEmpty())TextButton(enabled = !busy, onClick = { scope.launch { refresh(job.id) } }) { Text("Run now") }
                TextButton(enabled = !busy, onClick = { removing = job }) { Text("Delete") }
            }
        }
        if (editing == null) {
            if(jobs.isNotEmpty())ScheduleCommands(jobs,busy){command->
                val job=command.job
                when(command.verb){
                    "edit"->editing=job
                    "delete"->removing=job
                    "run"->scope.launch{refresh(job.id)}
                    "pause","resume"->scope.launch{
                        refresh{list->
                            check(job in list)
                            list.map{if(it!=job)it else it.copy(enabled=command.verb=="resume",
                                due=if(command.verb=="resume")maxOf(job.due,System.currentTimeMillis()+60000)else job.due)}
                        }
                    }
                }
            }
            OutlinedButton(enabled = linked && !busy && jobs.size < 24, onClick = {
                editing = LocalJob(title = "Reminder", due = System.currentTimeMillis()+3600000)
            }) { Text("New schedule") }
            BackupPanel(ledger, jobs, busy || !linked) { refresh(fire = false) }
        }
        editing?.let { base ->
            key(base.id) {
                var title by remember { mutableStateOf(base.title) }
                var delay by remember { mutableStateOf(maxOf(1L, (base.due-System.currentTimeMillis()+59999)/60000).toString()) }
                var repeat by remember { mutableStateOf(base.every.toString()) }
                var theme by remember { mutableStateOf(base.theme) }
                var alert by remember { mutableStateOf(base.notifyUser) }
                var backup by remember { mutableStateOf(base.backup) }
                var recipient by remember { mutableStateOf(base.recipient) }
                var message by remember { mutableStateOf(base.body) }
                var sendText by remember { mutableStateOf(recipient.isNotEmpty()) }
                var query by remember { mutableStateOf("") }
                var choices by remember { mutableStateOf<List<Chat>?>(null) }
                var confirmation by remember { mutableStateOf<LocalJob?>(null) }
                LaunchedEffect(sendText) {
                    if(sendText) choices=runCatching {
                        val prefs=ExwaPrefs(app)
                        val opts=prefs.options.first()
                        val skip=requireNotNull(opts.privateAuthors(prefs.vaultChats.first()){
                            prefs.localMatches.first()+prefs.phoneAliases.first()
                        })
                        HistoryReader(app).chats().filter{ c ->
                            !c.localMatch && CallWire.direct(c.id) &&
                                HistoryReader.base(c.id) !in skip && !opts.concealed(c.id) && !opts.on("private",c.id)
                        }
                    }.getOrDefault(emptyList())
                }
                var request by remember { mutableStateOf("") }
                var planning by remember { mutableStateOf(false) }
                val editorScope = rememberCoroutineScope()
                FeatureInput(request, { request = it.take(400) }, "Try “Dark mode in 30 minutes”")
                Text("Only your instruction goes to the AI provider. Review the draft before saving.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = request.isNotBlank() && !planning, onClick = {
                    planning = true
                    editorScope.launch {
                        try {
                            val prefs = ExwaPrefs(app)
                            val opts = prefs.options.first()
                            if (!prefs.aiEnabled.first() || !opts.on("guestRoute",default=true) || !opts.on("deviceAI",default=true) || !opts.on("deviceNotice")) {
                                status = "Enable the device plugin and open Orubus to review its data notice first."
                                return@launch
                            }
                            val prompt = """Draft a reminder, theme change or local automation backup. Return only JSON.
                                title (short string), minutes (integer delay from now, 1 to 525600), repeat (0 once or 15 to 525600 minutes),
                                theme (empty string, light, dark or system), notify (boolean), backup (boolean, default false).
                                Backup means reminders, themes and message rules only, at most hourly. No chat or cloud backups.
                                Return {} for unsupported tasks. No other fields.
                                Local time is ${java.util.Date()}. Request: $request"""
                            val answer = OrubusPlugin.ask(requireNotNull(context.exwaActivity()), AiTask.Chat, prompt, "", null)
                            val now = System.currentTimeMillis()
                            val draft = LocalJob.proposal(answer.text, now)
                            title = draft.title
                            delay = ((draft.due-now)/60000).toString()
                            repeat = draft.every.toString()
                            theme = draft.theme
                            alert = draft.notifyUser
                            // An assistant-generated reminder can never inherit a text recipient.
                            sendText=false;recipient="";message="";backup=draft.backup;confirmation=null
                            status = ""
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = "No usable draft. Enter the details below or try a simpler reminder."
                        } finally { planning = false }
                    }
                }) { Text(if (planning) "Drafting…" else "Draft with Orubus") }
                FeatureInput(title, { title = it.take(100) }, "Name or reminder text")
                Text("Start in minutes · up to one year")
                FeatureInput(delay, { delay = it.take(6) }, "Minutes", true)
                FeatureToggle("Schedule a text", "One time only · expires one hour after the scheduled time", sendText) {
                    sendText=it
                    if(it){repeat="0";backup=false}
                }
                val target=choices?.firstOrNull{it.id==recipient}
                if(sendText){
                    if(choices==null)Text("Loading conversations…")
                    else if(choices.isNullOrEmpty())Text("No eligible conversations available")
                    else if(target==null){
                        FeatureInput(query,{query=it.take(80)},"Find a conversation")
                        choices.orEmpty().filter{it.name.contains(query,true) || it.phone?.contains(query)==true}.take(5).forEach { c ->
                            TextButton(onClick={recipient=c.id}) { Text(c.name+"  "+c.phone.orEmpty()) }
                        }
                    } else TextButton(onClick={recipient="";query=""}){Text("To "+target.name+"  ·  Change")}
                    FeatureInput(message, {message=it.take(2000)}, "Message")
                    Text("Review delivery in the chat. After queueing, deleting a schedule will not recall the message.",
                        style=MaterialTheme.typography.bodySmall)
                } else {
                    FeatureToggle("Back up automations", "Save rules, reminders and themes on this phone. Excludes texts, contact rules and chats.", backup) {
                        backup=it
                        if(it && (repeat.toIntOrNull() ?: 0) in 1..59)repeat="60"
                    }
                    Text("Repeat every · 0 for once, otherwise at least "+(if(backup)"60" else "15")+" minutes")
                    FeatureInput(repeat, { repeat = it.take(6) }, "Minutes", true)
                }
                FeatureToggle("Show reminder", "Uses the EXWA system notification channel", alert) { alert = it }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("", "dark", "light", "system").forEach { mode ->
                        FilterChip(theme == mode, { theme = mode }, { Text(mode.ifBlank { "Keep theme" }) })
                    }
                }
                val draft = runCatching {
                    require(delay.toInt() in 1..525600)
                    base.copy(title = title.trim(), due = System.currentTimeMillis()+delay.toLong()*60000,
                        every = if(sendText)0 else repeat.toInt(), notifyUser = alert, theme = theme, enabled = true, last = "",
                        recipient = if(sendText)requireNotNull(target).id else "",body = if(sendText)message.trim() else "",
                        backup = backup && !sendText)
                }.getOrNull()
                val original = remember(base.id) { jobs.singleOrNull { it.id == base.id } }
                fun save(job: LocalJob) {
                    scope.launch { refresh { list ->
                        check(list.singleOrNull { it.id == base.id } == original)
                        list.filterNot { it.id == base.id } + job
                    } }
                }
                Row {
                    Button(enabled = draft != null && !busy && !planning, onClick = {
                        val approved = draft?.copy(due = System.currentTimeMillis()+delay.toLong()*60000) ?: return@Button
                        if(sendText || approved.backup)confirmation=approved else save(approved)
                    }) { Text(when { sendText -> "Review text"; backup -> "Review backup"; else -> "Save and enable" }) }
                    confirmation?.let { pending ->
                        AlertDialog(onDismissRequest={confirmation=null},
                            title={Text(if(pending.backup)"Schedule local backup?" else "Schedule one text?")},
                            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                                if(pending.backup){
                                    Text("Keep three encrypted versions of rules, reminders and themes on this phone. No conversations or scheduled texts.")
                                    Text(if(pending.every==0)"Once" else "Every ${pending.every} minutes")
                                } else {
                                    Text("To "+target?.name.orEmpty()+"  "+target?.phone.orEmpty())
                                    Text(pending.body)
                                }
                                Text(FeatureStore.fmtTime(pending.due))
                                if(pending.theme.isNotEmpty())Text("Theme · "+pending.theme)
                                if(pending.notifyUser)Text("Reminder · "+pending.title)
                            }},
                            confirmButton={TextButton(enabled=!busy && (pending.backup || pending.recipient==target?.id),onClick={
                                if(pending.due<=System.currentTimeMillis()){
                                    confirmation=null;status="That time has passed. Review the new time before scheduling."
                                    return@TextButton
                                }
                                confirmation=null
                                save(pending)
                            }){Text("Schedule")}},
                            dismissButton={TextButton(onClick={confirmation=null}){Text("Back")}})
                    }
                    TextButton(onClick = { editing = null; status = "" }) { Text("Cancel") }
                }
            }
        }
        HorizontalDivider()
    }
    removing?.let { job ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Delete schedule?") },
            text = { Text(job.title) }, dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = {
                removing = null
                scope.launch { refresh { list -> list.filterNot { it.id == job.id } } }
            }) { Text("Delete") } })
    }
}
