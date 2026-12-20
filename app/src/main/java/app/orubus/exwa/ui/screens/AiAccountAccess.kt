package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.features.FeatureScreen
import app.orubus.exwa.ui.components.Avatar
import kotlinx.coroutines.*

@Composable
internal fun AiAccountAccess(prefs: ExwaPrefs, name: String, photo: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles by produceState(emptyList<Accounts.Profile>()) {
        value = withContext(Dispatchers.IO) { Accounts.profiles(ctx) }
    }
    val authorized by prefs.aiReplies.collectAsStateWithLifecycle(initialValue = false)
    val enabled by prefs.aiEnabled.collectAsStateWithLifecycle(initialValue = false)
    val audit by prefs.aiAudit.collectAsStateWithLifecycle(initialValue = emptyList())
    var consent by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun grant(allow: Boolean) {
        saving = true
        scope.launch {
            try { prefs.authorizeReplies(allow) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { ctx.notice("Couldn’t change access. Check your link and AI settings.") }
            finally { saving = false }
        }
    }
    FeatureScreen("AI account access", back) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Review each account separately. Only chats with an enabled Orubus rewrite rule qualify.")
            profiles.sortedByDescending { it.number == Accounts.slot }.forEach { profile ->
                val active = profile.number == Accounts.slot
                val title = if (active && name.isNotBlank()) name else "Account " + profile.number
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(title, 42.dp, imageUrl = if (active) photo else "")
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(title)
                            Text("•••• " + profile.last, style = MaterialTheme.typography.bodySmall)
                        }
                        if (active) {
                            Checkbox(checked = authorized, enabled = !saving && (authorized || (profile.linked && enabled)),
                                onCheckedChange = { if (it) consent = true else grant(false) })
                        } else TextButton(onClick = { Accounts.switch(ctx, profile.number) }) { Text("Switch") }
                    }
                }
            }
            Text(when {
                !enabled -> "Enable Orubus in AI settings before granting access."
                authorized -> "AI replies authorized. Uncheck to revoke immediately for future requests."
                else -> "AI replies paused. Manual AI chat and plain reply templates are independent."
            })
            Text("Recent permission and reply events", style = MaterialTheme.typography.titleMedium)
            if (audit.isEmpty()) Text("No events yet.")
            audit.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.navigationBarsPadding())
        }
    }
    if (consent) AlertDialog(onDismissRequest = { consent = false },
        title = { Text("Allow automatic AI replies?") },
        text = { Text("An exact keyword match sends the saved template to the Orubus server for rewriting. EXWA can send the result automatically in that chat. Incoming text stays on this phone. Existing rewrite rules will also resume.") },
        confirmButton = { TextButton(onClick = { consent = false; grant(true) }) { Text("Allow replies") } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text("Cancel") } })
}
