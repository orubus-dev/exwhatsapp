package app.orubus.exwa.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.orubus.exwa.call.CameraQuality
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.glass.glassForeground
import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.liquidTint
import app.orubus.exwa.ui.components.ChatAvatar
import app.orubus.exwa.ui.theme.LocalPal
import kotlin.math.roundToInt

@Composable
internal fun IncomingPresentation(
    item:Invitation, contact:Chat?, showDetails:Boolean, profile:CameraQuality, asking:Boolean,
    answer:()->Unit, decline:()->Unit, message:()->Unit
) {
    val caller=contact ?: Chat(item.chat,item.name,"",0L,0)
    var expanded by remember(showDetails){mutableStateOf(showDetails)}
    val label=if(item.video)"Incoming video call" else "Incoming call"
    val icon=if(item.video)Icons.Filled.Videocam else Icons.Filled.Call
    if(!expanded){
        val pal=LocalPal.current
        val green=if(pal.dark) Color(0xff69eea4) else Color(0xff006338)
        Row(Modifier.glassForeground().safeDrawingPadding().padding(horizontal=10.dp,vertical=4.dp)
            .fillMaxWidth().heightIn(min=50.dp).liquidLens(CircleShape,pal.surface)
            .background(liquidTint(pal.surface),CircleShape).clip(CircleShape)
            .semantics {liveRegion=LiveRegionMode.Polite}
            .clickable(role=Role.Button,onClickLabel="Review call"){expanded=true}
            .padding(horizontal=14.dp,vertical=8.dp),
            horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
            Icon(icon,null,tint=green,modifier=Modifier.size(19.dp))
            Spacer(Modifier.width(6.dp))
            Text(caller.name,Modifier.weight(1f,fill=false),color=green,maxLines=1,
                overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
            Text(" · $label",color=green,fontWeight=FontWeight.Medium)
        }
        return
    }
    Dialog(onDismissRequest={if(!asking)expanded=false},properties=DialogProperties(
        usePlatformDefaultWidth=false,securePolicy=SecureFlagPolicy.SecureOn,
        decorFitsSystemWindows=false,dismissOnClickOutside=false)){
        BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(
            listOf(Color(0xff101e25),Color(0xff081115)))).drawBehind{
            val step=49.dp.toPx()
            val stroke=Stroke(1.dp.toPx())
            val ink=Color.White.copy(alpha=.038f)
            for(row in 0..(size.height/step).toInt())for(col in 0..(size.width/step).toInt()){
                val center=Offset((col+.25f+.5f*(row%2))*step,(row+.4f)*step)
                drawCircle(ink,step*.24f,center,style=stroke)
                drawArc(ink,30f,100f,false,center-Offset(step*.14f,step*.14f),
                    androidx.compose.ui.geometry.Size(step*.28f,step*.28f),style=stroke)
            }
        }.safeDrawingPadding()){
            val avatarSize=minOf(maxWidth*.56f,maxHeight*.33f,224.dp)
            val compact=maxHeight<540.dp
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min=maxHeight)
                .padding(horizontal=10.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.SpaceBetween){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    IconButton(onClick={expanded=false},enabled=!asking,modifier=Modifier.align(Alignment.Start)){
                        Icon(Icons.Filled.KeyboardArrowDown,"Minimize call",tint=Color.White)
                    }
                    Text(caller.name,Modifier.fillMaxWidth(),textAlign=TextAlign.Center,
                        color=Color.White,fontSize=if(compact)22.sp else 29.sp,
                        fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    val number=caller.phone ?: HistoryReader.number(item.chat)
                    val formatted=number?.let{HistoryReader.formatted(it)}
                    Text(if(formatted!=null && formatted!=caller.name)"$label · $formatted" else label,
                        color=Color(0xffb4bfc2),textAlign=TextAlign.Center)
                    if(!item.native)Text("EXWA invitation · This shares your IP address with the caller and Google’s connection service.",
                        textAlign=TextAlign.Center,color=Color.LightGray,fontSize=13.sp)
                }
                Box(Modifier.padding(vertical=14.dp)){ChatAvatar(caller,avatarSize)}
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    if(item.video)MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xff6ce8ad))){
                        CallQualityPicker(profile)
                    }
                    Icon(Icons.Filled.KeyboardArrowUp,null,tint=Color.White.copy(.6f))
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.widthIn(max=520.dp).fillMaxWidth(),verticalAlignment=Alignment.Top){
                        IncomingAction("Decline",Icons.Filled.CallEnd,Color(0xffdf0939),!asking,decline)
                        IncomingAction("Swipe up to accept",icon,Color(0xff10a765),!asking,answer,true)
                        IncomingAction("Message",Icons.Filled.Message,Color(0xff273338),!asking,message)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.IncomingAction(label:String,icon:ImageVector,color:Color,
    enabled:Boolean,action:()->Unit,swipe:Boolean=false){
    var drag by remember{mutableFloatStateOf(0f)}
    val offset by animateFloatAsState(drag,spring(dampingRatio=.78f),label="Answer pull")
    val latest by rememberUpdatedState(action)
    val gesture=if(!swipe || !enabled)Modifier else Modifier.pointerInput(Unit){
        val threshold=40.dp.toPx()
        detectVerticalDragGestures(
            onDragCancel={drag=0f},
            onDragEnd={val accept=drag<=-threshold;drag=0f;if(accept)latest()},
            onVerticalDrag={change,delta->change.consume();drag=(drag+delta).coerceIn(-threshold*2,0f)})
    }
    Column(Modifier.weight(if(swipe)1.45f else 1f),horizontalAlignment=Alignment.CenterHorizontally){
        Box(Modifier.offset{IntOffset(0,offset.roundToInt())}.size(60.dp).background(color,CircleShape)
            .clip(CircleShape).then(gesture).clickable(enabled=enabled,role=Role.Button,onClick=action),
            contentAlignment=Alignment.Center){
            Icon(icon,if(swipe)"Answer" else if(label=="Message")"Decline and open chat" else label,
                tint=Color.White,modifier=Modifier.size(29.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label,textAlign=TextAlign.Center,color=Color(0xffc3cacc),fontSize=13.sp)
    }
}
