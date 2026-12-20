package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.liquidTint

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import android.Manifest
import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.orubus.exwa.call.*
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.webrtc.PeerConnection.PeerConnectionState
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.util.UUID

// End may arrive from the foreground notification or RTC while the Activity
// recomposer is paused. Never defer camera or microphone release to recomposition.
internal class CallLifetime {
    var released=false
        private set
    var cleanup:(()->Unit)?=null
    fun release():Boolean {
        if(released)return false
        released=true
        val action=cleanup
        cleanup=null
        action?.invoke()
        return true
    }
}

internal data class Invitation(val chat:String,val name:String,val id:String,val video:Boolean,
    val incoming:CallWire?=null,val expires:Long=System.currentTimeMillis()+75000L)

internal object CallLaunch {
    var next by mutableStateOf<Invitation?>(null)
    fun start(chat:Chat,video:Boolean) {
        if(next!=null || chat.isGroup || chat.localMatch || !CallWire.direct(chat.id))return
        next=Invitation(chat.id,chat.name,UUID.randomUUID().toString().replace("-",""),video)
    }
}

private suspend fun Invitation.signal(kind:String,sdp:String=""){
    val wire=CallWire(kind,id,video,sdp)
    val text=wire.encode()
    check(CallWire.direct(chat) && CallWire.decode(text)==wire)
    val response=CoreBus.request("messages.send",JSONObject().put("to",chat).put("text",text))
    check(response.optBoolean("ok"))
}

@Composable
internal fun DirectCallHost(options:ExwaPrefs.Options,rows:List<Chat>,history:HistoryReader) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var current by remember {mutableStateOf<Invitation?>(null)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    // Suppress a stale pointer already read by the poller while a call was
    // being declined. Keep the bounded set local to this account's host.
    val ended=remember{linkedSetOf<String>()}
    fun clear(id:String){
        ended.add(id)
        if(ended.size>32)ended.remove(ended.first())
        scope.launch(Dispatchers.IO){CallInbox.dismiss(ctx,id)}
    }
    val latest by rememberUpdatedState(options)
    val names by rememberUpdatedState(rows)
    LaunchedEffect(CallLaunch.next) {
        val next=CallLaunch.next ?: return@LaunchedEffect
        CallLaunch.next=null
        if(current==null && next.expires>System.currentTimeMillis())current=next
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(isActive) {
                val ptr=withContext(Dispatchers.IO){CallInbox.load(ctx)}
                if(ptr!=null && ptr.optString("call") in ended){
                    withContext(Dispatchers.IO){CallInbox.dismiss(ctx,ptr.optString("call"))}
                    delay(1000)
                    continue
                }
                if(ptr!=null && !ptr.optBoolean("ring") && current?.id==ptr.optString("call") &&
                    current?.chat==ptr.optString("chat")) {
                    current=null
                    clear(ptr.optString("call"))
                }
                if(ptr!=null && ptr.optBoolean("ring") && current==null) {
                    val chat=ptr.optString("chat")
                    val offer=runCatching{history.incoming(chat,ptr.getString("id"))}.getOrNull()
                    if(offer!=null && offer.id !in ended && !CallInbox.claimed(offer.id) && offer.kind=="offer" && offer.id==ptr.optString("call") &&
                        !latest.concealed(chat) && !latest.on("muteCalls",chat) && current==null) {
                        current=Invitation(chat,names.firstOrNull{it.id==chat}?.name ?: HistoryReader.title(chat,""),
                            offer.id,offer.video,offer,ptr.optLong("time")+75000)
                    }
                }
                delay(1000)
            }
        }
    }
    val item=current ?:return
    key(item.id) {
        CallPanel(item) {kind,notice->
            if(current?.id==item.id){
                current=null
                clear(item.id)
                if(notice!=null)ctx.notice(notice)
                if(kind!=null)scope.launch {runCatching{item.signal(kind)}}
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun CallPanel(item:Invitation,finish:(String?,String?)->Unit) {
    val ctx=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val audio=remember{ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager}
    val oldMode=remember{runCatching{audio.mode}.getOrDefault(AudioManager.MODE_NORMAL)}
    val oldRoute=remember { if(android.os.Build.VERSION.SDK_INT>=31)runCatching{audio.communicationDevice}.getOrNull() else null }
    var bluetooth by remember {mutableStateOf(false)}
    fun route(bt:Boolean,loud:Boolean):Boolean = runCatching {
        if(android.os.Build.VERSION.SDK_INT>=31) {
            val device=audio.availableCommunicationDevices.firstOrNull { d ->
                when {
                    bt -> d.type==android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                          d.type==android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                    loud -> d.type==android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    else -> d.type==android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
            }
            device!=null && audio.setCommunicationDevice(device)
        } else if(!bt) {audio.isSpeakerphoneOn=loud;true} else false
    }.getOrDefault(false)
    val oldSpeaker=remember{runCatching{audio.isSpeakerphoneOn}.getOrDefault(false)}
    var speaker by remember {mutableStateOf(item.video)}
    var headset by remember {mutableStateOf(false)}
    var muted by remember {mutableStateOf(false)}
    var camera by remember {mutableStateOf(true)}
    var accepted by remember {mutableStateOf(false)}
    var asking by remember {mutableStateOf(false)}
    var sent by remember {mutableStateOf(false)}
    var answered by remember {mutableStateOf(false)}
    var phase by remember {mutableStateOf("Getting ready…")}
    var connected by remember {mutableStateOf(false)}
    var elapsed by remember {mutableIntStateOf(0)}
    var connectedAt by remember {mutableLongStateOf(0L)}
    var interrupted by remember {mutableStateOf(false)}
    var remote by remember {mutableStateOf<VideoTrack?>(null)}
    var local by remember {mutableStateOf<VideoTrack?>(null)}
    val latestFinish by rememberUpdatedState(finish)
    val lifetime=remember{CallLifetime()}
    fun close(kind:String?,notice:String?){
        if(lifetime.release())latestFinish(kind,notice)
    }
    val peer=remember {
        DirectPeer(ctx,item.video,state={s->
            when(s) {
                PeerConnectionState.CONNECTED->{
                    if(connectedAt==0L)connectedAt=android.os.SystemClock.elapsedRealtime()
                    connected=true
                    phase="Connected"
                }
                PeerConnectionState.CONNECTING->phase="Connecting…"
                PeerConnectionState.DISCONNECTED->{connected=false;phase="Reconnecting…"}
                PeerConnectionState.FAILED->close(if(sent)"end" else null,"Direct connection failed. Try another network.")
                else->Unit
            }
        },onRemote={remote=it})
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result->
        asking=false
        if(lifetime.released)return@rememberLauncherForActivityResult
        if(result[Manifest.permission.RECORD_AUDIO]==true && (!item.video || result[Manifest.permission.CAMERA]==true)){
            if(item.incoming==null || CallInbox.claim(item.id))accepted=true
            else close(null,null)
        }else ctx.notice("Allow microphone access"+if(item.video)" and camera access to call." else " to call.")
    }
    fun hangup()=close(when{
        sent->"end"
        item.incoming!=null && (accepted || CallInbox.claim(item.id))->"decline"
        else->null
    },null)
    LaunchedEffect(accepted) {
        if(item.incoming!=null && !accepted){
            while(isActive && !lifetime.released && !CallInbox.claimed(item.id))delay(350)
            if(!accepted && !lifetime.released)close(null,null)
        }
    }
    var focusHeld by remember {mutableStateOf(false)}
    // Android switches devices asynchronously and can override our request
    // when a headset disconnects. Always display the actual route.
    if(android.os.Build.VERSION.SDK_INT>=31 && focusHeld){
        DisposableEffect(audio){
            val listener=AudioManager.OnCommunicationDeviceChangedListener { device ->
                if(!lifetime.released){
                    val type=device?.type
                    bluetooth=type==android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        type==android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                    headset=type==android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        type==android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        type==android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                    speaker=type==android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
            }
            val registered=runCatching{
                audio.addOnCommunicationDeviceChangedListener(ctx.mainExecutor,listener)
                true
            }.getOrDefault(false)
            onDispose{if(registered)runCatching{audio.removeOnCommunicationDeviceChangedListener(listener)}}
        }
    }
    val focus=remember {
        android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener({change->
                if(focusHeld)when(change){
                    AudioManager.AUDIOFOCUS_LOSS->hangup()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK->{
                        interrupted=true
                        muted=true
                        peer.muted(true)
                        if(item.video && camera){camera=false;peer.camera(false)}
                    }
                    AudioManager.AUDIOFOCUS_GAIN->interrupted=false
                }
            },android.os.Handler(android.os.Looper.getMainLooper())).build()
    }
    DisposableEffect(lifecycle){
        val watcher=LifecycleEventObserver {_,event->
            if(event==Lifecycle.Event.ON_STOP && accepted) {
                if(item.video && camera) {camera=false;peer.camera(false)}
                if(!ActiveCallService.ready(item.id))hangup()
            }
        }
        lifetime.cleanup={
            peer.close()
            runCatching{ActiveCallService.finish(ctx,item.id)}.onFailure{
                app.orubus.exwa.engine.CrashNet.recordFailure("Stop ongoing call",it)
            }
            if(focusHeld){
                focusHeld=false
                runCatching{ audio.abandonAudioFocusRequest(focus) }
                runCatching {
                    if(android.os.Build.VERSION.SDK_INT>=31) {
                        // Release only our communication route. Re-selecting
                        // the previous device would leave a stale routing claim.
                        audio.clearCommunicationDevice()
                    } else audio.isSpeakerphoneOn=oldSpeaker
                }
                runCatching{audio.mode=oldMode}
            }
        }
        lifecycle.addObserver(watcher)
        onDispose {
            lifecycle.removeObserver(watcher)
            lifetime.release()
        }
    }
    LaunchedEffect(Unit) {
        CoreBus.events.collect {ev->
            if(lifetime.released || ev.optString("event")!="message.new"){return@collect}
            val d=ev.optJSONObject("data") ?: return@collect
            if(!d.optString("body").startsWith(CallWire.PREFIX))return@collect
            val event=CallWire.message(d) ?:return@collect
            if(event.id!=item.id || event.video!=item.video ||
                !CallWire.samePeer(ctx,item.chat,d.optString("chatId")) || lifetime.released)return@collect
            when(event.kind) {
                "answer"->if(accepted && item.incoming==null && !answered && sent) {
                    answered=true
                    try {peer.remote(true,event.sdp)}
                    catch(e:Exception){ensureActive();close(null,"Couldn’t connect the answer.")}
                }
                "decline","end"->close(null,if(event.kind=="decline")"Call declined" else "Call ended")
            }
        }
    }
    LaunchedEffect(connected) {
        if(connected)while(isActive){
            elapsed=((android.os.SystemClock.elapsedRealtime()-connectedAt)/1000L).coerceAtLeast(0).toInt()
            delay(500)
        }
        else {
            delay(if(connectedAt>0)15000 else (item.expires-System.currentTimeMillis()).coerceIn(0L,75000L))
            if(!connected)close(if(sent)"end" else null,"Call timed out")
        }
    }
    if(!accepted) {
        AlertDialog(onDismissRequest={hangup()},
            title={Text((if(item.incoming==null)"Call " else "Incoming call from ")+item.name)},
            text={Text((if(item.video)"Video" else "Voice")+" · Both people need updated exwa. Background audio requires call notifications. Video pauses when you leave. Setup messages can appear in WhatsApp. The other caller and Google’s connection service can see your IP address.")},
            confirmButton={TextButton(enabled=!asking,onClick={
                asking=true
                try {
                    permissions.launch(if(item.video)arrayOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.CAMERA)
                        else arrayOf(Manifest.permission.RECORD_AUDIO))
                } catch(e:RuntimeException) {
                    asking=false
                    app.orubus.exwa.engine.CrashNet.recordFailure("Call permission request",e)
                    close(if(item.incoming!=null)"decline" else null,"Couldn’t open permission settings. Please try again.")
                }
            }){Text(if(item.incoming==null)"Call in exwa" else "Answer")}},
            dismissButton={TextButton(onClick={hangup()}){
                Text(if(item.incoming==null)"Cancel" else "Decline")}})
        return
    }
    LaunchedEffect(Unit) {
        try {
            if(lifetime.released)return@LaunchedEffect
            check(System.currentTimeMillis()<item.expires && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if(item.incoming!=null)withContext(Dispatchers.IO){CallInbox.silence(ctx,item.id)}
            if(lifetime.released)return@LaunchedEffect
            focusHeld=audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if(!focusHeld){
                close(if(item.incoming!=null)"decline" else null,"Audio is in use. Try again after the other call ends.")
                return@LaunchedEffect
            }
            audio.mode=AudioManager.MODE_IN_COMMUNICATION
            if(oldRoute?.type in listOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)){
                bluetooth=true
                speaker=false
            } else if(oldRoute?.type in listOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,android.media.AudioDeviceInfo.TYPE_USB_HEADSET)){
                headset=true
                speaker=false
            } else if(speaker) speaker=route(false,true)
            if(!ActiveCallService.start(ctx,item.id){hangup()})
                ctx.notice("Keep EXWA open for this call. Enable call notifications for background audio.")
            peer.open()
            local=peer.local
            if(item.video && !camera)peer.camera(false)
            if(item.incoming!=null)peer.remote(false,item.incoming.sdp)
            val sdp=peer.describe(item.incoming!=null)
            ensureActive()
            check(System.currentTimeMillis()<item.expires)
            sent=true
            phase=if(item.incoming==null)"Calling…" else "Connecting…"
            item.signal(if(item.incoming==null)"offer" else "answer",sdp)
        } catch(e:LinkageError) {
            app.orubus.exwa.engine.CrashNet.recordFailure("RTC library",e)
            close(null,"Call engine unavailable on this device. Check your installation.")
        } catch(e:Exception) {
            ensureActive()
            app.orubus.exwa.engine.CrashNet.recordFailure("RTC setup",e)
            if(!connected)close(if(item.incoming!=null)"decline" else null,
                "Couldn’t set up the call. Check your connection and device permissions.")
        }
    }
    Dialog(onDismissRequest={hangup()},properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=SecureFlagPolicy.SecureOn,dismissOnClickOutside=false)){
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Text(item.name,style=MaterialTheme.typography.headlineSmall,maxLines=2)
                Text(if(interrupted)"Audio interrupted · Microphone muted" else if(connected)"%02d:%02d".format(elapsed/60,elapsed%60) else phase)
                if(bluetooth || headset)Text(if(bluetooth)"Bluetooth audio" else "Headset audio",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    if(remote==null)Icon(if(item.video)Icons.Filled.Videocam else Icons.Filled.Phone,null,Modifier.size(74.dp))
                    remote?.let{Feed(peer,it,false,Modifier.fillMaxSize())}
                    if(camera)local?.let{Feed(peer,it,true,Modifier.align(Alignment.BottomEnd).size(104.dp,140.dp))}
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                    if(local!=null || (!item.video && sent)){
                    CallControl(if(muted)"Unmute" else "Mute",if(muted)Icons.Filled.MicOff else Icons.Filled.Mic,muted){if(!interrupted){muted=!muted;peer.muted(muted)}}
                    CallControl(if(speaker)"Earpiece" else "Speaker",if(speaker)Icons.Filled.VolumeUp else Icons.Filled.PhoneInTalk,speaker){
                        if(route(false,!speaker)){speaker=!speaker;bluetooth=false}
                        else ctx.notice("Audio route unavailable.")
                    }
                    if(android.os.Build.VERSION.SDK_INT>=31)CallControl("Bluetooth",Icons.Filled.Bluetooth,bluetooth){
                        if(route(!bluetooth,false)){bluetooth=!bluetooth;speaker=false}
                        else ctx.notice("Connect a compatible headset or select a different audio output.")
                    }
                    }
                    if(item.video && local!=null){
                        CallControl(if(camera)"Video off" else "Video on",if(camera)Icons.Filled.Videocam else Icons.Filled.VideocamOff,!camera){if(!interrupted){camera=!camera;peer.camera(camera)}}
                        if(camera)CallControl("Flip",Icons.Filled.FlipCameraIos,false){peer.flip()}
                    }
                }
                Button(onClick={hangup()},shape=CircleShape,colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFBE233B),contentColor=Color.White)){
                    Icon(Icons.Filled.CallEnd,null)
                    Spacer(Modifier.width(8.dp))
                    Text("End call")
                }
            }
        }
    }
}

@Composable
private fun Feed(peer:DirectPeer,track:VideoTrack,self:Boolean,modifier:Modifier) {
    key(track){
        var failed by remember { mutableStateOf(false) }
        if(failed) {
            Box(modifier,contentAlignment=Alignment.Center){Text("Video unavailable")}
        } else AndroidView(modifier=modifier,factory={ctx->
            SurfaceViewRenderer(ctx).apply {
                if(!peer.attach(this,track,self))failed=true
            }
        },onRelease={view->peer.detach(view)})
    }
}

@Composable
private fun CallControl(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,active:Boolean,action:()->Unit){
    val cs=MaterialTheme.colorScheme
    Column(Modifier.widthIn(min=72.dp).clickable(onClick=action).padding(horizontal=5.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        Icon(icon,null,Modifier.size(52.dp).liquidLens(CircleShape,cs.surfaceVariant).background(if(active)cs.onSurface else liquidTint(cs.surfaceVariant),CircleShape).padding(13.dp),
            tint=if(active)cs.surface else cs.onSurfaceVariant)
        Text(label,fontSize=13.sp)
    }
}
