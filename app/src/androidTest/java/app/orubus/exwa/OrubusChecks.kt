package app.orubus.exwa

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.*
import android.view.PixelCopy
import android.view.Window
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ui.screens.*
import app.orubus.exwa.ui.theme.ExwaTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Only render synthetic text in a separate unlinked test application. */
internal fun Instrumentation.exerciseOrubus(out:Bundle){
    check(targetContext.packageName.endsWith(".checks64"))
    verifyOrubusCommands()
    val host=startActivitySync(Intent(targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    check(host.packageName=="app.orubus.exwa.checks64")
    val prefs=ExwaPrefs(host)
    runBlocking{
        check(!prefs.linked.first() && prefs.phone.first() in setOf("","studio-test"))
        if(prefs.phone.first().isBlank())prefs.setLinked(false,"studio-test")
        prefs.setAiEnabled(true)
        prefs.option("nativeAiNotice",true)
        prefs.option("guestHistory",false)
        prefs.option("deviceAI",true)
    }
    try{
        val sample=targetContext.cacheDir.resolve("studio-document.md")
        sample.writeText("Project notes\n\n"+(1..60).joinToString("\n"){"Section $it · Review drawings and export a copy."})
        for(mode in listOf("pictures","document","empty","thread","chat","image","light","ribbon","glassLight")){

            if(mode=="thread")runBlocking{
                val turns=listOf(true to "Hey",false to "Hey. What’s on your mind?",true to "What’s up",
                    false to "All good. How’s life on your end? Writing, coding, or finally taking a break?")
                app.orubus.exwa.features.FeatureStore(host).saveGuestHistory("studio-test",turns,List(4){System.currentTimeMillis()})
                prefs.option("guestHistory",true)
            }
            val remoteBounds=android.graphics.Rect()
            val localBounds=android.graphics.Rect()
            val mounted=java.util.concurrent.atomic.AtomicInteger()
            val ready=CountDownLatch(1)
            lateinit var source:Window
            val held=CountDownLatch(1)
            runOnMainSync{
                if(Build.VERSION.SDK_INT>=27)host.setShowWhenLocked(true)
                host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                host.setContent{
                    ExwaTheme(darkMode=if(mode=="light" || mode=="glassLight")"light" else "dark"){
                        Dialog({},properties=DialogProperties(usePlatformDefaultWidth=false,
                            decorFitsSystemWindows=false,securePolicy=SecureFlagPolicy.SecureOff)){
                            source=(LocalView.current.parent as DialogWindowProvider).window
                            source.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            Box(Modifier.fillMaxSize().background(orubusCanvas()).onGloballyPositioned{
                                out.putString("bounds"+mode,it.size.toString())
                                if(it.size.width>0 && it.size.height>0)ready.countDown()
                            }){
                                if(mode=="ribbon"){
                                    app.orubus.exwa.glass.ExwaGlassRoot(Modifier.fillMaxSize()){
                                        Box(Modifier.fillMaxSize().background(orubusCanvas()))
                                        IncomingPresentation(Invitation("demo","Sample caller","fixture",false,native=true),
                                            null,false,app.orubus.exwa.call.CameraQuality.HD,false,{},{},{})
                                    }
                                }else if(mode=="glassLight"){
                                    app.orubus.exwa.glass.ExwaGlassRoot(Modifier.fillMaxSize()){
                                        OrubusScreen(prefs,""){}
                                    }
                                }else if(mode=="pictures"){
                                    Box(Modifier.fillMaxSize().padding(16.dp,52.dp)){
                                        CallPictures(true,true){self->
                                            androidx.compose.runtime.DisposableEffect(self){
                                                mounted.incrementAndGet()
                                                onDispose{}
                                            }
                                            Box(Modifier.fillMaxSize().background(if(self)androidx.compose.ui.graphics.Color.Cyan else androidx.compose.ui.graphics.Color.Blue)
                                                .onGloballyPositioned{
                                                    val pos=it.localToWindow(androidx.compose.ui.geometry.Offset.Zero)
                                                    val b=if(self)localBounds else remoteBounds
                                                    b.set(pos.x.toInt(),pos.y.toInt(),pos.x.toInt()+it.size.width,pos.y.toInt()+it.size.height)
                                                })
                                        }
                                    }
                                }else if(mode=="document"){
                                    androidx.compose.runtime.CompositionLocalProvider(app.orubus.exwa.glass.LocalLiquidMode provides true){
                                        DocumentContent(app.orubus.exwa.data.Message("local","test",false,0,"Notes.md","document",
                                            meta="""{"fileName":"Notes.md"}"""),sample,ExwaPrefs.Options(),"Notes.md","MD · 3 KB",{}, {})
                                    }
                                }else if(mode=="empty" || mode=="thread")app.orubus.exwa.glass.ExwaGlassRoot(Modifier.fillMaxSize()){OrubusScreen(prefs,""){}}
                                else Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(20.dp)){
                                    OrubusTurn("Hey",true,onHold={held.countDown()})
                                    OrubusTurn("Hey. What’s on your mind?",false,voice={})
                                    OrubusTurn(if(mode=="image")"Create a blue cup" else "What’s up",true)
                                    if(mode=="image")OrubusWaiting(AiTask.Create)
                                    else OrubusTurn("All good. How’s life on your end? Writing, coding, or finally taking a break?",false,voice={})
                                }
                            }
                        }
                    }
                }
            }
            out.putString("loading",mode)
            check(ready.await(8,TimeUnit.SECONDS))
            out.remove("loading")
            Thread.sleep(1250)
            waitForIdleSync()
            out.putString("decor"+mode,source.decorView.width.toString()+"x"+source.decorView.height)
            val pixels=Bitmap.createBitmap(source.decorView.width,source.decorView.height,Bitmap.Config.ARGB_8888)
            var result=-1
            for(attempt in 1..5){
                val copied=CountDownLatch(1)
                runOnMainSync{
                    try{PixelCopy.request(source,android.graphics.Rect(0,0,pixels.width,pixels.height),pixels,{result=it;copied.countDown()},Handler(Looper.getMainLooper()))}
                    catch(_:IllegalArgumentException){copied.countDown()}
                }
                check(copied.await(4,TimeUnit.SECONDS))
                if(result==PixelCopy.SUCCESS)break
                Thread.sleep(210)
            }
            if(result!=PixelCopy.SUCCESS){
                var drawn=false
                runOnMainSync{
                    val view=source.decorView
                    drawn=runCatching{view.draw(android.graphics.Canvas(pixels))}.isSuccess
                }
                check(drawn)
                out.putString("fallback"+mode,"draw")
            }
            targetContext.cacheDir.resolve("studio-$mode.png").outputStream().use{
                check(pixels.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            if(mode=="empty" || mode=="thread"){
                runOnMainSync{
                    val screen=IntArray(2)
                    source.decorView.getLocationOnScreen(screen)
                    out.putString("surface"+mode,screen.joinToString(","))
                    runCatching{source.decorView.draw(android.graphics.Canvas(pixels))}
                }
                targetContext.cacheDir.resolve("studio-$mode-draw.png").outputStream().use{
                    check(pixels.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
            if(mode=="pictures"){
                check(remoteBounds.width()>localBounds.width())
                check(pixels.getPixel(remoteBounds.left+2,remoteBounds.top+2)!=android.graphics.Color.BLUE)
                check(pixels.getPixel(localBounds.left+2,localBounds.top+2)!=android.graphics.Color.CYAN)
                for(small in listOf(localBounds,remoteBounds)){
                    check(small.width()>0)
                    val t=SystemClock.uptimeMillis()
                    runOnMainSync{
                        for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)){
                            val ev=android.view.MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,
                                small.exactCenterX(),small.exactCenterY(),0)
                            try{source.decorView.dispatchTouchEvent(ev)}finally{ev.recycle()}
                        }
                    }
                    Thread.sleep(600)
                    waitForIdleSync()
                    check(small.width()>pixels.width/2 && mounted.get()==2)
                }
                out.putString("pictureSwap","passed")
            }
            pixels.recycle()
            if(mode=="chat"){
                // Dispatch only to our synthetic dialog, never to another app.
                val t=SystemClock.uptimeMillis()
                fun touch(action:Int)=runOnMainSync {
                    val d=host.resources.displayMetrics.density
                    val ev=android.view.MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,
                        source.decorView.width-46*d,41*d,0)
                    try{source.decorView.dispatchTouchEvent(ev)}finally{ev.recycle()}
                }
                touch(android.view.MotionEvent.ACTION_DOWN)
                val success=held.await(2500,TimeUnit.MILLISECONDS)
                touch(android.view.MotionEvent.ACTION_UP)
                out.putString("longPress",if(success)"passed" else "missed")
                if(success)Thread.sleep(450)
            }
            out.putString(mode,"passed")
            if(mode=="light")check(out.getString("longPress")=="passed")
        }
    }catch(e:Exception){
        out.putString("failureSite",e.stackTrace.firstOrNull{it.fileName=="OrubusChecks.kt"}?.lineNumber.toString())
        throw e
    }finally{runOnMainSync{host.finish()}}
}
