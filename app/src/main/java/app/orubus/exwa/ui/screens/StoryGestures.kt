package app.orubus.exwa.ui.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay

internal fun boostRate(ms:Long,base:Float):Float {
    if(ms<2000)return base
    return minOf(3f,maxOf(2f,base+.5f)+.5f*((ms-2000)/1250))
}

// One gesture owner per viewing session. Item changes recreate only the media player.
@Stable
internal class StoryGestures {
    var locked by mutableFloatStateOf(1f)
    var held by mutableStateOf(false)
    var hint by mutableStateOf(false)
    var edge by mutableStateOf(false)
    var boost by mutableFloatStateOf(0f)
    var latched by mutableStateOf(false)
    var rewind by mutableFloatStateOf(0f)
        private set
    var seeking by mutableStateOf(false)
        private set
    fun scrub(fraction:Float) {
        if(!edge || latched)return
        seeking=true
        rewind=fraction.coerceIn(0f,1f)
        boost=0f
        hint=false
    }
    fun settle(){seeking=false;rewind=0f}
    val rate get()=if(boost>0f)boost else locked
    fun down(x:Float,enabled:Boolean){
        settle()
        held=true
        hint=false
        edge=enabled && (x<.40f || x>.60f)
        latched=false
        boost=0f
    }
    fun tick(ms:Long){
        if(held && edge && !seeking && !latched && ms>=2000)boost=boostRate(ms,locked)
    }
    fun lock(){
        if(boost>0f && !latched){locked=boost;latched=true}
    }
    fun release(){hint=false;held=false;edge=false;boost=0f;latched=false}
}

@Composable
internal fun StoryViewport(enabled:Boolean, step:(Int)->Unit, content:@Composable (StoryGestures)->Unit){
    val state=remember(enabled){StoryGestures()}
    val move by rememberUpdatedState(step)
    val feedback=LocalHapticFeedback.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){state.release()}
    LaunchedEffect(state,state.held,state.seeking) {
        if(state.seeking && !state.held) {
            delay(180)
            state.settle()
        }
    }
    LaunchedEffect(state,state.held,state.edge,state.latched,state.seeking){
        if(!state.held || state.latched || state.seeking)return@LaunchedEffect
        delay(350)
        if(!state.held)return@LaunchedEffect
        state.hint=true
        if(!state.edge)return@LaunchedEffect
        delay(1650)
        var ms=2000L
        while(state.held && !state.latched){
            state.tick(ms)
            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            if(state.rate>=3f)break
            delay(1250)
            ms+=1250
        }
    }
    Box(Modifier.fillMaxSize().zIndex(5f).pointerInput(state){
        val lockDistance=32.dp.toPx()
        awaitEachGesture{
            val first=awaitFirstDown(requireUnconsumed=true)
            val start=first.position
            val fraction=start.x/size.width.coerceAtLeast(1)
            // Observe without cancelling a caption's vertical scroll. Nested
            // controls take priority, while an active speed hold owns its drag.
            state.down(fraction,enabled)
            var anchor:Float?=null
            var moved=false
            try{
                while(state.held){
                    val event=awaitPointerEvent()
                    if(!state.held)break // Pausing the app released this pointer.
                    val change=event.changes.singleOrNull()?.takeIf{it.id==first.id && !it.isConsumed}?:break
                    val ms=change.uptimeMillis-first.uptimeMillis
                    if((change.position-start).getDistance()>viewConfiguration.touchSlop)moved=true
                    val y=change.position.y
                    // A lateral pull on either side rewinds. A vertical pull still
                    // latches the accelerated speed. Keep the last seek for release.
                    val dx=kotlin.math.abs(change.position.x-start.x)
                    val dy=kotlin.math.abs(y-start.y)
                    if(state.edge && !state.latched && change.pressed &&
                        (state.seeking || (ms>=350 && dx>viewConfiguration.touchSlop && dx>dy*1.25f))){
                        if(!state.seeking)feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        state.scrub(dx/(size.width.coerceAtLeast(1)*.55f))
                    }
                    if(state.boost==0f && ms<2000L)anchor=y
                    if(!state.latched && state.boost>0f && y-(anchor?:start.y)>=lockDistance){
                        state.lock()
                        feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    if(!change.pressed){
                        if(!moved && ms<viewConfiguration.longPressTimeoutMillis)move(if(fraction<.40f)-1 else 1)
                        change.consume()
                        break
                    }
                    if(state.boost>0f || state.seeking)change.consume()
                }
            }finally{state.release()}
        }
    }){content(state)}
}
