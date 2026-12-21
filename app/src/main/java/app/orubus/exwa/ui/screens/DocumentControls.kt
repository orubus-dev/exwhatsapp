package app.orubus.exwa.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.glass.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun Modifier.readerSurface(dark:Boolean):Modifier{
    val shape=Squircle(26.dp)
    return if(LocalLiquidMode.current)glassForeground().glassPanel(shape,dark,intensity=.74f,blur=16.dp)
        else background(MaterialTheme.colorScheme.surfaceContainerHighest,shape)
}

@Composable
private fun ReaderButton(icon:ImageVector,label:String,enabled:Boolean=true,
                         selected:Boolean=false,action:()->Unit){
    val accent=MaterialTheme.colorScheme.primary
    IconButton(action,enabled=enabled,colors=IconButtonDefaults.iconButtonColors(
        contentColor=if(selected)accent else LocalContentColor.current,
        containerColor=if(selected)accent.copy(.16f) else Color.Transparent)){
        Icon(icon,label)
    }
}

@Composable
private fun ReaderLevel(name:String,value:Float,label:String,bounds:ClosedFloatingPointRange<Float>,
                        step:Float,reader:DocumentReading,set:(Float)->Unit){
    fun adjust(number:Float,save:Boolean){
        reader.beginAdjustment()
        set(number.coerceIn(bounds))
        if(save)reader.save()
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.width(75.dp)){
            Text(name,fontSize=13.sp,lineHeight=16.sp)
            Text(label,fontSize=12.sp,lineHeight=15.sp,color=MaterialTheme.colorScheme.primary)
        }
        ReaderButton(Icons.Default.Remove,"Decrease $name",value>bounds.start){adjust(value-step,true)}
        Slider(value,{adjust(it,false)},Modifier.weight(1f).semantics{contentDescription=name},
            valueRange=bounds,onValueChangeFinished={reader.save()})
        ReaderButton(Icons.Default.Add,"Increase $name",value<bounds.endInclusive){adjust(value+step,true)}
    }
}

@Composable
internal fun DocumentControls(reader:DocumentReading,zoom:DocumentZoom,dark:Boolean,clear:Boolean,modifier:Modifier){
    val speaking=reader.mode==DocumentMode.Listen
    val scope=rememberCoroutineScope()
    val current=if(!speaking || reader.index<0)reader.state.firstVisibleItemIndex else reader.index
    fun skip(step:Int){
        if(!speaking && reader.playing){
            reader.scrollTarget=(current+step).coerceIn(0,(reader.state.layoutInfo.totalItemsCount-1).coerceAtLeast(0))
            reader.generation++
        }else{
            reader.move(current+step)
            if(!reader.playing)scope.launch{reader.state.scrollToItem(reader.index.coerceAtLeast(0))}
        }
    }
    if(reader.mode==DocumentMode.Zoom){
        val buttons:@Composable RowScope.()->Unit={
            if(reader.canScroll)ReaderButton(Icons.Default.SwapVert,"Auto-scroll"){reader.select(DocumentMode.Scroll)}
            if(reader.canRead)ReaderButton(Icons.AutoMirrored.Filled.VolumeUp,"Read aloud"){reader.select(DocumentMode.Listen)}
        }
        if(clear && reader.canScroll){
            Row(modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                DocumentZoomBar(zoom,dark,Modifier)
                Row(Modifier.readerSurface(dark),content=buttons)
            }
        }else DocumentZoomBar(zoom,dark,modifier,buttons)
        return
    }
    Column(modifier.padding(horizontal=10.dp,vertical=6.dp).widthIn(max=480.dp).fillMaxWidth()
        .readerSurface(dark).padding(horizontal=12.dp,vertical=6.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment=Alignment.CenterHorizontally){
        if(speaking){
            ReaderLevel("Volume",reader.volume,(reader.volume*100).roundToInt().toString()+"%",0f..1f,.05f,reader){reader.volume=it}
            ReaderLevel("Pitch",reader.pitch,"%.1f×".format(reader.pitch),.5f..1.5f,.1f,reader){reader.pitch=it}
            ReaderLevel("Speed",reader.rate,"%.1f×".format(reader.rate),.5f..2f,.1f,reader){reader.rate=it}
        }else{
            ReaderLevel("Scroll",reader.speed,reader.speed.roundToInt().toString()+" dp/s",4f..120f,4f,reader){reader.speed=it}
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
            ReaderButton(Icons.Default.Stop,"Stop and return to zoom"){reader.select(DocumentMode.Zoom)}
            ReaderButton(Icons.Default.SkipPrevious,"Go to the beginning",reader.canScroll){skip(-current)}
            ReaderButton(Icons.Default.FastRewind,"Previous section",current>0){skip(-1)}
            ReaderButton(if(reader.playing)Icons.Default.Pause else Icons.Default.PlayArrow,
                if(reader.playing)"Pause" else if(speaking)"Read aloud" else "Start auto-scroll",selected=true){reader.toggle()}
            ReaderButton(Icons.Default.FastForward,"Next section",current+1<reader.state.layoutInfo.totalItemsCount){skip(1)}
            if(speaking)ReaderButton(Icons.Default.Settings,"Choose reader",selected=reader.voice!=null){
                reader.pause()
                reader.setup=true
            }
        }
    }
}

@Composable
internal fun ReaderSettings(reader:DocumentReading){
    if(!reader.setup)return
    CloudReaderSettings(current=reader.voice,enabled=reader.remoteAllowed,reply=false,
        dismiss={reader.setup=false},choose={reader.voice=it;reader.setup=false})
}

@Composable
internal fun CloudReaderSettings(current:MicrosoftReader?,enabled:Boolean,reply:Boolean,
                                 dismiss:()->Unit,choose:(MicrosoftReader?)->Unit){
    var microsoft by remember{mutableStateOf(current!=null)}
    var region by remember{mutableStateOf(current?.region.orEmpty())}
    var name by remember{mutableStateOf(current?.voice?:"en-US-JennyNeural")}
    var token by remember{mutableStateOf(current?.token.orEmpty())}
    var allowed by remember{mutableStateOf(false)}
    LiquidAlertDialog(onDismissRequest=dismiss,title={Text("Read aloud")},
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChip(!microsoft,{microsoft=false},{Text(if(reply)"Orubus" else "Phone")})
                    FilterChip(microsoft,{microsoft=true},{Text("Microsoft")},enabled=enabled)
                }
                if(!microsoft){
                    Text(if(reply)"Use Orubus Voice for this reply. Your microphone stays off."
                        else "Use the offline voice from your phone’s text-to-speech settings.")
                }else{
                    Text("Use a Microsoft Azure Speech neural voice. The token stays in memory until you close Read aloud.",
                        style=MaterialTheme.typography.bodySmall)
                    OutlinedTextField(region,{region=it.trim().lowercase().take(36)},singleLine=true,
                        label={Text("Azure region")},placeholder={Text("eastus")})
                    OutlinedTextField(name,{name=it.trim().take(72)},singleLine=true,label={Text("Neural voice name")})
                    OutlinedTextField(token,{token=it.trim().take(8192)},singleLine=true,
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                        visualTransformation=PasswordVisualTransformation(),label={Text("Speech access token")})
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(allowed,{allowed=it})
                        Text(if(reply)"When I press Read aloud, send this reply to Microsoft for speech. Azure usage charges may apply."
                            else "Send passages I play to Microsoft for speech. Azure usage charges may apply.",
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton={
            TextButton(onClick={
                choose(if(microsoft)MicrosoftReader(region,name,token) else null)
            },enabled=!microsoft || (enabled && allowed && MicrosoftReader.valid(region,name,token))){Text("Use reader")}
        },dismissButton={TextButton(dismiss){Text("Cancel")}})
}
