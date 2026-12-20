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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
    } finally {
        pixels.recycle()
        runOnMainSync {
            if(Build.VERSION.SDK_INT>=27)host.setShowWhenLocked(false)
            host.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
