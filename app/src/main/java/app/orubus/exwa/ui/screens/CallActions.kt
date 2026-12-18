package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.CoreBus
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.orubus.exwa.data.Chat
import kotlinx.coroutines.*

internal fun verifiedCallId(values:List<Pair<Long,String>>,phone:String):Long? {
    val digits=phone.removePrefix("+")
    if(digits.length !in 7..15 || digits.any { it !in '0'..'9' }) return null
    return values.filter { it.second=="$digits@s.whatsapp.net" || it.second=="+$digits" ||
        it.second==digits }.map{it.first}.distinct().singleOrNull()
}

@Composable
internal fun CallActions(chat:Chat?,picked:()->Unit={}) {
    if(chat==null || chat.isGroup || chat.localMatch || !app.orubus.exwa.call.CallWire.direct(chat.id))return
    Row {
        IconButton(onClick={picked();CallLaunch.start(chat,false)}){Icon(Icons.Filled.Phone,"Voice call")}
        IconButton(onClick={picked();CallLaunch.start(chat,true)}){Icon(Icons.Filled.Videocam,"Video call")}
    }
}

@Composable
internal fun CallPicker(contacts:List<Chat>) {
    var show by remember {mutableStateOf(false)}
    var search by remember {mutableStateOf("")}
    TextButton(onClick={show=true}) {Text("New voice or video call")}
    if(!show)return
    val choices=contacts.filter { !it.isGroup && !it.localMatch && app.orubus.exwa.call.CallWire.direct(it.id) &&
        (it.name.contains(search,true) || it.phone.orEmpty().contains(search)) }.distinctBy {it.id}
    AlertDialog(onDismissRequest={show=false},title={Text("Call in exwa")},text={
        Column {
            OutlinedTextField(search,{search=it.take(80)},singleLine=true,label={Text("Search names or numbers")})
            LazyColumn(Modifier.heightIn(max=380.dp)) {
                if(choices.isEmpty()) item { Text("No matching verified phone numbers.") }
                items(choices,key={it.id}) {c->
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)){
                            Text(c.name,maxLines=2)
                            Text(c.phone.orEmpty(),style=MaterialTheme.typography.labelSmall)
                        }
                        CallActions(c){show=false}
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick={show=false;search=""}){Text("Done")}})
}

// Show a card only after the engine's notification privacy checks succeeded.
@Composable
internal fun IncomingCallCard() {
    val ctx=LocalContext.current
    val nm=ctx.getSystemService(android.app.NotificationManager::class.java)?:return
    var active by remember {mutableStateOf<Pair<String,Boolean>?>(null)}
    LaunchedEffect(Unit){
        CoreBus.events.collect { ev->
            if(ev.optString("event")!="call.alert")return@collect
            val data=ev.optJSONObject("data")?:return@collect
            val id="call-"+data.optString("id")
            if(!data.optBoolean("ringing")) {
                if(active?.first==id)active=null
            } else active=id to data.optBoolean("video")
        }
    }
    val (id,video)=active?:return
    var visible by remember(id){mutableStateOf(false)}
    LaunchedEffect(id){
        repeat(90){i->
            val posted=withContext(Dispatchers.IO){runCatching{nm.activeNotifications.any {it.tag==app.orubus.exwa.Accounts.scoped(id)}}.getOrDefault(false)}
            if(posted)visible=true
            else if(visible || i>4){active=null;return@LaunchedEffect}
            delay(500)
        }
        active=null
    }
    if(visible)AlertDialog(onDismissRequest={active=null},
        icon={Icon(if(video)Icons.Filled.Videocam else Icons.Filled.Phone,null)},
        title={Text(if(video)"Incoming video call" else "Incoming voice call")},
        text={Text("Open WhatsApp to answer or decline. Dismissing this card keeps the call ringing.")},
        confirmButton={TextButton(onClick={
            runCatching {ctx.startActivity(requireNotNull(ctx.packageManager.getLaunchIntentForPackage("com.whatsapp")));active=null}
                .onFailure{ctx.notice("Open WhatsApp to answer.")}
        }){Text("Open WhatsApp")}},
        dismissButton={TextButton(onClick={active=null}){Text("Dismiss")}})
}
