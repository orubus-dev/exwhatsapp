package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.data.Uploads
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.gestures.*
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Message
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

internal class VoiceSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
    override fun close() = Unit
}



private fun elapsed(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
internal fun VoicePlayer(color:Color,seconds:Int,key:String="",message:app.orubus.exwa.data.Message?=null,fileSource:(suspend()->File)?=null,stamp:(@Composable ()->Unit)?=null,portrait:(@Composable ()->Unit)?=null,source:suspend()->ByteArray={error("No audio")}){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val id=remember(key){key.ifBlank{java.util.UUID.randomUUID().toString()}}
    val active=NotePlayback.current?.takeIf{it.key==id}
    if(key.isBlank())DisposableEffect(id){onDispose{NotePlayback.current?.takeIf{it.key==id}?.stopSelf()}}
    var loading by remember(id){mutableStateOf(false)}
    var failed by remember(id){mutableStateOf(false)}
    val position=active?.position?:0
    val duration=active?.duration?:seconds.coerceIn(0,86400)*1000
    val fraction=(position.toFloat()/duration.coerceAtLeast(1)).coerceIn(0f,1f)
    Row(Modifier.widthIn(max=285.dp),verticalAlignment=Alignment.CenterVertically){
        IconButton(enabled=!loading,onClick={
            if(active!=null)active.toggle() else scope.launch{
                loading=true;failed=false
                try{
                    val data=when {
                        message!=null -> NoteInput(message=message)
                        fileSource!=null -> NoteInput(file=fileSource())
                        else -> NoteInput(bytes=source())
                    }
                    ensureActive()
                    NotePlayback.start(ctx,id,data)
                }
                catch(e:CancellationException){throw e}
                catch(_:Exception){failed=true}finally{loading=false}
            }
        }){
            if(loading || active?.ready==false)CircularProgressIndicator(Modifier.size(18.dp),color=color,strokeWidth=2.dp)
            else Icon(if(active?.playing==true)Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if(active?.playing==true)"Pause voice note" else "Play voice note",tint=color,modifier=Modifier.size(32.dp))
        }
        Column(Modifier.weight(1f)){
            Box(Modifier.fillMaxWidth().height(30.dp),contentAlignment=Alignment.Center){
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(24.dp)){
                    val step=size.width/42
                    repeat(42){i->
                        val x=step*(i+.5f)
                        val h=(.16f+.72f*kotlin.math.abs(kotlin.math.sin(i*2.1f)*kotlin.math.cos(i*.3f)))*center.y
                        drawLine(if(i<42*fraction)color else color.copy(alpha=.38f),Offset(x,center.y-h),Offset(x,center.y+h),
                            step*.59f,cap=androidx.compose.ui.graphics.StrokeCap.Round)
                    }
                    drawCircle(Color(0xFF42B9F4),5.5.dp.toPx(),Offset(5.5.dp.toPx()+(size.width-11.dp.toPx()).coerceAtLeast(0f)*fraction,center.y))
                }
                Slider(fraction,{active?.seek(it)},enabled=active?.ready==true,modifier=Modifier.fillMaxWidth(),
                    colors=SliderDefaults.colors(thumbColor=Color.Transparent,activeTrackColor=Color.Transparent,inactiveTrackColor=Color.Transparent,
                        disabledActiveTrackColor=Color.Transparent,disabledInactiveTrackColor=Color.Transparent,disabledThumbColor=Color.Transparent))
            }
            Row(Modifier.fillMaxWidth().padding(end=5.dp),verticalAlignment=Alignment.CenterVertically){
                Text(if(failed)"Retry" else elapsed(if(active!=null)position else duration),Modifier.weight(1f),color=color.copy(alpha=.8f),fontSize=12.sp,lineHeight=16.sp)
                stamp?.invoke()
            }
        }
        if(active!=null)TextButton(onClick=active::speed,modifier=Modifier.width(52.dp),contentPadding=PaddingValues(0.dp)){
            Text(speedLabel(active.rate),color=color)
        }else if(portrait!=null)Box(Modifier.width(52.dp),contentAlignment=Alignment.Center){
            portrait()
            Icon(Icons.Filled.Mic,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.align(Alignment.BottomStart)
                .size(19.dp).background(MaterialTheme.colorScheme.surface,CircleShape).padding(1.dp))
        }else Icon(Icons.Filled.Mic,null,tint=color)
    }
}

internal fun voicePayload(chat:String, seconds:Int, quote:app.orubus.exwa.data.Message?, own:String):JSONObject {
    val payload=JSONObject().put("kind","voice").put("seconds",seconds).put("mime","audio/ogg; codecs=opus")
    if(quote==null)return payload
    val story=quote.chatId=="status@broadcast" && quote.kind=="status" && !quote.fromMe
    require((quote.chatId==chat || story) && quote.id.isNotBlank() && !quote.deleted && (!quote.viewOnce || (!story && quote.kind=="view_once")))
    if(story){
        require(System.currentTimeMillis()-quote.ts in 0L until 86400000L)
        return payload.put("quoteId",quote.id).put("quoteAuthor",chat)
    }
    val author=if(quote.fromMe){
        val number=own.substringBefore('@').substringBefore(':').filter{it.isDigit()}
        require(number.isNotEmpty())
        "$number@s.whatsapp.net"
    }else quote.sender.ifBlank{chat}
    require(author.endsWith("@s.whatsapp.net") || author.endsWith("@lid"))
    return payload.put("quoteId",quote.id).put("quoteAuthor",author)
}

internal enum class VoiceRelease { SEND, LOCK, DISCARD, KEEP }

internal fun voiceRelease(stopping:Boolean,released:Boolean,cancel:Boolean,locked:Boolean,held:Long):VoiceRelease = when {
    stopping && !released -> VoiceRelease.KEEP
    cancel || !released -> VoiceRelease.DISCARD
    stopping -> VoiceRelease.SEND
    locked -> VoiceRelease.KEEP
    held < 350L -> VoiceRelease.LOCK
    else -> VoiceRelease.SEND
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Suppress("DEPRECATION")
@Composable
internal fun VoiceRecorder(chat: String, color: Color, onRecording:(Boolean)->Unit, shareRecording:Boolean, reply:app.orubus.exwa.data.Message?=null, ownNumber:String="", onClip:((OpusNote.Clip)->Unit)?=null, startLocked:Boolean=false, onSent: () -> Unit, onError: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var target by remember(chat) { mutableStateOf<app.orubus.exwa.data.Message?>(null) }
    val currentTarget by rememberUpdatedState(reply)
    var started by remember { mutableLongStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var paused by remember {mutableStateOf(false)}
    var locked by remember {mutableStateOf(false)}
    var amplitudes by remember {mutableStateOf(listOf<Float>())}
    var pausedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(file!=null){onRecording(file!=null)}
    fun discard() {
        paused=false
        locked=false
        amplitudes=emptyList()
        val active=recorder
        recorder=null
        runCatching{active?.release()}
        target=null
        runCatching{file?.delete()}
        file = null
        duration = 0
        error = ""
    }
    fun finish() {
        val recording = recorder ?: return
        if(!paused) duration = (SystemClock.elapsedRealtime()-started).toInt()
        try {
            recording.stop()
            recording.release()
            recorder = null
            if (duration < 500 || (file?.length() ?: 0) < 64) throw IllegalStateException()
        } catch (_: Exception) { discard(); onError("Voice note too short or recording interrupted.") }
    }
    fun submit(once:Boolean) {
        val note=file ?: return
        if(sending || recorder!=null || (once && onClip!=null))return
        sending = true
        error = ""
        scope.launch {
            try {
                if(onClip!=null){
                    val voice=withContext(Dispatchers.IO){OpusNote.normalize(note.readBytes())}
                    if(voice.seconds>60){error="Keep voice status under one minute.";return@launch}
                    onClip(voice);discard();return@launch
                }
                val response = withContext(Dispatchers.IO) {
                    val clip=try { OpusNote.normalize(note.readBytes()) } catch (_:Exception) {
                        return@withContext JSONObject().put("error","Invalid recording")
                    }
                    val p=voicePayload(chat,clip.seconds,target,ownNumber).put("once",once)
                    val staged=Uploads.fresh(ctx,p)
                    try {staged.writeBytes(clip.data);Uploads.queue(ctx,chat,p)}
                    catch(e:Exception){staged.delete();throw e}
                    JSONObject().put("queued",true)
                }
                if(response.optBoolean("queued")){discard();onSent()}
                else error="Couldn’t save recording. Record again."
            } catch (e:kotlinx.coroutines.TimeoutCancellationException) { error="Timed out. Check before retrying." }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Send unconfirmed. Check the chat before retrying." }
            finally { sending = false }
        }
    }

    // Only explicit user gestures may send. Back, lifecycle stops and time limits leave a draft.
    val stopByUser by rememberUpdatedState(newValue = {
        if(recorder!=null){
            finish()
            if(onClip==null && file!=null)submit(false)
        }
    })
    fun start() {
        NotePlayback.current?.stopSelf()
        if(file!=null)return
        if (Build.VERSION.SDK_INT < 29) {
            onError("Recording Opus voice notes requires Android 10 or later.")
            return
        }
        try {
            val temp = File.createTempFile("voice-", ".ogg",ctx.cacheDir)
            target = currentTarget
            file = temp
            val mic = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            recorder = mic
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            mic.setAudioChannels(1)
            mic.setAudioSamplingRate(48000)
            mic.setAudioEncodingBitRate(32000)
            mic.setOutputFile(temp)
            mic.setMaxDuration(300000)
            mic.setOnErrorListener{failed,_,_->
                if(failed===recorder){
                    discard()
                    onError("The microphone was interrupted. Record the note again.")
                }
            }
            mic.prepare()
            mic.start()
            started = SystemClock.elapsedRealtime()
        } catch (_: Exception) { discard(); onError("Can’t access the microphone. Check microphone permission.") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) {locked=true;start()} else onError("Allow microphone access to record a voice note.")
    }
    DisposableEffect(chat) { onDispose { discard() } }
    LaunchedEffect(recorder,shareRecording,paused) {
        if(recorder!=null && shareRecording && !paused) {
            try {
                while(isActive) {
                    sendActivity(chat,"recording")
                    delay(5000)
                }
            } finally { withContext(NonCancellable) { sendActivity(chat,"paused") } }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (recorder != null) finish() }
    LaunchedEffect(started,recorder) {
        while (recorder != null) {
            if(!paused){
                duration = (SystemClock.elapsedRealtime()-started).toInt()
                val peak=runCatching{recorder?.maxAmplitude?:0}.getOrDefault(0)
                amplitudes=(amplitudes+ kotlin.math.sqrt(peak/32768f)).takeLast(36)
            }
            if (duration >= 299000) finish()
            delay(100)
        }
    }
    fun begin() {
        if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)start()
        else runCatching{permission.launch(Manifest.permission.RECORD_AUDIO)}
            .onFailure{onError("Couldn’t request microphone access. Try again.")}
    }
    // The explicit Record voice note action on a call card starts locked.
    // Recomposition, screen restoration and simply opening a card never record.
    LaunchedEffect(chat,startLocked){
        if(startLocked && file==null){
            locked=true
            begin()
        }
    }
    var askDiscard by remember(file){mutableStateOf(false)}
    androidx.activity.compose.BackHandler(enabled=file!=null){
        if(!sending){if(recorder!=null)finish() else askDiscard=true}
    }
    if(askDiscard) AlertDialog(
        onDismissRequest={askDiscard=false},
        title={Text("Discard voice note?")},
        text={Text("This recording hasn’t been sent.")},
        confirmButton={TextButton(onClick={askDiscard=false;discard()}){Text("Discard",color=MaterialTheme.colorScheme.error)}},
        dismissButton={TextButton(onClick={askDiscard=false}){Text("Keep editing")}}
    )
    val note=file
    val iosMic=(LocalIos.current || app.orubus.exwa.ui.theme.LocalCollection.current!=null) && note==null
    Box(Modifier.then(if(note!=null)Modifier.fillMaxWidth() else Modifier.width(if(iosMic)42.dp else 48.dp))) {
        // Keep the pointer receiver mounted when the composer changes size.
        if(note==null || recorder!=null) Box(
            Modifier.align(Alignment.CenterEnd).size(if(iosMic)42.dp else 46.dp).clip(CircleShape)
                .background(if(note==null)Color.Transparent else if(onClip!=null)MaterialTheme.colorScheme.error else color)
                .semantics {
                    role=Role.Button
                    contentDescription=if(note==null)"Record voice note" else if(onClip!=null)"Stop and review" else "Stop and send voice note"
                    onClick { if(recorder==null){locked=true;begin()} else stopByUser();true }
                }.pointerInput(chat){
                    awaitEachGesture {
                        val down=awaitFirstDown()
                        down.consume()
                        val stopping=recorder!=null
                        if(!stopping){locked=false;begin()}
                        var cancel=false
                        var held=0L
                        var released=false
                        var d=Offset.Zero
                        while(true){
                            val change=awaitPointerEvent().changes.firstOrNull{it.id==down.id}?:break
                            if(change.isConsumed)break
                            // The mic moves as the composer expands. Track finger motion only.
                            d+=change.position-change.previousPosition
                            held=change.uptimeMillis-down.uptimeMillis
                            if(!stopping && !locked){
                                if(d.x< -76.dp.toPx()) cancel=true
                                if(d.y< -62.dp.toPx()) locked=true
                            }
                            if(!change.pressed){change.consume();released=true;break}
                            change.consume()
                        }
                        when(voiceRelease(stopping, released, cancel, locked, held)) {
                            VoiceRelease.SEND -> stopByUser()
                            VoiceRelease.DISCARD -> discard()
                            VoiceRelease.LOCK -> locked=true
                            VoiceRelease.KEEP -> Unit
                        }
                    }
                },contentAlignment=Alignment.Center) {
            if(iosMic)LineSymbol("mic",MaterialTheme.colorScheme.onPrimary,modifier=Modifier.size(36.dp).background(color,CircleShape).padding(9.dp))
            else if(note==null)LineSymbol("mic",MaterialTheme.colorScheme.onSurface,modifier=Modifier.size(26.dp)) else Icon(if(onClip!=null)Icons.Filled.Stop else Icons.Filled.Send,null,
                tint=if(onClip!=null)MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary)
        }
        if(note!=null) Column(Modifier.fillMaxWidth().padding(end=if(recorder!=null)50.dp else 0.dp)) {
            if(recorder!=null) {
                Row(verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick={discard()}){Icon(Icons.Filled.Delete,"Discard",tint=MaterialTheme.colorScheme.error)}
                    Text(elapsed(duration),fontSize=14.sp)
                    androidx.compose.foundation.Canvas(Modifier.weight(1f).height(32.dp).padding(horizontal=8.dp)) {
                        val step=size.width/36
                        amplitudes.forEachIndexed {i,v->
                            val h=(v.coerceIn(.05f,1f)*size.height/2)
                            drawLine(color,Offset(step*i,center.y-h),Offset(step*i,center.y+h),step*.58f)
                        }
                    }
                    if(locked && onClip==null)IconButton(onClick={finish()}){
                        Icon(Icons.Filled.Headphones,"Stop and preview without sending")
                    }
                    IconButton(onClick={
                        runCatching {
                            if(paused){recorder?.resume();started+=SystemClock.elapsedRealtime()-pausedAt}
                            else{
                                recorder?.pause()
                                pausedAt=SystemClock.elapsedRealtime()
                                duration=(pausedAt-started).coerceIn(0L,300000L).toInt()
                            }
                            paused=!paused
                        }.onFailure{finish()}
                    }){ Icon(if(paused)Icons.Filled.PlayArrow else Icons.Filled.Pause,if(paused)"Resume" else "Pause") }
                }
                if(!locked)Text("← Cancel     ↑ Lock",fontSize=12.sp,modifier=Modifier.align(Alignment.CenterHorizontally))
            }else {
                if(!sending) VoicePlayer(MaterialTheme.colorScheme.primary,(duration+999)/1000) {
                    withContext(Dispatchers.IO){OpusNote.normalize(note.readBytes()).data}
                }
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={discard()},enabled=!sending){Text("Discard")}
                    var confirmOnce by remember(note) { mutableStateOf(false) }
                    if(confirmOnce)AlertDialog(
                        onDismissRequest={confirmOnce=false},
                        title={Text("Send a listen-once voice note?")},
                        text={Text("The recipient can play this voice note once.")},
                        icon={Icon(Icons.Filled.LooksOne,null)},
                        confirmButton={TextButton(onClick={confirmOnce=false;submit(true)}){Text("Send once")}},
                        dismissButton={TextButton(onClick={confirmOnce=false}){Text("Cancel")}}
                    )
                    Box(Modifier.heightIn(min=48.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .combinedClickable(enabled=!sending,role=Role.Button,
                            onLongClickLabel="Send a listen-once voice note",
                            onLongClick=if(onClip==null)({confirmOnce=true}) else null,
                            onClick={submit(false)})
                        .padding(horizontal=22.dp,vertical=10.dp),contentAlignment=Alignment.Center){
                        Text(if(sending)"Preparing…" else if(onClip!=null)"Use recording" else "Send",
                            color=MaterialTheme.colorScheme.onPrimary,style=MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

internal suspend fun sendActivity(chat:String,state:String) {
    if(!CoreBus.connected) return
    withTimeoutOrNull(1500) {
        runCatching { CoreBus.request("chat.activity",JSONObject().put("chatId",chat).put("state",state)) }
    }
}
