package app.orubus.exwa

import android.app.Activity
import android.app.Instrumentation
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import app.orubus.exwa.ui.screens.StoryGestures
import app.orubus.exwa.ui.screens.StoryViewport

/** Dispatch only to an isolated Compose fixture, never the currently focused app. */
internal fun Instrumentation.checkStatusTouches(host:Activity) {
    check(host.packageName.endsWith(".checks64"))
    lateinit var view:ComposeView
    val gestures=StoryGestures()
    val events=mutableListOf<String>()
    runOnMainSync {
        view=ComposeView(host).apply{
            setContent {
                StoryViewport(gestures,true,true,{.5f},{events.add("post$it")},
                    {events.add(if(it)"up" else "down")}){
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        host.setContentView(view)
    }
    waitForIdleSync()
    Thread.sleep(200)
    var since=0L
    fun touch(action:Int,x:Float,y:Float=.5f) {
        runOnMainSync {
            check(view.width>0 && view.height>0)
            if(action==0)since=SystemClock.uptimeMillis()
            val e=MotionEvent.obtain(since,SystemClock.uptimeMillis(),action,x*view.width,y*view.height,0)
            try {view.dispatchTouchEvent(e)}finally{e.recycle()}
        }
    }
    touch(0,.15f);touch(1,.15f)
    touch(0,.85f);touch(1,.85f)
    touch(0,.8f,.22f);touch(2,.2f,.22f);touch(1,.2f,.22f)
    touch(0,.2f,.25f);touch(2,.8f,.25f);touch(1,.8f,.25f)
    touch(0,.5f);touch(2,.5f,.2f);touch(1,.5f,.2f)
    touch(0,.5f);touch(2,.5f,.8f);touch(1,.5f,.8f)
    check(events==listOf("post-1","post1","post1","post-1","up","down")){events.toString()}
    for(x in listOf(.25f,.5f,.75f)){
        // Immediate drag without a long press. The finger starts below
        // centre and moves across the boundary while reversing.
        touch(0,x,.55f)
        touch(2,x+.15f,.55f)
        check(gestures.seeking && gestures.forward && gestures.position in .69f.. .71f)
        touch(2,x-.15f,.47f)
        check(!gestures.forward && gestures.position in .29f.. .31f)
        touch(1,x-.15f,.47f)
        Thread.sleep(120)
        check(!gestures.paused && events.size==6)
    }
    for(x in listOf(.23f,.78f)){
        touch(0,x,.26f)
        check(gestures.paused && !gestures.speedZone)
        Thread.sleep(2200)
        check(gestures.paused && gestures.rate==1f)
        touch(1,x,.26f)
        check(!gestures.paused)
        touch(0,x,.64f)
        check(gestures.speedZone && !gestures.paused)
        Thread.sleep(2250)
        check(gestures.rate==2f)
        if(x>.5f)touch(2,x,.82f)
        touch(1,x,if(x>.5f).82f else .64f)
        check(gestures.rate==if(x>.5f)2f else 1f)
        check(events.size==6)
    }
    check(gestures.locked==2f)
}
