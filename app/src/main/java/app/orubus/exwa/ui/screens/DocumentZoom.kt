package app.orubus.exwa.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.orubus.exwa.glass.*
import kotlin.math.roundToInt

@Stable
internal class DocumentZoom(val reflow:Boolean){
    val minimum=if(reflow).75f else 1f
    val maximum=if(reflow)3f else 5f
    var scale by mutableFloatStateOf(1f)
        private set
    // Offset in units of the viewport. This keeps pan bounded after rotation.
    var offset by mutableStateOf(Offset.Zero)
        private set

    fun update(target:Float,delta:Offset=Offset.Zero){
        if(!target.isFinite() || !delta.x.isFinite() || !delta.y.isFinite())return
        val next=target.coerceIn(minimum,maximum)
        val limit=(next-1f).coerceAtLeast(0f)/2f
        val moved=offset*(next/scale)+delta
        offset=if(reflow || limit==0f)Offset.Zero else Offset(
            moved.x.coerceIn(-limit,limit),moved.y.coerceIn(-limit,limit))
        scale=next
    }
}

// Read two-finger gestures before an Android player, text selector or scrolling
// list claims a drag. Single finger taps, seek and scroll keep their own handlers.
internal fun Modifier.documentPinch(zoom:DocumentZoom)=pointerInput(zoom){
    awaitEachGesture{
        awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
        do {
            val event=awaitPointerEvent(PointerEventPass.Initial)
            if(event.changes.count{it.pressed}>=2){
                val pan=event.calculatePan()
                zoom.update(zoom.scale*event.calculateZoom(),Offset(
                    pan.x/size.width.coerceAtLeast(1),pan.y/size.height.coerceAtLeast(1)))
                event.changes.forEach{it.consume()}
            }
        }while(event.changes.any{it.pressed})
    }
}

@Composable
internal fun DocumentZoomBar(zoom:DocumentZoom,dark:Boolean,modifier:Modifier){
    Row(modifier.padding(vertical=6.dp)
        .then(if(LocalLiquidMode.current)Modifier.glassForeground().glassPanel(CircleShape,dark)
            else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest,CircleShape))
        .padding(horizontal=5.dp),verticalAlignment=Alignment.CenterVertically){
        IconButton({zoom.update(zoom.scale-.25f)},enabled=zoom.scale>zoom.minimum){
            Icon(Icons.Default.ZoomOut,"Zoom out")
        }
        Box(Modifier.clip(CircleShape).clickable(onClickLabel="Reset zoom"){zoom.update(1f)}
            .defaultMinSize(68.dp,48.dp).padding(horizontal=8.dp),contentAlignment=Alignment.Center){
            Text((zoom.scale*100).roundToInt().toString()+"%",style=MaterialTheme.typography.labelLarge)
        }
        IconButton({zoom.update(zoom.scale+.25f)},enabled=zoom.scale<zoom.maximum){
            Icon(Icons.Default.ZoomIn,"Zoom in")
        }
    }
}
