package app.orubus.exwa.ui.screens

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.orubus.exwa.call.CallWire
import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

internal fun sharedActivity(data:JSONObject, chat:String, now:Long):String? {
    if(!CallWire.direct(chat) || data.optString("chatId")!=chat)return null
    if(data.optBoolean("online")) return "online"
    val seconds=data.optLong("last")
    if(seconds !in 1..(now/1000))return ""
    val zone=java.time.ZoneId.systemDefault()
    val day=java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()
    val today=java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val date=Date(seconds*1000)
    val label=when(day){
        today->"today"
        today.minusDays(1)->"yesterday"
        else->DateFormat.getDateInstance(DateFormat.MEDIUM).format(date)
    }
    return "last seen "+label+" at "+DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
}

@Composable
internal fun contactActivity(chat:String,enabled:Boolean):String {
    if(!enabled || !CallWire.direct(chat)) return ""
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var label by remember(chat){mutableStateOf("")}
    var transient by remember(chat){mutableStateOf("")}
    LaunchedEffect(chat,lifecycle){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            label=""
            val subscribe=Channel<Unit>(Channel.CONFLATED)
            var expiry:Job?=null
            var timeout:Job?=null
            launch(start=CoroutineStart.UNDISPATCHED) {
                CoreBus.events.collect {event->
                    val type=event.optString("event")
                    if(type=="socket.opened"){
                        subscribe.trySend(Unit)
                        return@collect
                    }
                    val data=event.optJSONObject("data") ?:return@collect
                    when(type){
                        "presence.contact"->{
                            val text=sharedActivity(data,chat,System.currentTimeMillis()) ?: return@collect
                            label=text
                            if(text!="online")transient=""
                            expiry?.cancel()
                            expiry=launch {delay(90000);label=""}
                        }
                        "presence.activity"->if(data.optString("chatId")==chat){
                            timeout?.cancel()
                            transient=when(data.optString("state")){
                                "typing"->"typing…"
                                "recording"->"recording audio…"
                                else->""
                            }
                            timeout=launch{delay(7000);transient=""}
                        }
                        "connection.state"->if(data.optString("state")=="open"){
                            subscribe.trySend(Unit)
                        }else{
                            expiry?.cancel()
                            timeout?.cancel()
                            label=""
                            transient=""
                        }
                    }
                }
            }
            try {
                while(isActive) {
                    val result=runCatching {CoreBus.request("presence.watch",JSONObject().put("chatId",chat))}
                    val wait=if(result.getOrNull()?.optBoolean("ok")==true)60000L else 15000L
                    withTimeoutOrNull(wait){subscribe.receive()}
                }
            } finally {label="";transient=""}
        }
    }
    return transient.ifBlank{label}
}
