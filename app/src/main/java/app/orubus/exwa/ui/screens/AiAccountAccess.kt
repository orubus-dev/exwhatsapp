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
import kotlinx.coroutines.flow.catch

@Composable
internal fun AiAccountAccess(prefs: ExwaPrefs, name: String, photo: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles by produceState(emptyList<Accounts.Profile>()) {
        value = withContext(Dispatchers.IO) { Accounts.profiles(ctx) }
    }
    var consent by remember { mutableStateOf<Accounts.Profile?>(null) }
    var reviewOnly by remember{mutableStateOf(true)}
    var saving by remember { mutableStateOf(false) }
    var activity by remember { mutableIntStateOf(Accounts.slot) }
    fun grant(profile:Accounts.Profile,allow:Boolean) {
        saving = true
        scope.launch {
            try {
                prefs.setAccountAccess(profile,allow,reviewOnly)
                activity=profile.number
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { ctx.notice("Couldn’t change access. Check the account link, lock and AI settings.") }
            finally { saving=false }
        }
    }
    FeatureScreen("AI account access", back) {
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("Choose which accounts can use Orubus for automatic replies. Only enabled chat rules apply.")
            profiles.sortedByDescending{it.number==Accounts.slot}.forEach { profile ->
                key(profile.number,profile.fingerprint){
                    val access by remember(profile){prefs.access(profile).catch{emit(null)}}
                        .collectAsStateWithLifecycle(initialValue=null)
                    val active=profile.number==Accounts.slot
                    val title=(if(active)name else access?.title.orEmpty()).ifBlank{"Account "+profile.number}
                    val image=if(active)photo else access?.photo.orEmpty()
                    val state=access
                    Surface(shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                            Avatar(title,42.dp,imageUrl=image)
                            Column(Modifier.weight(1f).padding(horizontal=10.dp)){
                                Text(title)
                                Text("•••• "+profile.last,style=MaterialTheme.typography.bodySmall)
                                if(state!=null){
                                    if(state.approved)Text(if(state.reviewOnly)"Approval required" else "Uses chat settings",
                                        style=MaterialTheme.typography.bodySmall)
                                    TextButton(onClick={activity=profile.number}){Text("History")}
                                    if(state.approved)TextButton(enabled=!saving,onClick={
                                        reviewOnly=state.reviewOnly;consent=profile
                                    }){Text("Reply permissions")}
                                }
                            }
                            if(state!=null){
                                Checkbox(checked=state.approved,enabled=!saving && (state.approved || state.enabled),
                                    onCheckedChange={if(it){reviewOnly=true;consent=profile}else grant(profile,false)})
                            }else if(!active)TextButton(onClick={Accounts.switch(ctx,profile.number)}){Text("Switch")}
                        }
                    }
                    if(state!=null && !state.enabled)Text("Enable Orubus in this account’s settings to grant access.")
                    if(activity==profile.number && state!=null){
                        Text("Recent activity",style=MaterialTheme.typography.titleMedium)
                        if(state.history.isEmpty())Text("No events yet.")
                        state.history.forEach{Text(it,style=MaterialTheme.typography.bodyMedium)}
                    }
                }
            }
            Text("Uncheck to revoke future AI replies. Manual chats and plain templates are independent.")
            Spacer(Modifier.navigationBarsPadding())
        }
    }
    consent?.let { profile ->
        AlertDialog(onDismissRequest={consent=null},
            title={Text("Allow AI replies for •••• "+profile.last+"?")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("An exact match sends only the saved template to Orubus for rewriting. Incoming message text stays on this phone.")
                Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(checked=reviewOnly,onCheckedChange={reviewOnly=it})
                    Text("Require approval for every AI reply")
                }
                Text(if(reviewOnly)"Suggestions wait in the chat until you review them."
                    else "Chat rules can send replies automatically. Existing rules will resume.")
            }},
            confirmButton={TextButton(onClick={consent=null; grant(profile,true)}){Text("Save and allow")}},
            dismissButton={TextButton(onClick={consent=null}){Text("Cancel")}})
    }
}
