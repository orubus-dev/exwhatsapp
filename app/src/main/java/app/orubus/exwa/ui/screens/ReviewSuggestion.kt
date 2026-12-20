package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.ExwaPrefs
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun ReviewSuggestion(chat:String,raw:String,prefs:ExwaPrefs,insert:(String)->Unit){
    if(raw.isBlank())return
    val value=remember(raw){runCatching{JSONObject(raw)}.getOrNull()}?:return
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    var busy by remember(raw){mutableStateOf(false)}
    val current by rememberUpdatedState(insert)
    fun choose(accept:Boolean){
        if(busy)return
        busy=true
        scope.launch {
            try{
                val answer=prefs.takeReview(chat,raw,accept)
                if(answer!=null)current(answer) else if(accept)ctx.notice("Suggestion expired or access changed")
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Couldn’t update this suggestion")}
            finally{busy=false}
        }
    }
    LaunchedEffect(raw){
        val left=(value.optLong("at")+86400000L-System.currentTimeMillis()).coerceIn(0L,86400000L)
        delay(left)
        choose(false)
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),shape=MaterialTheme.shapes.large,
        color=MaterialTheme.colorScheme.surfaceContainerHigh){
        Column(Modifier.padding(horizontal=14.dp,vertical=6.dp)){
            Text(if(value.optBoolean("ai"))"Orubus suggestion" else "Suggested reply",style=MaterialTheme.typography.labelMedium)
            Text(value.optString("answer"),maxLines=2,overflow=TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                TextButton({choose(false)},enabled=!busy){Text("Dismiss")}
                TextButton({choose(true)},enabled=!busy){Text("Edit draft")}
            }
        }
    }
}
