package app.orubus.exwa

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import app.orubus.exwa.glass.CallGlassScene
import app.orubus.exwa.glass.callLens
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import app.orubus.exwa.glass.LocalExwaGlass
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import app.orubus.exwa.glass.ExwaGlassRoot
import app.orubus.exwa.glass.glassForeground
import app.orubus.exwa.glass.glassPanel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

// Measure the GPU output of a synthetic test chart. A separate dialog is
// the sole PixelCopy source. No application screen or user media is sampled.
internal fun Instrumentation.verifyGlassOptics(host: MainActivity, out: Bundle) {
    check(targetContext.packageName.endsWith(".checks64"))
    if (Build.VERSION.SDK_INT < 31) {
        out.putString("glassOptics", "Frost only")
        return
    }
    val ready = CountDownLatch(1)
    lateinit var source: Window
    lateinit var bounds: Rect
    runOnMainSync {
        // A dedicated unlinked fixture may display only the chart while the
        // phone is locked. This does not dismiss the keyguard or open a profile.
        if(Build.VERSION.SDK_INT>=27)host.setShowWhenLocked(true)
        host.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        host.setContent {
            Dialog({}, properties = DialogProperties(
                usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOff
            )) {
                source = (LocalView.current.parent as DialogWindowProvider).window
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ExwaGlassRoot(Modifier.width(236.dp).height(192.dp).onGloballyPositioned {
                        val b = it.boundsInWindow()
                        if (b.width > 0 && b.height > 0) {
                            bounds = Rect(b.left.roundToInt(), b.top.roundToInt(),
                                b.right.roundToInt(), b.bottom.roundToInt())
                            ready.countDown()
                        }
                    }) {
                        // The three identical rows are raw, blurred, then blurred and refracted.
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(Color.Blue)
                            drawRect(Color.Red, Offset(7.dp.toPx(), 0f), Size(7.dp.toPx(), size.height))
                            drawRect(Color.Red, Offset(size.width*.15f, 0f), Size(size.width*.2f, size.height))
                            val stripe = 1.6.dp.toPx()
                            var x = size.width*.39f
                            var light = false
                            while (x < size.width*.61f) {
                                drawRect(if (light) Color.White else Color.Black,
                                    Offset(x, 0f), Size(stripe, size.height))
                                light = !light
                                x += stripe
                            }
                        }
                        Column(Modifier.fillMaxSize().glassForeground()) {
                            Spacer(Modifier.weight(1f))
                            for (bend in listOf(0.dp, 14.dp)) {
                                Box(Modifier.weight(1f).fillMaxWidth().glassPanel(
                                    RoundedCornerShape(22.dp), dark = true,
                                    blur = 2.5.dp, edgeWidth = 20.dp, distort = bend
                                ))
                            }
                        }
                    }
                }
            }
        }
    }
    check(ready.await(8, TimeUnit.SECONDS))
    Thread.sleep(650)
    waitForIdleSync()
    val pixels = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
    try {
        var result = -1
        for(attempt in 1..12) {
            val copied=CountDownLatch(1)
            runOnMainSync {
                try {
                    PixelCopy.request(source, Rect(bounds), pixels, {
                        result = it
                        copied.countDown()
                    }, Handler(Looper.getMainLooper()))
                } catch (_:IllegalArgumentException) {
                    result=PixelCopy.ERROR_SOURCE_INVALID
                    copied.countDown()
                }
            }
            check(copied.await(4,TimeUnit.SECONDS))
            if(result==PixelCopy.SUCCESS)break
            Thread.sleep(200)
        }
        check(result == PixelCopy.SUCCESS) { "Chart copy failed ($result)" }
        fun sample(row: Int, x: Int) = pixels.getPixel(x, (2*row+1)*pixels.height/6)
        fun red(c: Int) = android.graphics.Color.red(c)
        fun blue(c: Int) = android.graphics.Color.blue(c)
        fun contrast(row: Int): Int {
            val window = (pixels.width*43/100..pixels.width*57/100).map { red(sample(row, it)) }
            return window.maxOrNull()!! - window.minOrNull()!!
        }
        val raw = contrast(0)
        val soft = contrast(1)
        val left = sample(2, pixels.width/4)
        val right = sample(2, pixels.width*3/4)
        // Average the red-blue difference along the inner rim. White glints
        // affect both channels, but only a refracting lens pulls in the red bar.
        fun rim(row: Int) = (pixels.width*6/1000..pixels.width*14/1000).map {
            val color = sample(row, it)
            red(color) - blue(color)
        }.average().roundToInt()
        val displacement = rim(2) - rim(1)
        out.putString("glassMeasurements", "raw=$raw blur=$soft rimDelta=$displacement left=${Integer.toHexString(left)} right=${Integer.toHexString(right)}")
        check(raw > 160 && soft < raw/2) { "Backdrop stripes were not softened ($raw -> $soft)" }
        check(red(left) > blue(left)+50 && blue(right) > red(right)+50) { "Backdrop colors hidden" }
        if (Build.VERSION.SDK_INT >= 33) check(displacement > 30) { "No lens displacement ($displacement)" }
        out.putString("glassOptics", "passed")
        // Reuse the controlled window and chart bounds. A neutral light
        // backdrop must stay neutral through the entire refraction band.
        val neutral=CountDownLatch(1)
        val scene=androidx.compose.runtime.mutableStateOf(Color.White)
        runOnMainSync {
            host.setContent {
                Dialog({},properties=DialogProperties(usePlatformDefaultWidth=false,
                    securePolicy=SecureFlagPolicy.SecureOff)){
                    source=(LocalView.current.parent as DialogWindowProvider).window
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                        ExwaGlassRoot(Modifier.width(236.dp).height(192.dp).onGloballyPositioned {
                            val b=it.boundsInWindow()
                            bounds=Rect(b.left.roundToInt(),b.top.roundToInt(),b.right.roundToInt(),b.bottom.roundToInt())
                            neutral.countDown()
                        }){
                            Canvas(Modifier.fillMaxSize()){drawRect(scene.value)}
                            Box(Modifier.fillMaxSize().glassForeground().glassPanel(
                                RoundedCornerShape(32.dp),dark=false,edgeWidth=16.dp,distort=11.dp))
                        }
                    }
                }
            }
        }
        check(neutral.await(8,TimeUnit.SECONDS))
        Thread.sleep(700)
        val copiedLight=CountDownLatch(1)
        var lightResult=-1
        runOnMainSync {
            PixelCopy.request(source,Rect(bounds),pixels,{lightResult=it;copiedLight.countDown()},Handler(Looper.getMainLooper()))
        }
        check(copiedLight.await(4,TimeUnit.SECONDS) && lightResult==PixelCopy.SUCCESS)
        val deviation=(3 until pixels.width/6).maxOf{
            val c=sample(1,it)
            maxOf(kotlin.math.abs(red(c)-blue(c)),kotlin.math.abs(red(c)-android.graphics.Color.green(c)))
        }
        out.putString("lightEdgeDelta",deviation.toString())
        check(deviation<=5 && red(sample(1,pixels.width/2))>165)
        out.putString("neutralRim","passed")
        if(Build.VERSION.SDK_INT>=33){
            fun underGlass(background:Color):Int{
                runOnMainSync{scene.value=background}
                waitForIdleSync()
                Thread.sleep(260)
                val pending=CountDownLatch(1)
                var status=-1
                runOnMainSync{
                    PixelCopy.request(source,Rect(bounds),pixels,{status=it;pending.countDown()},Handler(Looper.getMainLooper()))
                }
                check(pending.await(4,TimeUnit.SECONDS) && status==PixelCopy.SUCCESS)
                return sample(1,pixels.width/2)
            }
            val warm=underGlass(Color.Red)
            val cool=underGlass(Color.Blue)
            val night=underGlass(Color.Black)
            out.putString("adaptationSamples",listOf(warm,cool,night).joinToString{Integer.toHexString(it)})
            check(red(warm)>blue(warm)+35 && blue(cool)>red(cool)+35)
            check(red(night) in 155..225 && kotlin.math.abs(red(night)-blue(night))<5)
            out.putString("liveGlass","passed")
        }

        // Invalidating a child independently must never create a retained
        // child -> backdrop -> child edge, including when the parent redraws.
        val done=CountDownLatch(1)
        val sampled=java.util.concurrent.atomic.AtomicBoolean()
        val draws=java.util.concurrent.atomic.AtomicInteger()
        runOnMainSync{
            host.setContent{
                ExwaGlassRoot(Modifier.fillMaxSize()){
                    val state=checkNotNull(LocalExwaGlass.current)
                    val view=LocalView.current
                    val frame=androidx.compose.runtime.remember{androidx.compose.runtime.mutableIntStateOf(0)}
                    val root=androidx.compose.runtime.remember{androidx.compose.runtime.mutableIntStateOf(0)}
                    Canvas(Modifier.fillMaxSize()){
                        drawRect(if(root.intValue%2==0)Color.Blue else Color.Red)
                    }
                    Box(Modifier.size(154.dp).graphicsLayer().drawBehind{
                        if(state.canSample(view,drawContext.canvas.nativeCanvas))sampled.set(true)
                        draws.incrementAndGet()
                        drawCircle(Color.White,radius=(8+frame.intValue%8).dp.toPx())
                    }.glassPanel(RoundedCornerShape(16.dp),dark=true))
                    androidx.compose.runtime.LaunchedEffect(Unit){
                        repeat(90){n->
                            androidx.compose.runtime.withFrameNanos{}
                            frame.intValue++
                            if(n%3==0)root.intValue++
                        }
                        done.countDown()
                    }
                }
            }
        }
        check(done.await(12,TimeUnit.SECONDS))
        waitForIdleSync()
        check(draws.get()>10 && !sampled.get())
        out.putString("retainedGlass","passed")
        val lensReady=CountDownLatch(1)
        runOnMainSync {
            host.setContent {
                Dialog({}, properties=DialogProperties(usePlatformDefaultWidth=false,securePolicy=SecureFlagPolicy.SecureOff)) {
                    source=(LocalView.current.parent as DialogWindowProvider).window
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                        Box(Modifier.width(236.dp).height(192.dp).onGloballyPositioned {
                            val b=it.boundsInWindow()
                            bounds=Rect(b.left.roundToInt(),b.top.roundToInt(),b.right.roundToInt(),b.bottom.roundToInt())
                            lensReady.countDown()
                        }){
                            CallGlassScene(backdrop={
                                Canvas(Modifier.fillMaxSize()){
                                    drawRect(Color(0xff343434))
                                    drawRect(Color.Red,Offset(size.width*.25f,0f),Size(size.width*.25f,size.height))
                                    drawRect(Color.Blue,Offset(size.width*.50f,0f),Size(size.width*.25f,size.height))
                                }
                            }){
                                Row(Modifier.align(Alignment.Center).horizontalScroll(rememberScrollState())){
                                    Box(Modifier.size(64.dp).graphicsLayer().callLens())
                                }
                            }
                        }
                    }
                }
            }
        }
        check(lensReady.await(6,TimeUnit.SECONDS))
        waitForIdleSync()
        Thread.sleep(450)
        val copiedLens=CountDownLatch(1)
        var lensStatus=-1
        runOnMainSync {
            PixelCopy.request(source,Rect(bounds),pixels,{lensStatus=it;copiedLens.countDown()},Handler(Looper.getMainLooper()))
        }
        check(copiedLens.await(4,TimeUnit.SECONDS) && lensStatus==PixelCopy.SUCCESS)
        val mid=pixels.width/2
        val y=pixels.height/2
        val leftColor=pixels.getPixel(mid-pixels.width/14,y)
        val rightColor=pixels.getPixel(mid+pixels.width/14,y)
        check(red(leftColor)>160 && blue(rightColor)>160)
        val inner=(mid-4..mid+4).count { x->
            val c=pixels.getPixel(x,y)
            red(c)>16 && blue(c)>16
        }
        check(inner>=2){"Call control did not sample across the backdrop boundary"}
        out.putString("scrollingCallLens","passed")

        // Disposable synthetic media only. Do not read pixels from the secure dialog.
        val synthetic=Bitmap.createBitmap(64,32,Bitmap.Config.ARGB_8888)
        synthetic.eraseColor(android.graphics.Color.CYAN)
        val bytes=java.io.ByteArrayOutputStream()
        check(synthetic.compress(Bitmap.CompressFormat.PNG,100,bytes))
        synthetic.recycle()
        val encoded=android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP)
        val opens=java.util.concurrent.atomic.AtomicInteger()
        val rendered=CountDownLatch(1)
        val drawn=CountDownLatch(1)
        val fake=app.orubus.exwa.data.Message("test","test",false,1L,"","view_once",viewOnce=true)
        runOnMainSync {
            host.setContent {
                app.orubus.exwa.ui.screens.ProtectedPhoto(fake,{},false,pictureModifier=Modifier.drawWithContent{
                    drawContent()
                    if(size.width>0 && size.height>0)drawn.countDown()
                },fetch={
                    opens.incrementAndGet()
                    org.json.JSONObject().put("ok",true).put("result",org.json.JSONObject()
                        .put("kind","image").put("photo",encoded))
                }){rendered.countDown()}
            }
        }
        check(rendered.await(5,TimeUnit.SECONDS))
        waitForIdleSync()
        Thread.sleep(300)
        check(opens.get()==1)
        // Secure windows need not expose accessibility text to automation.
        // Verify an actual nonempty draw traversal without taking a screenshot.
        check(drawn.await(4,TimeUnit.SECONDS)){"No protected image drawn"}
        check(opens.get()==1)
        out.putString("securePhotoViewer","passed")
    } finally {
        pixels.recycle()
        runOnMainSync {
            if(Build.VERSION.SDK_INT>=27)host.setShowWhenLocked(false)
            host.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
