package app.orubus.exwa

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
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
import app.orubus.exwa.ui.screens.DuckPage
import app.orubus.exwa.ui.screens.duckTrusted
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun web(view:View):WebView?{
    if(view is WebView)return view
    if(view is ViewGroup)for(i in 0 until view.childCount)web(view.getChildAt(i))?.let{return it}
    return null
}

// Optional foreground test on the unlinked fixture only. Inspect public voice
// control availability without granting mic access or reading conversations.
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
        val activated=java.util.concurrent.atomic.AtomicBoolean()
        val requested=java.util.concurrent.atomic.AtomicBoolean()
        runOnMainSync{host.setContent{MaterialTheme{
            DuckPage("",voiceCall=true,onVoiceStep={step->
                if(step=="activated")activated.set(true)
                if(step=="consent")out.putString("voiceConsent","shown")
                if(step=="permission")requested.set(true)
            }){}
        }}}
        var loaded=false
        var voice=false
        for(i in 0..88){
            Thread.sleep(500)
            val evaluated=CountDownLatch(1)
            runOnMainSync{
                val v=web(host.window.decorView)
                if(v!=null && v.progress==100 && v.url?.let{duckTrusted(android.net.Uri.parse(it))}==true){
                    loaded=true
                    if(i==44 && activated.get())v.evaluateJavascript("""(() => {
                        const controls=Array.from(document.querySelectorAll('button')).filter(b=>b.getBoundingClientRect().width>0)
                            .map(b=>[b.title,b.ariaLabel,b.innerText].join(' ').trim());
                        return ['agree','continue','start','microphone','voice','cancel','allow','accept','enable','end','mute','dismiss']
                            .filter(word=>controls.some(label=>label.toLowerCase().includes(word))).join(',');
                    })()"""){ out.putString("providerControls",it.take(150)) }
                    v.evaluateJavascript("""Array.from(document.querySelectorAll('button')).some(b =>
                        /voice chat|voice mode|talk to|start voice/i.test([b.title,b.ariaLabel,b.innerText].join(' ')) &&
                        !b.disabled && b.getBoundingClientRect().width>0)"""){
                        voice=it=="true"
                        evaluated.countDown()
                    }
                }else evaluated.countDown()
            }
            evaluated.await(1,TimeUnit.SECONDS)
            if(requested.get())break
        }
        out.putBoolean("trustedVoicePage",loaded)
        out.putBoolean("voiceControl",voice || activated.get())
        out.putBoolean("voiceActivated",activated.get())
        out.putBoolean("microphoneRequested",requested.get())
        optics.getOrThrow()
        check(targetContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
    }finally{runOnMainSync{host.finish()}}
}
