package app.orubus.exwa

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import app.orubus.exwa.glass.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
internal fun Instrumentation.exerciseSurfaces(out:Bundle,opticsOnly:Boolean=false){
    check(targetContext.packageName.endsWith(".checks64"))
    val host=startActivitySync(Intent(targetContext,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    try{
        val optics=runCatching{verifyGlassOptics(host,out)}
        optics.exceptionOrNull()?.let{out.putString("opticsError",it.message?.take(120))}
        out.putBoolean("opticsVerified",optics.isSuccess)
        if(opticsOnly){optics.getOrThrow();return}
        check(!host.isDestroyed)
        for(mode in listOf("Alert","Menu","Sheet")){
            val ready=CountDownLatch(1)
            runOnMainSync{
                host.setContent{
                    MaterialTheme(colorScheme=if(mode=="Sheet")lightColorScheme() else darkColorScheme()){
                        ExwaGlassRoot(Modifier.fillMaxSize()){
                            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                                Color(0xff0d3042),Color(0xff3776c9),Color(0xffffd980)))))
                            val mark=Modifier.onGloballyPositioned{if(it.size.width>0 && it.size.height>0)ready.countDown()}
                            when(mode){
                                "Alert"->LiquidAlertDialog({},confirmButton={TextButton({}){Text("Done")}},
                                    title={Text("Voice reply",mark)},text={Text("Hold the microphone to record a reply.")})
                                "Menu"->LiquidDropdownMenu(true,{}){
                                    DropdownMenuItem(text={Text("Save to device",mark)},onClick={})
                                    DropdownMenuItem(text={Text("Forward")},onClick={})
                                }
                                "Sheet"->LiquidModalBottomSheet({}){
                                    Text("Status privacy",mark.padding(32.dp))
                                    Spacer(Modifier.height(140.dp))
                                }
                            }
                        }
                    }
                }
            }
            check(ready.await(8,TimeUnit.SECONDS))
            Thread.sleep(850)
            waitForIdleSync()
            check(!host.isDestroyed)
            out.putString("glass$mode","laid out")
        }
        check(!app.orubus.exwa.call.ActiveCallService.start(host,"denied-test"){error("No call")})
        check(!app.orubus.exwa.call.ActiveCallService.ready("denied-test"))
        out.putString("backgroundMicDenied","passed")
        optics.getOrThrow()
    }finally{runOnMainSync{host.finish()}}
}
