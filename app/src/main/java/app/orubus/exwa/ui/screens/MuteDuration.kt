package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.notify.MessageAlerts
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

internal fun muteDeadline(now:Long,minutes:Long):Long {
    require(minutes in 1..5256000)
    return Math.addExact(now,minutes*60000L)
}

@Composable
internal fun muteClock():Long{
    var now by remember{mutableLongStateOf(System.currentTimeMillis())}
    LaunchedEffect(Unit){while(true){kotlinx.coroutines.delay(5000);now=System.currentTimeMillis()}}
    return now
}

@Composable
internal fun MuteDuration(prefs:ExwaPrefs,chat:String,legacy:Boolean=false,close:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var custom by remember{mutableStateOf(false)}
    var number by remember{mutableStateOf("")}
    var unit by remember{mutableLongStateOf(60L)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    val current by produceState(0L,chat){value=prefs.options.first().muteUntil(chat,legacy)}
    val now=muteClock()
    val count=(number.toLongOrNull() ?: 0)*unit
    fun save(minutes:Long){
        if(busy)return
        busy=true
        scope.launch{
            try{
                val deadline=when(minutes){0L->0L;-1L->Long.MAX_VALUE;else->muteDeadline(System.currentTimeMillis(),minutes)}
                prefs.saveOption("muteUntil",deadline.toString(),chat)
                if(deadline>0)MessageAlerts.cancel(ctx,chat)
                close()
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){error=true;busy=false}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text(if(chat.isBlank())"Mute all messages" else "Mute notifications")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                Text(when{
                    current==Long.MAX_VALUE->"Muted forever"
                    current>now->"Muted until "+java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(current))
                    else->"Messages still arrive. Calls use their own settings."
                },style=MaterialTheme.typography.bodyMedium)
                if(current>now)TextButton(onClick={save(0)}){Text("Unmute")}
                if(!custom){
                    for((label,time) in listOf("30 minutes" to 30L,"1 hour" to 60L,"2 hours" to 120L,"8 hours" to 480L,"Forever" to -1L,"Custom…" to -2L)){
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=!busy){if(time == -2L)custom=true else save(time)},
                            verticalAlignment=Alignment.CenterVertically){Text(label,color=MaterialTheme.colorScheme.onSurface)}
                    }
                }else{
                    OutlinedTextField(number,{number=it.filter{c->c in '0'..'9'}.take(7)},label={Text("Duration")},
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                    Row(Modifier.horizontalScroll(rememberScrollState())){
                        for((label,value) in listOf("Minutes" to 1L,"Hours" to 60L,"Days" to 1440L))
                            FilterChip(selected=unit==value,onClick={unit=value},label={Text(label)})
                    }
                    if(count !in 1..5256000 && number.isNotBlank())Text("Choose between 1 minute and 10 years.")
                }
                if(error)Text("Couldn’t save this setting.",color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={if(custom)TextButton(enabled=!busy && count in 1..5256000,onClick={save(count)}){Text("Mute")}},
        dismissButton={TextButton(enabled=!busy,onClick={if(custom)custom=false else close()}){Text(if(custom)"Back" else "Cancel")}})
}
