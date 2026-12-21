package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.components.FilterChips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun callDetail(call: Message):String {
    if(call.body in listOf("exwa video","exwa voice"))return " · "+call.body
    if(!call.id.startsWith("native-call-"))return ""
    val meta=runCatching{JSONObject(call.meta)}.getOrNull() ?:return ""
    val medium=if(meta.optBoolean("video"))"Video" else "Voice"
    val seconds=meta.optLong("durationSeconds",-1)
    return " · "+medium+if(seconds>=0)" · %d:%02d".format(seconds/60,seconds%60) else ""
}

@Composable
fun CallsScreen(contacts:List<app.orubus.exwa.data.Chat>,options:app.orubus.exwa.data.ExwaPrefs.Options,onSettings: () -> Unit,vault:String?) {
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var calls by remember { mutableStateOf(listOf<Message>()) }

    val ctx=androidx.compose.ui.platform.LocalContext.current
    val history=remember(ctx){app.orubus.exwa.data.HistoryReader(ctx)}
    // real call log — every WhatsApp call that reaches the session lands
    // here from the core (message kind = call)
    var retry by remember {mutableStateOf(0)}
    var loading by remember {mutableStateOf(true)}
    var failed by remember {mutableStateOf(false)}
    LaunchedEffect(retry) {
        loading=true
        failed=false
        suspend fun refresh() {
            try {
                val cached=history.cachedCalls()
                val direct=history.directLog()
                calls=(direct+cached).distinctBy{it.chatId to it.id}.sortedByDescending{it.ts}
                failed=false
            }catch(_:android.database.sqlite.SQLiteException){failed=true}
        }
        refresh()
        loading=false
        CoreBus.events.collect { ev ->
            if(ev.optString("event") in setOf("socket.opened","history.progress"))refresh()
            if(ev.optString("event")=="message.update" && ev.optJSONObject("data")?.optString("kind")=="call")refresh()
            if (ev.optString("event") == "message.new") {
                val data = ev.optJSONObject("data") ?: return@collect
                if(data.optString("body").startsWith(app.orubus.exwa.call.CallWire.PREFIX))refresh()
                if (data.optString("kind") == "call") {
                    calls = (listOf(Json.eventToMessage(data)) + calls).distinctBy {it.chatId to it.id}
                }
            }
        }
    }

    // Reclassify unanswered offers even when the peer never sends an end.
    val ringing=calls.filter{it.meta.contains("\"callResult\":\"ringing\"")}.minOfOrNull{it.ts}
    LaunchedEffect(ringing){
        if(ringing!=null){
            kotlinx.coroutines.delay((ringing+75000L-System.currentTimeMillis()).coerceIn(1L,90000L))
            retry++
        }
    }

    val excluded=remember(vault){runCatching{
        val array=org.json.JSONArray(requireNotNull(vault))
        (0 until array.length()).mapTo(hashSetOf()){app.orubus.exwa.data.HistoryReader.base(array.optString(it))}
    }.getOrNull()}
    val shown = calls.distinctBy{it.chatId to it.id}.filterNot { call->
        excluded==null || listOf(call.chatId,call.sender).any {
            val id=app.orubus.exwa.data.HistoryReader.base(it)
            id in excluded || options.concealed(id) || options.concealed(it)
        }
    }.filter {
        when (filter) {
            1 -> it.meta.contains("missed")
            2 -> !it.fromMe && !it.meta.contains("missed")
            3 -> it.fromMe
            else -> true
        }
    }

    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Calls",
            onSettings = onSettings
        )
        if(options.on("calls",default=true))CallPicker(contacts.filterNot {options.concealed(it.id)})
        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically){
            Text("Recent",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=20.sp)
            if(options.on("calls",default=true))CallQualityPicker(app.orubus.exwa.call.CameraQuality.selected(
                options.get(app.orubus.exwa.call.CameraQuality.key)))
        }
        FilterChips(listOf("All", "Missed", "Incoming", "Outgoing"), filter) { filter = it }
        Spacer(Modifier.height(4.dp))
        if(failed && !loading)androidx.compose.material3.TextButton(onClick={retry++}){
            Text("Couldn’t refresh all calls · Retry")
        }
        if (shown.isEmpty()) {
            if(loading)LoadingRows("Calls") else if(!failed)EmptyState(if(filter==0)"No recent calls" else "No calls in this filter")
        } else {
            LazyColumn(Modifier.fillMaxSize(),contentPadding=androidx.compose.foundation.layout.PaddingValues(
                bottom=app.orubus.exwa.glass.liquidDockInset())) {
                items(shown, key = { it.chatId+"|"+it.id }) { call ->
                    val contact=contacts.firstOrNull { it.id==call.chatId }
                    val name = contact?.name ?: app.orubus.exwa.data.HistoryReader.title(call.chatId,"")
                    val missed = call.meta.contains("missed")
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if(contact!=null) app.orubus.exwa.ui.components.ChatAvatar(contact,48.dp) else Avatar(name, accentIndex = call.chatId.hashCode())
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                name,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = if (missed) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onBackground
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (missed) Icons.Filled.CallMissed
                                    else if (call.fromMe) Icons.Filled.CallMade else Icons.Filled.CallReceived,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(14.dp)
                                )
                                Text(
                                    (when {
                                        missed -> "missed"
                                        call.meta.contains("declined")->if(call.fromMe)"declined by recipient" else "declined"
                                        call.meta.contains("unanswered")->"no answer"
                                        call.fromMe -> "outgoing"
                                        else -> "incoming"
                                    }) + callDetail(call) + " · " + TimeFmt.short(call.ts),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if(options.on("calls",default=true)) CallActions(contact)
                    }
                }
            }
        }
    }
}
