package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.call.CallWire
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.Message
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.ui.theme.LocalPal
import org.json.JSONObject

internal data class ThreadCall(val video:Boolean,val title:String,val detail:String,val missed:Boolean)

internal fun threadCall(msg:Message):ThreadCall {
    val meta=runCatching{JSONObject(msg.meta)}.getOrNull() ?: JSONObject()
    val video=meta.optBoolean("video") || msg.body.contains("video",true)
    val kind=if(video)"video call" else "voice call"
    val outcome=meta.optString("callResult")
    val seconds=meta.optLong("durationSeconds",-1)
    val missed=outcome=="missed" || outcome=="silenced"
    val title=when(outcome){
        "missed" -> "Missed $kind"
        "silenced" -> "Silenced $kind"
        else -> if(video)"Video call" else "Voice call"
    }
    val detail=when(outcome){
        "missed" -> "Tap to call back"
        "silenced" -> if(meta.optBoolean("focusMode"))"Focus mode" else "Tap to call back"
        "answered_elsewhere" -> "Answered on another device"
        "declined_elsewhere" -> "Declined on another device"
        "declined" -> "Declined"
        "unanswered" -> if(msg.fromMe)"No answer" else "Not answered"
        "ringing" -> "Ringing…"
        else -> when{
            seconds>=3600 -> "${seconds/3600} hr ${seconds%3600/60} min"
            seconds>=60 -> "${seconds/60} min"
            seconds>=0 -> "$seconds sec"
            outcome=="answered" -> "Answered"
            msg.fromMe -> "Outgoing"
            else -> "Incoming"
        }
    }
    return ThreadCall(video,title,detail,missed)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ThreadCallCard(msg:Message,cp:ChatPal,contact:Chat?,calls:Boolean,available:Boolean,
    note:()->Unit,hold:(Float)->Unit){
    val card=remember(msg){threadCall(msg)}
    val peer=contact?.takeIf{it.id==msg.chatId && !it.isGroup && !it.localMatch && CallWire.direct(it.id)}
    var open by remember(msg.id){mutableStateOf(false)}
    var y by remember(msg.id){mutableFloatStateOf(0f)}
    val ink=if(!msg.fromMe)cp.text else if(LocalPal.current.dark)Color.White else Color(0xff0f1f16)
    val dim=ink.copy(alpha=.70f)
    val icon=if(card.missed)MaterialTheme.colorScheme.error else ink
    val fill=if(msg.fromMe)cp.bubbleOutTop else cp.bubbleIn
    val stamp=remember(msg.ts){android.text.format.DateFormat.format("h:mm a",msg.ts).toString()}
    Row(Modifier.fillMaxWidth().onGloballyPositioned{y=it.positionInRoot().y},
        horizontalArrangement=if(msg.fromMe)Arrangement.End else Arrangement.Start){
        Row(Modifier.widthIn(max=336.dp).clip(RoundedCornerShape(17.dp)).background(fill)
            .combinedClickable(onClick={if(peer!=null && available)open=true},onLongClick={hold(y)})
            .padding(horizontal=10.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.size(39.dp).background(Color.Black.copy(.22f),CircleShape),contentAlignment=Alignment.Center){
                Icon(if(card.video)Icons.Filled.Videocam else Icons.Filled.Phone,null,Modifier.size(18.dp),tint=icon)
                Icon(if(msg.fromMe)Icons.Filled.NorthEast else Icons.Filled.SouthWest,
                    if(msg.fromMe)"Outgoing" else "Incoming",Modifier.align(Alignment.TopEnd)
                        .padding(end=4.dp,top=4.dp).size(11.dp),tint=icon)
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f,fill=false).widthIn(min=68.dp)){
                Text(card.title,fontWeight=FontWeight.SemiBold,fontSize=14.sp,lineHeight=18.sp,color=ink)
                Text(card.detail,fontSize=13.sp,lineHeight=17.sp,color=dim)
            }
            Text(stamp,Modifier.padding(start=8.dp).align(Alignment.Bottom),fontSize=10.sp,color=dim)
        }
    }
    if(open && available && peer!=null){
        LiquidAlertDialog(onDismissRequest={open=false},title={Text(peer.name)},
            text={Column{
                if(calls)TextButton(onClick={open=false;CallLaunch.start(peer,card.video)}){
                    Icon(if(card.video)Icons.Filled.Videocam else Icons.Filled.Phone,null)
                    Spacer(Modifier.width(12.dp))
                    Text(if(card.video)"Call back with video" else "Call back")
                }
                TextButton(onClick={open=false;note()}){
                    Icon(Icons.Filled.Mic,null)
                    Spacer(Modifier.width(12.dp))
                    Text("Record voice note")
                }
            }},confirmButton={TextButton(onClick={open=false}){Text("Cancel")}})
    }
}
