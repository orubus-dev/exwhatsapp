package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
        IconButton(modifier=Modifier.size(if(LocalIos.current && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<345)34.dp else if(LocalIos.current)40.dp else 42.dp),onClick={picked();CallLaunch.start(chat,true)}){LineSymbol("video",MaterialTheme.colorScheme.onSurface,"Video call")}
        IconButton(modifier=Modifier.size(if(LocalIos.current && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<345)34.dp else if(LocalIos.current)40.dp else 42.dp),onClick={picked();CallLaunch.start(chat,false)}){LineSymbol("Calls",MaterialTheme.colorScheme.onSurface,"Voice call",modifier=Modifier.size(21.dp))}
    }
}

@Composable
internal fun CallPicker(contacts:List<Chat>) {
    var show by remember {mutableStateOf(false)}
    var search by remember {mutableStateOf("")}
    var favorites by remember{mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=6.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        listOf("Call" to Icons.Filled.AddIcCall,"Favorites" to Icons.Filled.FavoriteBorder).forEachIndexed {index,entry->
            Column(Modifier.clip(RoundedCornerShape(15.dp)).clickable{search="";favorites=index==1;show=true}
                .widthIn(min=74.dp).padding(5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Icon(entry.second,null,Modifier.size(48.dp).background(app.orubus.exwa.ui.theme.LocalPal.current.pill,CircleShape).padding(12.dp))
                Text(entry.first,fontSize=13.sp)
            }
        }
        contacts.filter{it.favorite && !it.isGroup && !it.localMatch && app.orubus.exwa.call.CallWire.direct(it.id)}.take(8).forEach {c->
            Column(Modifier.width(82.dp).clip(RoundedCornerShape(14.dp)).clickable{search=c.name;favorites=true;show=true}.padding(5.dp),
                horizontalAlignment=Alignment.CenterHorizontally){
                app.orubus.exwa.ui.components.ChatAvatar(c,48.dp)
                Text(c.name,fontSize=13.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
    if(!show)return
    val choices=contacts.filter { (!favorites||it.favorite) && !it.isGroup && !it.localMatch && app.orubus.exwa.call.CallWire.direct(it.id) &&
        (it.name.contains(search,true) || it.phone.orEmpty().contains(search)) }.distinctBy {it.id}
    AlertDialog(onDismissRequest={show=false},title={Text(if(favorites)"Favorites" else "Call in exwa")},text={
        Column {
            Text("Choose a person to review call options.",fontSize=14.sp)
            OutlinedTextField(search,{search=it.take(80)},singleLine=true,label={Text("Search names or numbers")})
            LazyColumn(Modifier.heightIn(max=380.dp)) {
                if(choices.isEmpty()) item { Text(if(favorites && search.isEmpty())"Add a person to Favorites from the Chats menu." else "No matching verified phone numbers.") }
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
            if(data.optBoolean("native"))return@collect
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
        text={Text("This call type can’t be answered on this linked device.")},
        confirmButton={},
        dismissButton={TextButton(onClick={active=null}){Text("Dismiss")}})
}
