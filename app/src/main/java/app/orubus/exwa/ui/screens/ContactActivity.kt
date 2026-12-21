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

internal fun activityMatches(data:JSONObject,chat:String) =
    CallWire.direct(chat) && (data.optString("chatId")==chat || data.optString("alias")==chat)

internal fun sharedActivity(data:JSONObject, chat:String, now:Long):String? {
    if(!activityMatches(data,chat))return null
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
            var answered=false
            var alternate=false
            fun disconnected(){
                expiry?.cancel()
                timeout?.cancel()
                label=""
                transient=""
                answered=false
                alternate=false
            }
            launch(start=CoroutineStart.UNDISPATCHED) {
                CoreBus.events.collect {event->
                    val type=event.optString("event")
                    if(type=="socket.closed"){
                        disconnected()
                        return@collect
                    }
                    if(type=="socket.opened"){
                        subscribe.trySend(Unit)
                        return@collect
                    }
                    val data=event.optJSONObject("data") ?:return@collect
                    when(type){
                        "presence.contact"->{
                            val text=sharedActivity(data,chat,System.currentTimeMillis()) ?: return@collect
                            // A hidden timestamp is still a valid response.
                            answered=true
                            label=text
                            if(text!="online")transient=""
                            expiry?.cancel()
                            // Only live availability goes stale. Retain a shared timestamp
                            // until the next update, disconnection or lifecycle stop.
                            if(text=="online") expiry=launch {delay(90000);label=""}
                        }
                        "presence.refresh"->if(activityMatches(data,chat))subscribe.trySend(Unit)
                        "presence.activity"->if(activityMatches(data,chat)){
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
                        }else disconnected()
                    }
                }
            }
            try {
                while(isActive) {
                    val reply=try{
                        CoreBus.request("presence.watch",JSONObject().put("chatId",chat).put("alternate",alternate))
                    }catch(e:CancellationException){
                        currentCoroutineContext().ensureActive()
                        null
                    }catch(_:Exception){null}
                    val subscribed=reply?.optBoolean("ok")==true
                    // Some existing threads still use a phone JID after the contact
                    // moves to LID. Retry the known linked address only on silence,
                    // never on a restricted or otherwise empty presence response.
                    val canRetry=subscribed && !answered && !alternate &&
                        reply?.optJSONObject("result")?.optBoolean("hasAlias")==true
                    val wait=when {
                        !subscribed -> 15000L
                        canRetry -> 5000L
                        else -> 35000L
                    }
                    val refresh=withTimeoutOrNull(wait){subscribe.receive()}
                    if(!subscribed)alternate=false
                    else if(refresh==null && canRetry && !answered)alternate=true
                }
            } finally {label="";transient=""}
        }
    }
    return transient.ifBlank{label}
}
