package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.callLens

import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.glassForeground
import app.orubus.exwa.ui.components.ChatAvatar
import app.orubus.exwa.ui.components.portraitSource
import app.orubus.exwa.ui.components.LocalPortraits
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import app.orubus.exwa.ui.theme.LocalPal
import androidx.compose.ui.text.style.TextOverflow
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
import app.orubus.exwa.exwaActivity
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.webrtc.PeerConnection.PeerConnectionState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import org.webrtc.VideoTrack
import java.util.UUID

// Ringing another account on this device can temporarily take audio focus.
// Never write that transient state back into the user's mic or camera choices.
internal data class CallCapture(val muted:Boolean, val camera:Boolean, val suspended:Boolean) {
    val silence get()=muted || suspended
    val showCamera get()=camera && !suspended
}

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
    val incoming:CallWire?=null,val expires:Long=System.currentTimeMillis()+75000L,
    val nativeId:String?=null, val native:Boolean=false)

internal fun matchesNativeOffer(pointer:JSONObject,offer:JSONObject):Boolean =
    offer.optBoolean("native") && offer.optBoolean("ringing") && pointer.optBoolean("ring") &&
    pointer.optString("nativeId").isNotBlank() && offer.optString("id")==pointer.optString("nativeId") &&
    CallWire.direct(pointer.optString("chat")) && offer.optString("chatId")==pointer.optString("chat") &&
    offer.optBoolean("video")==pointer.optBoolean("video")

// Retry only explicit pre-allocation failures from session/calls.rs. An unknown
// result can mean the first offer was already sent, so never replay it.
internal suspend fun startWhatsAppCall(
    request:JSONObject,
    invoke:suspend(String,JSONObject)->JSONObject,
    reconnecting:()->Unit
):JSONObject {
    var nudged=false
    for(attempt in 0..16) {
        currentCoroutineContext().ensureActive()
        val response=invoke("calls.start",request)
        if(response.optBoolean("ok") || attempt==16 ||
            response.optString("error") !in setOf("Calling unavailable while disconnected","Call connection lost"))
            return response
        if(!nudged){
            nudged=true
            reconnecting()
            invoke("session.reconnect",JSONObject())
        }
        delay(500)
    }
    error("Call retries exhausted")
}

internal fun callSetupFailure(result:JSONObject):String = when(result.optString("error")){
    "Another call is active" -> "End the current call before starting another."
    "Another call is ringing" -> "Answer or decline the incoming call first."
    "Invalid WhatsApp number" -> "This contact can’t receive a WhatsApp call."
    "Calling unavailable while disconnected","Call connection lost" -> "WhatsApp is disconnected. Check the linked account and network, then try again."
    else -> "Couldn’t start this WhatsApp call. Check your connection and try again."
}

internal object CallLaunch {
    var minimizedId by mutableStateOf<String?>(null)
    var next by mutableStateOf<Invitation?>(null)
    fun start(chat:Chat,video:Boolean) {
        if(next!=null || chat.isGroup || chat.localMatch || !CallWire.direct(chat.id))return
        next=Invitation(chat.id,chat.name,UUID.randomUUID().toString().replace("-",""),video)
    }
}

private suspend fun Invitation.signal(kind:String,sdp:String=""){
    val wire=CallWire(kind,id,video,sdp)
    val text=wire.encode(plainEnd=incoming==null)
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
    var review by remember{mutableStateOf<String?>(null)}
    var openedAt by remember{mutableLongStateOf(System.currentTimeMillis())}
    DisposableEffect(ctx,lifecycle){
        val activity=ctx.exwaActivity()
        val listener=androidx.core.util.Consumer<android.content.Intent>{intent->
            review=intent.getStringExtra("reviewIncomingCall")
            if(intent.getStringExtra("resumeActiveCall")==current?.id && current!=null)
                CallLaunch.minimizedId=null
        }
        val watcher=LifecycleEventObserver {_,event->
            if(event==Lifecycle.Event.ON_START)openedAt=System.currentTimeMillis()
        }
        activity?.addOnNewIntentListener(listener)
        lifecycle.addObserver(watcher)
        onDispose{
            lifecycle.removeObserver(watcher)
            activity?.removeOnNewIntentListener(listener)
        }
    }
    val names by rememberUpdatedState(rows)
    LaunchedEffect(CallLaunch.next) {
        val next=CallLaunch.next ?: return@LaunchedEffect
        if(current!=null && CallLaunch.minimizedId==current?.id)CallLaunch.minimizedId=null
        if(current==null && next.expires>System.currentTimeMillis()){
            // Never interpret a slow engine startup as consent to send a chat invitation.
            current=next.copy(native=true)
        }
        if(CallLaunch.next===next)CallLaunch.next=null
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(isActive) {
                val ptr=withContext(Dispatchers.IO){CallInbox.load(ctx)}
                // A caller can hang up while the UI is stopped. The engine
                // removes that pointer even if the event never reached us.
                val prior=current
                if(prior?.nativeId!=null && !CallInbox.claimed(prior.id) && ptr?.optString("call")!=prior.id){
                    current=null
                    clear(prior.id)
                }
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
                    if(ptr.has("nativeId")){
                        val token=ptr.getString("call")
                        val offer=runCatching{withTimeout(2000){
                            CoreBus.request("calls.incoming").optJSONObject("result")?.optJSONObject("offer")
                        }}.getOrNull()
                        ensureActive()
                        if(offer!=null && matchesNativeOffer(ptr,offer) && token !in ended && !CallInbox.claimed(token) &&
                            !latest.concealed(chat) && !latest.on("muteCalls",chat) && current==null){
                            current=Invitation(chat,names.firstOrNull{it.id==chat}?.name ?: HistoryReader.title(chat,""),
                                token,offer.optBoolean("video"),expires=ptr.getLong("time")+75000,
                                nativeId=ptr.getString("nativeId"),native=true)
                        }
                        delay(500)
                        continue
                    }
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
        var useNative by remember {mutableStateOf(item.native)}
        val contact=rows.firstOrNull { it.id==item.chat }
        val profile=CameraQuality.selected(options.get(CameraQuality.key))
        val showDetails=review==item.id || item.expires-75000L<=openedAt || !options.on("callBanner",default=true)
        CallPanel(item.copy(native=useNative),contact,profile,showDetails,
            alternative={useNative=!useNative},canSwitch=item.native && item.nativeId==null) {kind,notice->
            if(current?.id==item.id){
                current=null
                clear(item.id)
                if(notice!=null)ctx.notice(notice)
                if(kind!=null)scope.launch {
                    if(!useNative) runCatching{item.signal(kind)}
                    else if(kind=="decline" && item.nativeId!=null){
                        runCatching{CoreBus.request("calls.reject",JSONObject().put("id",item.nativeId))}
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun CallPanel(item:Invitation,contact:Chat?,profile:CameraQuality,showDetails:Boolean,
    alternative:()->Unit,canSwitch:Boolean,finish:(String?,String?)->Unit) {
    val incomingCall=item.incoming!=null || item.nativeId!=null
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
    // The called peer creates the first SDP only after pressing Answer.
    // Legacy EXWA offers already include SDP and receive a normal answer.
    val offerer=item.incoming?.invitation==true
    val acceptance=remember{CompletableDeferred<CallWire>()}
    var answered by remember {mutableStateOf(false)}
    var restartSent by remember {mutableStateOf(false)}
    var restartReceived by remember {mutableStateOf(false)}
    val callScope=rememberCoroutineScope()
    var phase by remember {mutableStateOf("Getting ready…")}
    var connected by remember {mutableStateOf(false)}
    var elapsed by remember {mutableIntStateOf(0)}
    var connectedAt by remember {mutableLongStateOf(0L)}
    var interrupted by remember {mutableStateOf(false)}
    var cameraPaused by remember {mutableStateOf(false)}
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
                PeerConnectionState.CONNECTING->{
                    connected=false
                    phase=if(connectedAt==0L)"Connecting…" else "Reconnecting…"
                }
                PeerConnectionState.CLOSED->close(null,"Call ended")
                PeerConnectionState.DISCONNECTED->{connected=false;phase="Reconnecting…"}
                PeerConnectionState.FAILED->close(if(sent)"end" else null,"Direct connection failed. Try another network.")
                else->Unit
            }
        },onRemote={remote=it})
    }
    var media by remember{mutableStateOf<NativeMedia?>(null)}
    var videoFeed by remember{mutableStateOf<NativeVideo?>(null)}
    var startedNative by remember{mutableStateOf(false)}
    var sharing by remember {mutableStateOf(false)}
    var shareRequest by remember {mutableStateOf(false)}
    val projections=remember { ctx.getSystemService(android.media.projection.MediaProjectionManager::class.java) }
    val shareConsent=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){ response ->
        val requested=shareRequest
        shareRequest=false
        val engine=videoFeed
        val grant=response.data
        if(requested && grant!=null && response.resultCode==android.app.Activity.RESULT_OK &&
            !lifetime.released && connected && engine!=null && !interrupted && !sharing){
            if(!ActiveCallService.projection(item.id,true)){
                ctx.notice("Enable ongoing call notifications before sharing your screen.")
            }else{
                val source=runCatching { projections?.getMediaProjection(response.resultCode,grant) }.getOrNull()
                if(source==null){
                    ActiveCallService.projection(item.id,false)
                    ctx.notice("Couldn’t start screen sharing.")
                }else{
                    camera=false
                    cameraPaused=true
                    sharing=true
                    engine.shareScreen(source){error->
                        sharing=false
                        ActiveCallService.projection(item.id,false)
                        if(error!=null)ctx.notice(error)
                    }
                    CallLaunch.minimizedId=item.id
                }
            }
        }
    }
    fun nativeState(state:String,reason:String?=null){
        if(lifetime.released)return
        if(app.orubus.exwa.BuildConfig.DEBUG && state in setOf("calling","ringing","connecting","connected","ended","failed"))
            android.util.Log.i("ExwaMedia","Call state $state")
        when(state){
            "connected"->{
                if(!connected && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)){
                    videoFeed?.start()
                }
                if(connectedAt==0L)connectedAt=android.os.SystemClock.elapsedRealtime()
                connected=true
                phase="Connected"
            }
            "calling"->if(connectedAt==0L)phase="Calling…"
            "ringing"->if(connectedAt==0L)phase="Ringing…"
            "connecting"->{
                if(sharing)videoFeed?.stopSharing()
                connected=false
                phase=if(connectedAt==0L)"Connecting…" else "Reconnecting…"
            }
            "ended","failed"->close(null,reason?.takeIf{it.isNotBlank()}?.take(120)
                ?:if(state=="failed")"Couldn’t connect this call." else "Call ended")
        }
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result->
        asking=false
        if(lifetime.released)return@rememberLauncherForActivityResult
        if(result[Manifest.permission.RECORD_AUDIO]==true && (!item.video || result[Manifest.permission.CAMERA]==true)){
            if(!incomingCall || CallInbox.claim(item.id))accepted=true
            else close(null,null)
        }else ctx.notice("Allow microphone access"+if(item.video)" and camera access to call." else " to call.")
    }
    fun hangup()=close(when{
        sent->"end"
        incomingCall && (accepted || CallInbox.claim(item.id))->"decline"
        else->null
    },null)
    LaunchedEffect(accepted) {
        if(incomingCall && !accepted){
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
    fun applyFocus(suspendCapture:Boolean){
        if(lifetime.released || interrupted==suspendCapture)return
        interrupted=suspendCapture
        if(interrupted && sharing)videoFeed?.stopSharing()
        if(!interrupted && item.video && camera &&
            (CallLaunch.minimizedId==item.id || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                ctx.checkSelfPermission(Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED)){
            cameraPaused=true
            camera=false
        }
        val capture=CallCapture(muted,camera,interrupted)
        media?.mute(capture.silence) ?: peer.muted(capture.silence)
        if(item.video && camera){
            videoFeed?.let{
                if(capture.showCamera && connected)it.start()
                it.setCamera(capture.showCamera)
            } ?: peer.camera(capture.showCamera)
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
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK->applyFocus(true)
                    AudioManager.AUDIOFOCUS_GAIN->applyFocus(false)
                }
            },android.os.Handler(android.os.Looper.getMainLooper())).build()
    }
    DisposableEffect(lifecycle){
        val watcher=LifecycleEventObserver {_,event->
            if(event==Lifecycle.Event.ON_STOP && accepted) {
                if(item.video && camera) {
                    cameraPaused=true
                    camera=false
                    videoFeed?.setCamera(false) ?: peer.camera(false)
                }
                if(!ActiveCallService.ready(item.id))hangup()
            }
        }
        lifetime.cleanup={
            if(CallLaunch.minimizedId==item.id)CallLaunch.minimizedId=null
            acceptance.cancel()
            media?.close()
            videoFeed?.close()
            if(startedNative){
                startedNative=false
                CoroutineScope(Dispatchers.IO).launch{
                    runCatching{withTimeout(4500){CoreBus.request("calls.end",JSONObject().put("token",item.id))}}
                }
            }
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
    LaunchedEffect(item.native) {
        CoreBus.events.collect {ev->
            if(item.native){
                val data=ev.optJSONObject("data") ?: return@collect
                when(ev.optString("event")){
                    "call.state"->if(data.optString("token")==item.id && startedNative)
                        nativeState(data.optString("state"),data.optString("reason"))
                    "call.alert"->if(!accepted && item.nativeId==data.optString("id") && !data.optBoolean("ringing"))
                        close(null,null)
                }
                return@collect
            }
            if(lifetime.released || ev.optString("event")!="message.new"){return@collect}
            val d=ev.optJSONObject("data") ?: return@collect
            if(!d.optString("body").startsWith(CallWire.PREFIX))return@collect
            val event=CallWire.message(d) ?:return@collect
            if(event.id!=item.id || event.video!=item.video ||
                !CallWire.samePeer(ctx,item.chat,d.optString("chatId")) || lifetime.released)return@collect
            when(event.kind) {
                "accept"->if(accepted && item.incoming==null && sent && !acceptance.isCompleted){
                    acceptance.complete(event)
                }
                "answer"->if(accepted && offerer && !answered && sent) {
                    answered=true
                    try {peer.remote(true,event.sdp)}
                    catch(e:Exception){ensureActive();close("end","Couldn’t connect the answer.")}
                }
                "restart","resume"->if(connectedAt>0L && !restartReceived &&
                    ((event.kind=="restart" && item.incoming==null) ||
                     (event.kind=="resume" && offerer && restartSent))) {
                    restartReceived=true
                    try {
                        peer.remote(offerer,event.sdp)
                        if(!offerer){
                            val answer=peer.describe(true,restart=true)
                            if(!lifetime.released)item.signal("resume",answer)
                        }
                    }catch(e:Exception){ensureActive();close("end","Couldn’t restore the call.")}
                }
                "decline","end"->close(null,if(event.kind=="decline")"Call declined" else "Call ended")
            }
        }
    }
    LaunchedEffect(connected,item.native) {
        if(connected)while(isActive){
            elapsed=((android.os.SystemClock.elapsedRealtime()-connectedAt)/1000L).coerceAtLeast(0).toInt()
            delay(500)
        }
        else {
            if(connectedAt>0L){
                delay(3000)
                // Only the original SDP offerer initiates an ICE restart to
                // prevent glare. One restart per call bounds setup traffic.
                if(offerer && !connected && !restartSent && !lifetime.released){
                    restartSent=true
                    callScope.launch {
                        try {
                            val offer=peer.describe(false,restart=true)
                            if(!lifetime.released)item.signal("restart",offer)
                        }catch(e:Exception){
                            ensureActive()
                            if(!connected)close("end","Couldn’t restore the call.")
                        }
                    }
                }
                delay(22000)
            }else delay((item.expires-System.currentTimeMillis()).coerceIn(0L,75000L))
            if(!connected)close(if(sent)"end" else null,when{
                connectedAt>0L->"Call disconnected. Check your network."
                sent && !item.native && !incomingCall && !acceptance.isCompleted->"No answer. The other person needs an updated EXWA client."
                else->"Call timed out"
            })
        }
    }
    if(!accepted) {
        fun requestMedia(){
            if(asking || lifetime.released)return
            asking=true
            try {
                permissions.launch(if(item.video)arrayOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.CAMERA)
                    else arrayOf(Manifest.permission.RECORD_AUDIO))
            } catch(e:RuntimeException) {
                asking=false
                app.orubus.exwa.engine.CrashNet.recordFailure("Call permission request",e)
                close(if(incomingCall)"decline" else null,"Couldn’t open permission settings. Please try again.")
            }
        }
        if(incomingCall){
            IncomingPresentation(item,contact,showDetails,profile,asking,
                answer=::requestMedia,decline=::hangup,message={
                    hangup()
                    app.orubus.exwa.notify.MessageAlerts.pendingChat.value=item.chat
                })
            return
        }
        AlertDialog(onDismissRequest={hangup()},
            title={Text("Call "+item.name)},
            text={Column{
                if(item.native){
                    Text(if(item.video)"WhatsApp video call" else "WhatsApp voice call")
                    Text("Calls this contact directly on WhatsApp.",
                        style=MaterialTheme.typography.bodyMedium)
                }else Text((if(item.video)"Video" else "Voice")+" · Both people need updated EXWA. "+
                (if(item.incoming==null)"This sends a chat invitation. Media setup begins when they answer. " else "")+
                "Setup messages can appear in WhatsApp. The other caller and Google’s connection service can see your IP address. Video pauses in the background.")
                if(item.video)CallQualityPicker(profile)
                if(canSwitch) TextButton(enabled=!asking,onClick=alternative){
                    Text(if(item.native)"Use an EXWA invitation" else "Use WhatsApp calling")
                }
            }},
            confirmButton={TextButton(enabled=!asking,onClick=::requestMedia){Text(if(item.native)"Call" else "Send call invitation")}},
            dismissButton={TextButton(onClick={hangup()}){
                Text("Cancel")}})
        return
    }
    LaunchedEffect(Unit) {
        try {
            if(lifetime.released)return@LaunchedEffect
            check(System.currentTimeMillis()<item.expires && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if(incomingCall)withContext(Dispatchers.IO){CallInbox.silence(ctx,item.id)}
            if(lifetime.released)return@LaunchedEffect
            focusHeld=audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if(!focusHeld){
                close(if(incomingCall)"decline" else null,"Audio is in use. Try again after the other call ends.")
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
            if(item.native){
                if(app.orubus.exwa.BuildConfig.DEBUG)android.util.Log.i("ExwaMedia","Requesting native call")
                val request=JSONObject().put("token",item.id).put("video",item.video)
                if(incomingCall)request.put("id",item.nativeId) else request.put("to",item.chat)
                phase=if(incomingCall)"Answering…" else "Calling…"
                startedNative=true
                sent=true
                val result=if(incomingCall)CoreBus.request("calls.accept",request) else {
                    if(!CoreBus.connected)app.orubus.exwa.engine.ExEngineService.start(ctx)
                    withTimeoutOrNull(15000){
                        startWhatsAppCall(request,CoreBus::request){phase="Reconnecting to WhatsApp…"}
                    } ?: run {
                        close(null,"WhatsApp didn’t confirm call setup. Check your connection before retrying.")
                        return@LaunchedEffect
                    }
                }
                ensureActive()
                if(lifetime.released)return@LaunchedEffect
                if(result.optJSONObject("result")?.optString("token")!=item.id){
                    close(null,if(incomingCall)"This call is no longer available." else callSetupFailure(result))
                    return@LaunchedEffect
                }
                if(item.video){
                    if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)){
                        close(null,"Open EXWA to start video.");return@LaunchedEffect
                    }
                    videoFeed=NativeVideo(ctx,initialQuality=profile,failure={reason->
                        // A busy or disconnected camera should never terminate audio.
                        if(!lifetime.released && !sharing){
                            camera=false
                            cameraPaused=true
                            videoFeed?.setCamera(false)
                            ctx.notice(reason)
                        }
                    },needKeyframe={media?.requestRemoteKeyframe()})
                    if(!camera || interrupted)videoFeed?.setCamera(false)
                    if(connected)videoFeed?.start()
                }
                if(lifetime.released)return@LaunchedEffect
                val engine=NativeMedia(ctx,item.id,videoFeed,{
                    if(it!="connecting" || connectedAt>0L)nativeState(it)
                },{close(null,it)})
                media=engine
                if(muted || interrupted)engine.mute(true)
                engine.run()
                if(!lifetime.released)close(null,"Call ended")
                return@LaunchedEffect
            }
            val incoming=item.incoming ?:run{
                phase="Sending invitation…"
                sent=true
                item.signal("offer")
                phase="Waiting for an answer…"
                acceptance.await()
            }
            ensureActive()
            if(lifetime.released)return@LaunchedEffect
            check(System.currentTimeMillis()<item.expires)
            if(item.video && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)){
                close(if(sent)"end" else "decline","Return to EXWA to start a video call.")
                return@LaunchedEffect
            }
            phase="Connecting…"
            peer.selectProfile(profile)
            peer.open()
            if(muted || interrupted)peer.muted(true)
            local=peer.local
            if(item.video && (!camera || interrupted))peer.camera(false)
            if(!offerer)peer.remote(false,incoming.sdp)
            val sdp=peer.describe(!offerer)
            ensureActive()
            if(lifetime.released)return@LaunchedEffect
            check(System.currentTimeMillis()<item.expires)
            sent=true
            item.signal(if(offerer)"accept" else "answer",sdp)
        } catch(e:LinkageError) {
            app.orubus.exwa.engine.CrashNet.recordFailure("RTC library",e)
            close(null,"Call engine unavailable on this device. Check your installation.")
        } catch(e:Exception) {
            ensureActive()
            if(lifetime.released)return@LaunchedEffect
            app.orubus.exwa.engine.CrashNet.recordFailure("RTC setup",e)
            if(!connected || item.native)close(if(sent && acceptance.isCompleted)"end" else if(incomingCall)"decline" else null,
                "Couldn’t set up the call. Check your connection and device permissions.")
        }
    }
    fun toggleMute(){
        if(lifetime.released)return
        muted=!muted
        val silence=muted || interrupted
        media?.mute(silence) ?: peer.muted(silence)
    }
    fun minimize(){
        if(lifetime.released)return
        // Never capture the camera invisibly while the user browses chats.
        if(item.video && camera){
            cameraPaused=true
            camera=false
            videoFeed?.setCamera(false) ?: peer.camera(false)
        }
        CallLaunch.minimizedId=item.id
    }
    val caption=if(sharing)"Sharing screen" else if(interrupted && connected)"Audio paused" else if(connected)callElapsed(elapsed) else phase
    if(CallLaunch.minimizedId==item.id){
        val pal=LocalPal.current
        Row(Modifier.glassForeground().zIndex(8f).safeDrawingPadding().padding(horizontal=10.dp,vertical=4.dp)
            .fillMaxWidth().height(56.dp).liquidLens(CircleShape,pal.surface)
            .background(liquidTint(pal.surface),CircleShape).clip(CircleShape)
            .padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).fillMaxHeight().clickable(role=Role.Button,onClickLabel="Return to call"){
                CallLaunch.minimizedId=null
            },verticalAlignment=Alignment.CenterVertically){
                ChatAvatar(contact ?: Chat(item.chat,item.name,"",0L,0),40.dp)
                Spacer(Modifier.width(8.dp))
                Column{
                    Text(item.name,color=pal.text,maxLines=1,overflow=TextOverflow.Ellipsis,
                        style=MaterialTheme.typography.titleSmall)
                    Text(caption,color=if(pal.dark)Color(0xff69eea4) else Color(0xff006338),
                        maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                }
            }
            if(sharing)IconButton(onClick={videoFeed?.stopSharing()}) {
                Icon(Icons.Filled.StopScreenShare,"Stop screen sharing",tint=Color(0xFFDF3045))
            }
            IconButton(onClick=::toggleMute,modifier=Modifier.callLens(active=muted)) {
                Icon(if(muted)Icons.Filled.MicOff else Icons.Filled.Mic,if(muted)"Unmute" else "Mute",tint=pal.text)
            }
            IconButton(onClick=::hangup) {
                Icon(Icons.Filled.CallEnd,"End call",Modifier.size(40.dp).callLens(tint=Color(0xbbe31244))
                    .padding(9.dp),tint=Color.White)
            }
        }
        return
    }
    Dialog(onDismissRequest=::minimize,properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=SecureFlagPolicy.SecureOn,dismissOnClickOutside=false)){
        val callView=androidx.compose.ui.platform.LocalView.current
        DisposableEffect(callView,item.video){
            val wasAwake=callView.keepScreenOn
            if(item.video)callView.keepScreenOn=true
            onDispose{if(item.video)callView.keepScreenOn=wasAwake}
        }
        fun toggleCamera(){
            if(interrupted || lifetime.released || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
            if(!camera && ctx.checkSelfPermission(Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                ctx.notice("Allow camera access to resume video.")
                return
            }
            cameraPaused=false
            camera=!camera
            if(app.orubus.exwa.BuildConfig.DEBUG)
                android.util.Log.i("ExwaMedia",if(camera)"Camera control enabled" else "Camera control disabled")
            videoFeed?.let { if(camera)it.start();it.setCamera(camera) } ?: peer.camera(camera)
        }
        CallSurface(item.video,contact ?: Chat(item.chat,item.name,"",0L,0)){
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=::minimize,modifier=Modifier.callLens()){Icon(Icons.Filled.KeyboardArrowDown,"Minimize call")}
                    Text(item.name,Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall,maxLines=2,
                        overflow=TextOverflow.Ellipsis,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.width(48.dp))
                }
                Text(caption)
                if(bluetooth || headset)Text(if(bluetooth)"Bluetooth audio" else "Headset audio",
                    style=MaterialTheme.typography.bodySmall,color=LocalContentColor.current.copy(alpha=.78f))
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    if(item.video && remote==null)Icon(Icons.Filled.Videocam,null,Modifier.size(74.dp))
                    val native=videoFeed
                    val remoteTrack=remote
                    val localTrack=local
                    if(native!=null || remoteTrack!=null || localTrack!=null){
                        CallPictures(
                            showRemote=native!=null || remoteTrack!=null,
                            showLocal=camera && !interrupted && (native!=null || localTrack!=null)
                        ){ self->
                            if(native!=null)NativeVideoView(native,self,Modifier.fillMaxSize())
                            else (if(self)localTrack else remoteTrack)?.let{Feed(peer,it,self,Modifier.fillMaxSize())}
                        }
                    }
                    if(connected && item.video && !camera && !interrupted && !sharing && !shareRequest){
                        FilledTonalButton(onClick=::toggleCamera,modifier=Modifier.align(Alignment.BottomCenter).padding(8.dp).callLens(),
                            colors=ButtonDefaults.filledTonalButtonColors(containerColor=Color.Transparent,contentColor=Color.White)){
                            Icon(Icons.Filled.VideocamOff,null)
                            Spacer(Modifier.width(8.dp))
                            Text(if(cameraPaused)"Camera paused · Resume video" else "Camera off · Turn video on")
                        }
                    }
                }
                val rail=if(item.video)Modifier.fillMaxWidth() else Modifier
                Row(rail.horizontalScroll(rememberScrollState()).padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                    if(media!=null || local!=null || (!item.video && sent)){
                    CallControl(if(muted)"Unmute" else "Mute",if(muted)Icons.Filled.MicOff else Icons.Filled.Mic,muted,::toggleMute)
                    CallControl(if(speaker)"Earpiece" else "Speaker",if(speaker)Icons.Filled.VolumeUp else Icons.Filled.PhoneInTalk,speaker){
                        if(route(false,!speaker)){speaker=!speaker;bluetooth=false}
                        else ctx.notice("Audio route unavailable.")
                    }
                    if(!sharing && item.video && (videoFeed!=null && connected || local!=null)){
                        CallControl(if(camera)"Stop video" else "Start video",if(camera)Icons.Filled.Videocam else Icons.Filled.VideocamOff,!camera,::toggleCamera)
                        CallQualityPicker(profile,live=true){quality->
                            if(!lifetime.released)videoFeed?.changeQuality(quality) ?: peer.selectProfile(quality)
                        }
                        if(camera)CallControl("Flip",Icons.Filled.FlipCameraIos,false){videoFeed?.switchCamera() ?: peer.flip()}
                    }
                    if(videoFeed!=null && (connected || sharing) && projections!=null){
                        CallControl(if(sharing)"Stop sharing" else "Share screen",
                            if(sharing)Icons.Filled.StopScreenShare else Icons.Filled.ScreenShare,sharing){
                            if(sharing)videoFeed?.stopSharing()
                            else if(!shareRequest && !interrupted && !lifetime.released){
                                if(!ActiveCallService.ready(item.id))ctx.notice("Enable ongoing call notifications before sharing.")
                                else try{
                                    shareRequest=true
                                    shareConsent.launch(projections.createScreenCaptureIntent())
                                }catch(_:RuntimeException){
                                    shareRequest=false
                                    ctx.notice("Screen sharing isn’t available on this device.")
                                }
                            }
                        }
                    }
                    if(videoFeed!=null && connected){
                        CallControl("Rotate view",Icons.Filled.RotateRight,false){videoFeed?.rotateRemote()}
                    }
                    if(android.os.Build.VERSION.SDK_INT>=31)CallControl("Bluetooth",Icons.Filled.Bluetooth,bluetooth){
                        if(route(!bluetooth,false)){bluetooth=!bluetooth;speaker=false}
                        else ctx.notice("Connect a compatible headset or select a different audio output.")
                    }
                    }
                }
                if(!item.video)Spacer(Modifier.height(16.dp))
                Button(onClick={hangup()},modifier=Modifier.heightIn(min=48.dp)
                    .callLens(tint=Color(0x85e31244)),shape=CircleShape,
                    colors=ButtonDefaults.buttonColors(containerColor=liquidTint(Color(0xFFBE233B)),contentColor=Color.White)){
                    Icon(Icons.Filled.CallEnd,null)
                    Spacer(Modifier.width(8.dp))
                    Text("End call")
                }
            }
        }
    }
}

// Keep the call dialog's glass source local to the dialog. Never refract the
// chat beneath it, and keep live camera textures outside the capture pass.
@Composable
internal fun CallSurface(video:Boolean,contact:Chat,incoming:Boolean=false,content:@Composable ()->Unit){
    val preview=portraitSource(contact)
    val portraits=LocalPortraits.current
    var full by remember(contact.id,contact.customPhoto){mutableStateOf<String?>(null)}
    LaunchedEffect(contact.id,contact.customPhoto,portraits){
        if(!contact.customPhoto && portraits!=null && CoreBus.connected){
            full=runCatching{portraits.preview(contact.id,true)}.getOrNull()
        }
    }
    val source=full ?: preview
    val ctx=LocalContext.current
    val image=remember(ctx,source){source?.let{
        coil.request.ImageRequest.Builder(ctx).data(it).size(1080,1080)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED).allowHardware(false).build()
    }}
    app.orubus.exwa.glass.CallGlassScene(backdrop={
        Box(Modifier.fillMaxSize().background(Color(0xff101318)),contentAlignment=Alignment.Center){
            if(image!=null){
                coil.compose.AsyncImage(image,null,Modifier.fillMaxSize().blur(7.dp),
                    contentScale=ContentScale.Crop,alpha=.86f,onError={if(full!=null)full=null})
                if(!incoming)coil.compose.AsyncImage(image,null,Modifier.fillMaxWidth().aspectRatio(1f)
                    .graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}
                    .drawWithCache{
                        val feather=Brush.radialGradient(0f to Color.Black,.58f to Color.Black,
                            .82f to Color.Black.copy(.68f),1f to Color.Transparent,radius=size.minDimension*.5f)
                        onDrawWithContent{drawContent();drawRect(feather,blendMode=BlendMode.DstIn)}
                    },contentScale=ContentScale.Crop)
            }else if(!video && !incoming)ChatAvatar(contact,154.dp)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(.50f),.25f to Color.Black.copy(.14f),
                .50f to Color.Transparent,.72f to Color.Black.copy(.16f),1f to Color.Black.copy(.48f))))
        }
    }){
        CompositionLocalProvider(LocalContentColor provides Color.White){content()}
    }
}

// Each camera owns a stable slot. Changing the primary picture only
// relays out the two textures, without reopening a camera or decoder.
@Composable
internal fun CallPictures(showRemote:Boolean,showLocal:Boolean,content:@Composable (Boolean)->Unit) {
    var selfLarge by remember(showRemote,showLocal){mutableStateOf(false)}
    val both=showRemote && showLocal
    val motion=app.orubus.exwa.features.LocalMotion.current
    BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp))){
        val width=maxWidth
        val height=maxHeight
        val smallWidth=minOf(108.dp,width*.34f,height*.32f)
        val smallHeight=smallWidth*1.48f
        val inset=minOf(12.dp,width*.035f)
        for(self in listOf(false,true)){
            if(if(self)!showLocal else !showRemote)continue
            key(self){
                val small=both && self!=selfLarge
                val fraction by animateFloatAsState(if(small)1f else 0f,
                    tween(if(motion)220 else 0),label="Swap call pictures")
                val shape=RoundedCornerShape((24-6*fraction).dp)
                val tile=Modifier.align(Alignment.BottomEnd).zIndex(if(small)1f else 0f)
                    .offset {
                        val delta=(-inset*fraction).roundToPx()
                        androidx.compose.ui.unit.IntOffset(delta,delta)
                    }
                    .size(width+(smallWidth-width)*fraction,height+(smallHeight-height)*fraction)
                    .clip(shape).background(Color(0xff12151a))
                    .then(if(small)Modifier.border(1.dp,Color.White.copy(alpha=.5f),shape) else Modifier)
                Box(tile){
                    content(self)
                    if(small)Box(Modifier.matchParentSize().semantics {
                        contentDescription=if(self)"Your camera preview" else "Incoming video preview"
                    }.clickable(
                        role=Role.Button,
                        onClickLabel=if(self)"Enlarge your video" else "Enlarge incoming video"
                    ){selfLarge=!selfLarge})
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
            CallTexture(ctx).apply {
                if(!peer.attach(this,track,self))failed=true
            }
        },onRelease={view->peer.detach(view)})
    }
}

internal fun callElapsed(seconds:Int):String {
    val time=seconds.coerceAtLeast(0)
    return if(time>=3600)"%d:%02d:%02d".format(java.util.Locale.ROOT,time/3600,time/60%60,time%60)
        else "%02d:%02d".format(java.util.Locale.ROOT,time/60,time%60)
}

@Composable
internal fun CallControl(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,active:Boolean,action:()->Unit){
    val cs=MaterialTheme.colorScheme
    val glass=app.orubus.exwa.glass.LocalLiquidMode.current
    Column(Modifier.widthIn(min=72.dp).clickable(onClick=action).padding(horizontal=5.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        Icon(icon,null,Modifier.size(52.dp).callLens(active=active)
            .background(liquidTint(if(active)cs.onSurface else cs.surfaceVariant),CircleShape).padding(13.dp),
            tint=if(glass){if(active)Color(0xffbaffeb) else Color.White}
                else if(active)cs.surface else cs.onSurfaceVariant)
        Spacer(Modifier.height(5.dp))
        Text(label,fontSize=13.sp,color=Color.White)
    }
}
