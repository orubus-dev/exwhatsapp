package app.orubus.exwa.ui.screens

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.orubus.exwa.call.CallWire
import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

internal fun sharedActivity(data:JSONObject, chat:String, now:Long):String? {
    if(!CallWire.direct(chat) || data.optString("chatId")!=chat)return null
    if(data.optBoolean("online")) return "Online"
    val seconds=data.optLong("last")
    if(seconds !in 1..(now/1000))return ""
    return "Last seen "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(seconds*1000))
}

@Composable
internal fun contactActivity(chat:String,enabled:Boolean):String {
    if(!enabled || !CallWire.direct(chat)) return ""
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var label by remember(chat){mutableStateOf("")}
    LaunchedEffect(chat,lifecycle){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            label=""
            var expiry:Job?=null
            launch(start=CoroutineStart.UNDISPATCHED) {
                CoreBus.events.collect {event->
                    val data=event.optJSONObject("data") ?:return@collect
                    when(event.optString("event")){
                        "presence.contact"->{
                            val text=sharedActivity(data,chat,System.currentTimeMillis()) ?: return@collect
                            label=text
                            expiry?.cancel()
                            expiry=launch {delay(90000);label=""}
                        }
                        "connection.state"->if(data.optString("state")!="open") label=""
                    }
                }
            }
            try {
                while(isActive) {
                    val result=runCatching {CoreBus.request("presence.watch",JSONObject().put("chatId",chat))}
                    delay(if(result.getOrNull()?.optBoolean("ok")==true)60000 else 15000)
                }
            } finally {label=""}
        }
    }
    return label
}
