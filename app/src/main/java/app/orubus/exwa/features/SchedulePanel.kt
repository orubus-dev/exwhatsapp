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
internal fun SchedulePanel(refreshLogs: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf(emptyList<LocalJob>()) }
    var editing by remember { mutableStateOf<LocalJob?>(null) }
    var removing by remember { mutableStateOf<LocalJob?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var linked by remember { mutableStateOf(false) }

    suspend fun refresh(manual: String? = null, change: (List<LocalJob>) -> List<LocalJob> = { it }) {
        if (busy) return
        busy = true
        try {
            linked = withContext(Dispatchers.IO) {
                Accounts.profiles(app).any { it.number == Accounts.slot && it.linked }
            }
            check(linked)
            jobs = LocalJobs.update(app, change, manual, fire = manual == null)
            refreshLogs()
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
                job.theme.ifEmpty { null }, if(job.recipient.isNotEmpty()) "Scheduled text" else null, if (job.notifyUser) "Reminder" else null).joinToString(" · ")
            FeatureRow(job.title, details + if (job.last.isBlank()) "" else "\n" + job.last)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = !busy, onClick = { editing = job }) { Text("Edit") }
                if(job.recipient.isEmpty() || job.last.isBlank())TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        refresh { list -> list.map {
                            if (it.id != job.id) it else it.copy(enabled = !it.enabled,
                                due = if (!it.enabled) maxOf(it.due, System.currentTimeMillis()+60000) else it.due)
                        } }
                    }
                }) { Text(if (job.enabled) "Pause" else "Resume") }
                if(job.recipient.isEmpty())TextButton(enabled = !busy, onClick = { scope.launch { refresh(job.id) } }) { Text("Run now") }
                TextButton(enabled = !busy, onClick = { removing = job }) { Text("Delete") }
            }
        }
        if (editing == null) {
            OutlinedButton(enabled = linked && !busy && jobs.size < 24, onClick = {
                editing = LocalJob(title = "Reminder", due = System.currentTimeMillis()+3600000)
            }) { Text("New schedule") }
        }
        editing?.let { base ->
            key(base.id) {
                var title by remember { mutableStateOf(base.title) }
                var delay by remember { mutableStateOf(maxOf(1L, (base.due-System.currentTimeMillis()+59999)/60000).toString()) }
                var repeat by remember { mutableStateOf(base.every.toString()) }
                var theme by remember { mutableStateOf(base.theme) }
                var alert by remember { mutableStateOf(base.notifyUser) }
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
                        val hidden=org.json.JSONArray(prefs.vaultChats.first())
                        val skip=(0 until hidden.length()).map{HistoryReader.base(hidden.getString(it))}.toSet()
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
                            val prompt = """Plan a local reminder or theme change. Return just JSON with these five fields.
                                title (short string), minutes (integer delay from now, 1 to 525600), repeat (0 once or 15 to 525600 minutes),
                                theme (empty string, light, dark or system), notify (boolean). No other actions. If unsupported return {}.
                                Local time is ${java.util.Date()}. Request: $request"""
                            val answer = OrubusPlugin.ask(requireNotNull(context.exwaActivity()), AiTask.Chat, prompt, "", null)
                            val now = System.currentTimeMillis()
                            val draft = LocalJob.proposal(answer.text, now)
                            title = draft.title
                            delay = ((draft.due-now)/60000).toString()
                            repeat = draft.every.toString()
                            theme = draft.theme
                            alert = draft.notifyUser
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
                    if(it)repeat="0"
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
                    Text("Repeat every · 0 for once, otherwise at least 15 minutes")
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
                        recipient = if(sendText)requireNotNull(target).id else "",body = if(sendText)message.trim() else "")
                }.getOrNull()
                Row {
                    Button(enabled = draft != null && !busy && !planning, onClick = {
                        val approved = draft?.copy(due = System.currentTimeMillis()+delay.toLong()*60000) ?: return@Button
                        if(sendText)confirmation=approved
                        else scope.launch { refresh { list -> list.filterNot { it.id == base.id } + approved } }
                    }) { Text(if(sendText)"Review text" else "Save and enable") }
                    confirmation?.let { pending ->
                        AlertDialog(onDismissRequest={confirmation=null},title={Text("Schedule one text?")},
                            text={Text("To "+target?.name.orEmpty()+"  "+target?.phone.orEmpty()+"\n"+
                                FeatureStore.fmtTime(pending.due)+"\n\n"+pending.body)},
                            confirmButton={TextButton(enabled=!busy && pending.recipient==target?.id,onClick={
                                confirmation=null
                                scope.launch { refresh { list -> list.filterNot{it.id==base.id}+pending } }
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
