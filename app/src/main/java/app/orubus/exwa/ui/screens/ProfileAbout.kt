package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.controlLens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.glass.ExwaField
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.glass.LiquidDropdownMenu
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

internal data class ProfileAboutValue(val text:String="", val emoji:String="", val expiresAt:Long=0) {
    val label get() = listOf(emoji,text).filter(String::isNotBlank).joinToString(" ")
}

internal fun visibleAbout(result:JSONObject, nowSeconds:Long):ProfileAboutValue {
    val expires=result.optLong("expiresAt",0L)
    if(expires!=0L && (expires<=nowSeconds || expires>Long.MAX_VALUE/1000))return ProfileAboutValue()
    val text=(result.opt("text") as? String).orEmpty().trim()
    val emoji=(result.opt("emoji") as? String).orEmpty().trim()
    return if(text.isEmpty() && emoji.isEmpty())ProfileAboutValue() else ProfileAboutValue(text,emoji,expires)
}

private suspend fun aboutRequest(method:String,params:JSONObject):ProfileAboutValue? {
    return try {
        val reply=CoreBus.request(method,params)
        currentCoroutineContext().ensureActive()
        if(reply.optBoolean("ok"))visibleAbout(reply.getJSONObject("result"),System.currentTimeMillis()/1000)
        else null
    } catch(e:Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
}

// A missing jid is the signed-in account. Never substitute a locally matched number.
@Composable
internal fun ProfileAbout(jid:String?=null, modifier:Modifier=Modifier, inHeader:Boolean=false) {
    val own=jid==null
    val pal=LocalPal.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var value by remember(jid){mutableStateOf<ProfileAboutValue?>(null)}
    var failed by remember(jid){mutableStateOf(false)}
    var retry by remember(jid){mutableIntStateOf(0)}
    var expanded by remember(jid){mutableStateOf(false)}
    var editing by remember(jid){mutableStateOf<ProfileAboutValue?>(null)}

    // No saved state, disk cache or fallback to private notes. Drop contact data
    // on disconnect or backgrounding and ask again when the page is visible.
    LaunchedEffect(jid,lifecycle,retry) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                CoreBus.events.mapNotNull { event->
                    when(event.optString("event")) {
                        "socket.opened" -> true
                        "socket.closed" -> false
                        "connection.state" -> event.optJSONObject("data")?.optString("state")=="open"
                        else -> null
                    }
                }.onStart { emit(true) }.collectLatest { online->
                    value=null
                    expanded=false
                    failed=!online
                    if(online) {
                        val params=JSONObject()
                        if(jid!=null)params.put("jid",jid)
                        val loaded=aboutRequest("profile.about.get",params)
                        // An acknowledged edit can finish while a reconnect read is pending.
                        if(value==null) {
                            value=loaded
                            failed=loaded==null
                        }
                    }
                }
            } finally {
                value=null
                expanded=false
            }
        }
    }
    val current=value
    val expires=current?.expiresAt ?: 0L
    LaunchedEffect(jid,expires) {
        if(expires>0) {
            delay(expires*1000-System.currentTimeMillis())
            if(value?.expiresAt==expires) {
                value=ProfileAboutValue()
                expanded=false
            }
        }
    }
    val label=current?.label.orEmpty()
    if(inHeader){
        // A brief preview floats below the avatar without shifting the timeline.
        var show by remember(jid,label){mutableStateOf(label.isNotBlank())}
        LaunchedEffect(jid,label){
            if(label.isNotBlank()){delay(7000);show=false}
        }
        androidx.compose.animation.AnimatedVisibility(show && label.isNotBlank(),
            modifier=modifier,enter=androidx.compose.animation.fadeIn(),exit=androidx.compose.animation.fadeOut()){
            val shape=androidx.compose.foundation.shape.CircleShape
            val base=if(pal.dark)androidx.compose.ui.graphics.Color(0xff17191c) else androidx.compose.ui.graphics.Color.White
            Text(label,Modifier.widthIn(max=246.dp).controlLens(tint=base.copy(.45f))
                .background(app.orubus.exwa.glass.liquidTint(base),shape)
                .padding(horizontal=11.dp,vertical=5.dp),color=pal.text,fontSize=12.sp,
                lineHeight=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        return
    }
    val heading=remember(expires) {
        if(expires==0L)"About" else "About · Until "+DateFormat.getDateTimeInstance(
            DateFormat.SHORT,DateFormat.SHORT).format(Date(expires*1000))
    }
    val action=when {
        failed -> "Retry loading About"
        current==null -> null
        own -> "Edit About"
        label.isNotBlank() -> "View About"
        else -> null
    }
    val summary=when {
        failed -> "Couldn’t load About. Tap to retry."
        current==null -> "Loading…"
        label.isNotBlank() -> label
        own -> "Add an About"
        else -> "No About shared"
    }
    Row(modifier.fillMaxWidth().clickable(enabled=action!=null,onClickLabel=action) {
        when {
            failed -> retry++
            own -> editing=current
            else -> expanded=true
        }
    }.padding(horizontal=18.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(heading,color=pal.textDim,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            // Reserve the full preview before the network response, even during a slide.
            Text(summary,color=if(label.isBlank() && !own)pal.textDim else pal.text,fontSize=17.sp,
                lineHeight=22.sp,minLines=2,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(action!=null)Icon(when {
            failed -> Icons.Filled.Refresh
            own -> Icons.Filled.Edit
            else -> Icons.Filled.ChevronRight
        },null,Modifier.padding(start=10.dp).size(21.dp),tint=MaterialTheme.colorScheme.primary)
    }

    if(expanded && label.isNotBlank())LiquidAlertDialog(
        onDismissRequest={expanded=false}, title={Text(heading)},
        text={Text(label,Modifier.verticalScroll(rememberScrollState()))},
        confirmButton={TextButton(onClick={expanded=false}){Text("Done")}}
    )
    editing?.let { initial->
        EditAbout(initial,close={editing=null}) { saved->
            failed=false
            value=saved
            editing=null
        }
    }
}

private val aboutDurations=linkedMapOf(3600 to "1 hour",28800 to "8 hours",86400 to "24 hours",
    259200 to "3 days",604800 to "7 days",-1 to "Until I change it")

@Composable
private fun EditAbout(initial:ProfileAboutValue,close:()->Unit,saved:(ProfileAboutValue)->Unit) {
    val scope=rememberCoroutineScope()
    var text by remember {mutableStateOf(initial.text)}
    var emoji by remember {mutableStateOf(initial.emoji)}
    var duration by remember {mutableIntStateOf(if(initial.label.isNotEmpty() && initial.expiresAt==0L)-1 else 86400)}
    var choosing by remember {mutableStateOf(false)}
    var clearing by remember {mutableStateOf(false)}
    var saving by remember {mutableStateOf(false)}
    var failed by remember {mutableStateOf(false)}
    val body=text.trim()
    val symbol=emoji.trim()
    val length=body.codePointCount(0,body.length)
    val invalidText=body.any { it.isISOControl() && it!='\n' }
    val invalidEmoji=symbol.codePointCount(0,symbol.length)>32 || symbol.any { it.isISOControl() }
    val valid=length<=139 && !invalidText && !invalidEmoji && (body.isNotEmpty() || symbol.isNotEmpty())
    fun submit() {
        if(saving || (!clearing && !valid))return
        saving=true
        failed=false
        val params=JSONObject().put("text",if(clearing)"" else body)
            .put("emoji",if(clearing)"" else symbol).put("duration",if(clearing)0 else duration)
        scope.launch {
            val result=aboutRequest("profile.about.set",params)
            saving=false
            if(result!=null)saved(result) else failed=true
        }
    }
    LiquidAlertDialog(onDismissRequest={if(!saving)close()},
        title={Text(if(clearing)"Clear About?" else "Edit About")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(clearing)Text("This will remove your About from WhatsApp.") else {
                    ExwaField(text,{text=it},Modifier.fillMaxWidth(),enabled=!saving,label={Text("About")},
                        isError=length>139 || invalidText,minLines=2,maxLines=4)
                    if(invalidText)Text("Remove control characters.",color=MaterialTheme.colorScheme.error)
                    Text("$length / 139",Modifier.align(Alignment.End),fontSize=13.sp,
                        color=if(length>139)MaterialTheme.colorScheme.error else LocalPal.current.textDim)
                    ExwaField(emoji,{emoji=it},Modifier.fillMaxWidth(),enabled=!saving,singleLine=true,
                        label={Text("Emoji (optional)")},isError=invalidEmoji)
                    if(invalidEmoji)Text("Choose a single emoji.",color=MaterialTheme.colorScheme.error)
                    Text("Show on WhatsApp for",fontSize=14.sp)
                    Box {
                        TextButton(onClick={choosing=true},enabled=!saving) {
                            Text(aboutDurations.getValue(duration))
                            Icon(Icons.Filled.ArrowDropDown,null)
                        }
                        LiquidDropdownMenu(choosing,{choosing=false}) {
                            aboutDurations.forEach { (seconds,label)->
                                DropdownMenuItem(text={Text(label)},onClick={duration=seconds;choosing=false})
                            }
                        }
                    }
                    if(initial.label.isNotEmpty())TextButton(onClick={clearing=true;failed=false},enabled=!saving) {
                        Text("Clear About",color=MaterialTheme.colorScheme.error)
                    }
                }
                if(failed)Text("Couldn’t confirm the change. Check your connection and try again.",
                    color=MaterialTheme.colorScheme.error)
            }
        },
        dismissButton={TextButton(onClick={if(clearing){clearing=false;failed=false}else close()},enabled=!saving){Text("Cancel")}},
        confirmButton={TextButton(onClick={submit()},enabled=!saving && (clearing || valid)) {
            Text(if(saving)"Saving…" else if(clearing)"Clear" else "Save")
        }}
    )
}
