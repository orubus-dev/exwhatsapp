package app.orubus.exwa.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.media.*
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.orubus.exwa.exwaActivity
import app.orubus.exwa.features.LocalMotion
import app.orubus.exwa.ui.theme.LocalPal
import com.orubus.duckai.DuckEngine
import kotlinx.coroutines.*

@Suppress("DEPRECATION")
private class LiveOutput(private val manager:AudioManager,interrupted:()->Unit){
    private val previous=manager.mode
    private val oldSpeaker=manager.isSpeakerphoneOn
    private val device=if(Build.VERSION.SDK_INT>=31)manager.communicationDevice else null
    private var held=false
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener{if(held && it<0)interrupted()}.build()
    fun start():Boolean{
        check(previous==AudioManager.MODE_NORMAL)
        held=manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        check(held)
        manager.mode=AudioManager.MODE_IN_COMMUNICATION
        if(device!=null && device.type!=AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            return device.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if(Build.VERSION.SDK_INT<31 && (manager.isBluetoothScoOn || manager.isWiredHeadsetOn))return false
        return route(true)
    }
    fun route(loud:Boolean):Boolean=runCatching{
        if(Build.VERSION.SDK_INT>=31){
            val type=if(loud)AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else
                device?.type?.takeUnless{it==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER} ?: AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            manager.availableCommunicationDevices.firstOrNull{it.type==type}?.let{manager.setCommunicationDevice(it)}==true
        }else {manager.isSpeakerphoneOn=loud;manager.isSpeakerphoneOn==loud}
    }.getOrDefault(false)
    fun close(){
        if(!held)return
        held=false
        runCatching{
            if(Build.VERSION.SDK_INT>=31){
                if(device==null || !manager.setCommunicationDevice(device))manager.clearCommunicationDevice()
            }else manager.isSpeakerphoneOn=oldSpeaker
        }
        runCatching{manager.mode=previous}
        runCatching{manager.abandonAudioFocusRequest(focus)}
    }
}

@Composable
internal fun OrubusVoice(exit:()->Unit,readReply:String?=null,history:org.json.JSONObject?=null,
                         allowMicrosoft:Boolean=false,exchange:(String,String)->Unit){
    val context=LocalContext.current
    val host=context.exwaActivity()
    val palette=LocalPal.current
    val scope=rememberCoroutineScope()
    val complete by rememberUpdatedState(exchange)
    var phase by remember{mutableStateOf(LivePhase.Ready)}
    val slot=app.orubus.exwa.Accounts.slot
    val voices=remember(slot){context.getSharedPreferences("orubus-voice-$slot",android.content.Context.MODE_PRIVATE)}
    var persona by remember(slot){mutableIntStateOf(voices.getInt("persona",1).coerceIn(1,4))}
    var share by remember{mutableStateOf(false)}
    var muted by remember{mutableStateOf(false)}
    var loud by remember{mutableStateOf(false)}
    var note by remember{mutableStateOf("")}
    var transcript by remember{mutableStateOf("")}
    var call by remember{mutableStateOf<OrubusLive?>(null)}
    var output by remember{mutableStateOf<LiveOutput?>(null)}
    var job by remember{mutableStateOf<Job?>(null)}
    var foreground by remember{mutableStateOf(true)}
    var energy by remember{mutableFloatStateOf(0f)}
    var epoch by remember{mutableIntStateOf(0)}
    var chooseReader by remember(readReply){mutableStateOf(false)}
    var reader by remember(readReply){mutableStateOf<MicrosoftReader?>(null)}
    var reading by remember{mutableStateOf(false)}
    fun end(message:String=""){
        epoch++
        reading=false
        job?.cancel();job=null
        call?.close();call=null
        output?.close();output=null
        phase=LivePhase.Ended
        energy=0f
        note=message
    }
    fun start(){
        if(!foreground || host==null || call!=null || reading)return
        if(readReply==null && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            note="Allow microphone access to talk.";return
        }
        val ticket=++epoch
        phase=LivePhase.Connecting
        muted=false
        transcript=""
        note=""
        // The optional reader only receives this explicit Read aloud selection.
        // Never open a microphone, connect a live session or send chat history here.
        val selected=reader
        if(readReply!=null && selected!=null){
            if(!allowMicrosoft){end("Enable exporting to use Microsoft Speech.");return}
            reading=true
            job=scope.launch{
                try{
                    readMicrosoftReply(context,selected,readReply,
                        interrupt={if(ticket==epoch)end("Reading interrupted.")},
                        playing={passage->if(ticket==epoch){
                            phase=LivePhase.Speaking
                            transcript=passage
                        }})
                    if(ticket==epoch)end("Reading complete.")
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(ticket==epoch)end((e as? DocumentSpeechProblem)?.message?:"Microsoft Speech could not read this reply.")
                }
            }
            return
        }
        val text=OrubusTranscript{q,a->if(readReply==null && ticket==epoch)complete(q,a)}
        fun update(next:LivePhase){
            if(ticket!=epoch)return
            when(next){
                LivePhase.Ended->end("Voice session ended. Tap to reconnect.")
                else->phase=next
            }
        }
        val session=OrubusLive(host,phase=::update,event={raw->
            if(ticket==epoch){
                val next=text.receive(raw)
                if(readReply!=null && next==LivePhase.Listening && phase==LivePhase.Speaking){
                    scope.launch{delay(450);if(ticket==epoch)end("Reading complete.")}
                }
                next?.let(::update)
                transcript=text.reply.ifBlank{text.heard}
            }
        })
        call=session
        job=scope.launch{
            try{
                val audio=requireNotNull(context.getSystemService(AudioManager::class.java))
                val sink=LiveOutput(audio){if(ticket==epoch)end("Audio interrupted. Tap to reconnect.")}
                output=sink
                loud=try{sink.start()}catch(_:Exception){end("Audio is in use. Finish the other call first.");return@launch}
                withTimeout(55000){session.connect(readReply,history.takeIf{share},persona)}
                var last=0.0
                var disconnected=0
                while(isActive && ticket==epoch){
                    delay(250)
                    if(phase==LivePhase.Reconnecting)disconnected++ else disconnected=0
                    if(disconnected>=40){end("Connection lost. Tap to reconnect.");break}
                    val current=withTimeoutOrNull(1500){session.energy()} ?: continue
                    energy=kotlin.math.sqrt((current-last).coerceAtLeast(0.0)*100).coerceAtMost(1.0).toFloat()
                    last=current
                }
            }catch(_:TimeoutCancellationException){if(ticket==epoch)end("Voice timed out. Tap to reconnect.")}
            catch(e:CancellationException){throw e}
            catch(e:DuckEngine.DuckException){
                if(ticket==epoch)end(when(e.status){
                    401,403,418->"The voice service declined this session. No audio was sent."
                    429->"Voice usage limit reached. Try again later."
                    else->"The voice service is unavailable (HTTP ${e.status})."
                })
            }catch(_:LinkageError){if(ticket==epoch)end("Voice is unavailable on this device.")}
            catch(_:Exception){if(ticket==epoch)end("Couldn’t connect to live voice. Check your network and retry.")}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it)start()else note="Microphone permission is needed for live voice."
    }
    DisposableEffect(Unit){onDispose{foreground=false;end()}}
    LaunchedEffect(allowMicrosoft){
        if(!allowMicrosoft){
            if(reading)end("Reading stopped.")
            reader=null
            chooseReader=false
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP){foreground=false;if(call!=null || reading)end("Voice stopped while EXWA was in the background.")}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){foreground=true}
    BackHandler{end();exit()}
    val active=call!=null || reading
    if(chooseReader && readReply!=null && allowMicrosoft){
        CloudReaderSettings(reader,true,true,dismiss={chooseReader=false},choose={
            reader=it
            chooseReader=false
            note=""
            phase=LivePhase.Ready
        })
    }
    val accent by animateColorAsState(if(muted)palette.textDim else MaterialTheme.colorScheme.primary,label="Voice accent")
    val scale by animateFloatAsState(if(LocalMotion.current)1f+.13f*energy else 1f,label="Voice level")
    val label=when(phase){
        LivePhase.Ready->if(readReply==null)"Ready to talk?" else "Read this reply?"
        LivePhase.Connecting->"Connecting…"
        LivePhase.Reconnecting->"Reconnecting…"
        LivePhase.Listening->if(readReply!=null)"Connected" else if(muted)"Microphone muted" else "Listening"
        LivePhase.Hearing->"Listening"
        LivePhase.Thinking->"Thinking"
        LivePhase.Speaking->"Speaking"
        LivePhase.Ended->if(readReply==null)"Call ended" else "Read aloud"
    }
    Column(Modifier.fillMaxSize().background(palette.bg).safeDrawingPadding().padding(20.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        Text("Orubus Voice",color=palette.text,style=MaterialTheme.typography.titleMedium)
        val scroll=rememberScrollState()
        LaunchedEffect(transcript){scroll.scrollTo(scroll.maxValue)}
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center){
            Box(Modifier.padding(22.dp).size(210.dp).scale(scale).background(
                Brush.radialGradient(listOf(accent.copy(.5f),accent.copy(.15f),accent.copy(0f))),CircleShape),
                contentAlignment=Alignment.Center){
                repeat(3){i->Box(Modifier.size((130+i*22).dp).scale(1f+(scale-1f)*i).border(1.dp,accent.copy(.3f-.08f*i),CircleShape))}
                CompanionFace(Modifier.size(112.dp),thinking=phase==LivePhase.Thinking || phase==LivePhase.Connecting,
                    answering=phase==LivePhase.Speaking)
            }
            Text(label,color=palette.text,style=MaterialTheme.typography.headlineSmall)
            Text(note.ifBlank{when{
                !active && readReply!=null && reader!=null->"Read aloud sends this reply to Microsoft Azure Speech. Your microphone stays off."
                !active && readReply!=null->"Only this reply is sent to the voice service. Your microphone stays off."
                !active->"Starting a call shares microphone audio with the voice service."
                else->transcript
            }},
                Modifier.padding(16.dp),color=palette.textDim,textAlign=TextAlign.Center)
        }
        if(!active && reader==null){
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(8.dp,Alignment.CenterHorizontally)){
                for(index in 1..4) FilterChip(selected=index==persona,onClick={
                    persona=index
                    voices.edit().putInt("persona",index).apply()
                },label={Text("Voice $index")})
            }
        }
        if(!active && readReply==null && history!=null){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Include the last ${history.getJSONArray("messages").length()/2} text exchanges",Modifier.weight(1f),color=palette.text)
                Switch(checked=share,onCheckedChange={share=it})
            }
        }
        if(!active && readReply!=null && allowMicrosoft){
            TextButton({chooseReader=true}){
                Icon(Icons.Default.Settings,"Choose reader")
                Spacer(Modifier.width(8.dp))
                Text(if(reader==null)"Orubus Voice" else "Microsoft Speech")
            }
        }
        if(!active)Button(onClick={
            if(readReply!=null || context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)start()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        },modifier=Modifier.heightIn(min=50.dp)){Text(if(readReply!=null)"Read aloud" else if(phase==LivePhase.Ready)"Start voice call" else "Reconnect")}
        Row(Modifier.fillMaxWidth().padding(vertical=16.dp),horizontalArrangement=Arrangement.SpaceEvenly){
            if(active && !reading){
                if(readReply==null)FilledTonalIconButton({muted=!muted;call?.mute(muted)},Modifier.size(56.dp)){
                    Icon(if(muted)Icons.Default.MicOff else Icons.Default.Mic,if(muted)"Unmute" else "Mute")
                }
                FilledTonalIconButton({
                    if(output?.route(!loud)==true){loud=!loud;note=""}
                    else note="Audio route unavailable."
                },Modifier.size(56.dp)){
                    Icon(if(loud)Icons.Default.VolumeUp else Icons.Default.PhoneInTalk,if(loud)"Use headset or earpiece" else "Use speaker")
                }
            }
            FilledIconButton({end();exit()},Modifier.size(56.dp),
                colors=IconButtonDefaults.filledIconButtonColors(containerColor=MaterialTheme.colorScheme.error)){
                Icon(when{reading->Icons.Default.Stop;active->Icons.Default.CallEnd;else->Icons.Default.Close},
                    if(readReply!=null)"Close Read aloud" else "Close voice chat")
            }
        }
    }
}

private suspend fun readMicrosoftReply(context:android.content.Context,reader:MicrosoftReader,text:String,
                                       interrupt:()->Unit,playing:(String)->Unit){
    val audio=context.getSystemService(AudioManager::class.java)
        ?:throw DocumentSpeechProblem("Audio output is unavailable.")
    val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(readingAudio)
        .setOnAudioFocusChangeListener({if(it<0)interrupt()},android.os.Handler(android.os.Looper.getMainLooper())).build()
    if(audio.mode!=AudioManager.MODE_NORMAL || audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        throw DocumentSpeechProblem("Audio is in use. Finish the other call first.")
    try{
        var index=0
        while(index<text.length){
            currentCoroutineContext().ensureActive()
            val end=readerChunkEnd(text,index)
            val passage=text.substring(index,end)
            if(passage.isNotBlank())reader.read(passage,1f,1f,1f){playing(passage)}
            index=end
        }
    }finally{
        audio.abandonAudioFocusRequest(focus)
    }
}
