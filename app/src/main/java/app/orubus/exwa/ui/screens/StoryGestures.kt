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
import kotlin.math.abs

internal fun boostRate(ms:Long,base:Float):Float {
    if(ms<2000)return base
    return minOf(3f,maxOf(2f,base+.5f)+.5f*((ms-2000)/1250))
}

// One gesture owner per viewing session. Item changes recreate only the media player.
@Stable
internal class StoryGestures {
    var locked by mutableFloatStateOf(1f)
    // A release and another press can arrive before the next Compose frame.
    // Restart the hold timer even if Compose never saw held=false.
    var pressId by mutableIntStateOf(0)
        private set
    var held by mutableStateOf(false)
    var hint by mutableStateOf(false)
    var speedZone by mutableStateOf(false)
    var boost by mutableFloatStateOf(0f)
    var latched by mutableStateOf(false)
    var position by mutableFloatStateOf(0f)
        private set
    var forward by mutableStateOf(true)
        private set
    var seeking by mutableStateOf(false)
        private set
    var swiping by mutableStateOf(false)
    val paused get()=seeking || (held && !speedZone)

    // Use signed movement since the last frame. Reversing at either limit
    // must move immediately, without having to undo an overshoot first.
    fun scrub(start:Float,delta:Float){
        if(!held || latched || delta==0f)return
        position=((if(seeking)position else start)+delta).coerceIn(0f,1f)
        forward=delta>0f
        seeking=true
        boost=0f
        hint=false
    }
    fun settle(){seeking=false}
    val rate get()=if(boost>0f)boost else locked
    fun down(lower:Boolean,enabled:Boolean){
        settle()
        pressId++
        held=true
        hint=false
        speedZone=enabled && lower
        latched=false
        boost=0f
    }
    fun tick(ms:Long){
        if(held && !swiping && speedZone && !seeking && !latched && ms>=2000)boost=boostRate(ms,locked)
    }
    fun lock(){
        if(boost>0f && !latched){locked=boost;latched=true}
    }
    fun release(){swiping=false;hint=false;held=false;speedZone=false;boost=0f;latched=false}
}

internal const val STORY_HOLD_MS=260L

internal enum class StoryDrag { Pending, Seek, Vertical, Navigate }

// Lock the gesture to its starting half. Crossing the centre line during
// a seek must never convert it to navigation, or vice versa.
internal fun storyDrag(lower:Boolean,dx:Float,dy:Float,slop:Float,canSeek:Boolean):StoryDrag {
    if(abs(dx)>slop && abs(dx)>abs(dy)*1.2f) {
        return when {
            !lower -> StoryDrag.Navigate
            canSeek -> StoryDrag.Seek
            else -> StoryDrag.Pending
        }
    }
    if(abs(dy)>slop && abs(dy)>abs(dx)*1.2f)return StoryDrag.Vertical
    return StoryDrag.Pending
}

@Composable
internal fun StoryViewport(state:StoryGestures,enabled:Boolean,canSeek:Boolean,
                           progress:()->Float,step:(Int)->Unit,
                           vertical:(Boolean)->Unit,content:@Composable ()->Unit){
    val position by rememberUpdatedState(progress)
    val seekable by rememberUpdatedState(canSeek)
    val move by rememberUpdatedState(step)
    val slide by rememberUpdatedState(vertical)
    val feedback=LocalHapticFeedback.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){state.release();state.settle()}
    DisposableEffect(state){onDispose{state.release();state.settle()}}
    LaunchedEffect(state,state.pressId,state.held,state.seeking) {
        if(state.seeking && !state.held) {
            // Keep the final coordinate through one render, even if Android
            // delivers MOVE and UP together. Resume on the very next frame.
            withFrameNanos { }
            if(!state.held)state.settle()
        }
    }
    LaunchedEffect(state,state.pressId,state.held,state.swiping,state.latched,state.seeking){
        if(!state.held || state.latched || state.seeking || state.swiping)return@LaunchedEffect
        delay(STORY_HOLD_MS)
        if(!state.held)return@LaunchedEffect
        state.hint=true
        if(!state.speedZone)return@LaunchedEffect
        delay(2000L-STORY_HOLD_MS)
        var ms=2000L
        while(state.held && !state.latched && !state.seeking && !state.swiping){
            state.tick(ms)
            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            if(state.rate>=3f)break
            delay(1250)
            ms+=1250
        }
    }
    Box(Modifier.fillMaxSize().zIndex(5f).pointerInput(state,enabled){
        val lockDistance=32.dp.toPx()
        val swipeDistance=52.dp.toPx()
        val touchSlop=viewConfiguration.touchSlop
        awaitEachGesture{
            val first=awaitFirstDown(requireUnconsumed=true)
            val start=first.position
            val width=size.width.coerceAtLeast(1).toFloat()
            val lower=start.y>=size.height*.5f
            val slop=if(lower)minOf(touchSlop,4.dp.toPx()) else touchSlop
            val fraction=start.x/width
            state.down(lower,enabled)
            var moved=false
            var drag=StoryDrag.Pending
            var lastX=start.x
            try{
                while(state.held){
                    val event=awaitPointerEvent()
                    if(!state.held)break
                    val change=event.changes.singleOrNull()?.takeIf{it.id==first.id && !it.isConsumed}?:break
                    val ms=change.uptimeMillis-first.uptimeMillis
                    val dx=change.position.x-start.x
                    val dy=change.position.y-start.y
                    if((change.position-start).getDistance()>slop)moved=true
                    if(!state.latched && drag==StoryDrag.Pending && moved){
                        drag=storyDrag(lower,dx,dy,slop,seekable)
                        if(drag==StoryDrag.Seek) feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        if(drag==StoryDrag.Navigate || drag==StoryDrag.Vertical) {
                            state.swiping=true
                            state.hint=false
                        }
                    }
                    if(drag==StoryDrag.Seek){
                        state.scrub(position(),(change.position.x-lastX)/(width*.75f))
                        lastX=change.position.x
                    }
                    if(drag==StoryDrag.Vertical && state.boost>0f && !state.latched && dy>=lockDistance){
                        state.lock()
                        feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    if(!change.pressed){
                        when{
                            state.latched || state.seeking || state.boost>0f -> Unit
                            !moved && ms<STORY_HOLD_MS -> move(if(fraction<.40f)-1 else 1)
                            drag==StoryDrag.Vertical && abs(dy)>=swipeDistance -> slide(dy<0)
                            drag==StoryDrag.Navigate && abs(dx)>=swipeDistance -> move(if(dx<0)1 else -1)
                        }
                        change.consume()
                        break
                    }
                    if(state.boost>0f || drag!=StoryDrag.Pending)change.consume()
                }
            }finally{state.release()}
        }
    }){content()}
}
