package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.orubus.exwa.call.CameraQuality
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.glass.LiquidAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CallQualityPicker(selected:CameraQuality,live:Boolean=false,apply:(CameraQuality)->Unit={}) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var open by remember{mutableStateOf(false)}
    var saving by remember{mutableStateOf(false)}
    if(live){
        CallControl(selected.label,Icons.Filled.Hd,selected!=CameraQuality.SD){open=true}
    }else TextButton(onClick={open=true}){
        Icon(Icons.Filled.Hd,null)
        Spacer(Modifier.width(6.dp))
        Text("Video quality · "+selected.label)
    }
    if(!open)return
    LiquidAlertDialog(onDismissRequest={if(!saving)open=false},
        title={Text("Video quality")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()){
                Text("Full HD targets 1080p at 30 fps. Smooth HD prioritizes motion on slower connections. 4K capture uses a supported camera to send a downscaled HD picture on WhatsApp. It uses more power. Quality depends on both phones and the connection.",
                    style=MaterialTheme.typography.bodyMedium)
                CameraQuality.values().forEach{value->
                    val checked=value==selected
                    Row(modifier=Modifier.fillMaxWidth().heightIn(min=56.dp)
                        .selectable(checked,enabled=!saving,role=Role.RadioButton){
                            if(checked){open=false;return@selectable}
                            saving=true
                            scope.launch {
                                try{
                                    ExwaPrefs(ctx.applicationContext).option(CameraQuality.key,value.name)
                                    apply(value)
                                    open=false
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){ctx.notice("Couldn’t change video quality. Try again.")}
                                finally{saving=false}
                            }
                        },verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=checked,onClick=null)
                        Spacer(Modifier.width(12.dp))
                        Text(when(value){
                            CameraQuality.FULL -> "Full HD · 1080p · 30 fps"
                            CameraQuality.SMOOTH -> "Smooth HD · 720p · 30 fps"
                            CameraQuality.CAPTURE4K -> "4K capture · HD send"
                            else -> value.label+" · "+value.height+"p"
                        })
                    }
                }
            }
        },confirmButton={TextButton(enabled=!saving,onClick={open=false}){Text("Close")}})
}
