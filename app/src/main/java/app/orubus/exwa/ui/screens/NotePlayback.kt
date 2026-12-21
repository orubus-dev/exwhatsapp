package app.orubus.exwa.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.*
import app.orubus.exwa.ui.theme.LocalPal
import android.app.*
import android.content.*
import android.media.*
import android.os.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import android.media.session.MediaSession
import android.media.session.PlaybackState
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.Message
import org.json.JSONObject

class NotePlayback2:NotePlayback()
class NotePlayback3:NotePlayback()

internal data class NoteInput(val bytes:ByteArray?=null,val file:java.io.File?=null,val message:Message?=null)
open class NotePlayback:Service(){
    companion object {
        private var pending:Pair<String,NoteInput>?=null
        internal var current by mutableStateOf<NotePlayback?>(null)
            private set
        internal fun start(ctx:Context,key:String,input:NoteInput){
            val type=when(Accounts.slot){2->NotePlayback2::class.java;3->NotePlayback3::class.java;else->NotePlayback::class.java}
            pending=key to input
            try{ctx.startForegroundService(Intent(ctx,type).setAction("play"))}
            catch(e:Exception){pending=null;throw e}
        }
    }
    private val playbackSettings by lazy {
        getSharedPreferences("voice_playback_"+Accounts.slot,Context.MODE_PRIVATE)
    }
    private val history by lazy{HistoryReader(applicationContext)}
    private val prefs by lazy{ExwaPrefs(applicationContext)}
    private var load:Job?=null
    private var message:Message?=null
    private var owner:String?=null
    private var wantsPlay=false
    private var started=false
    private lateinit var session:MediaSession
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val attributes=AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener {if(it<0 && wantsPlay)toggle()}.build()
    private val unplug=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){if(wantsPlay)toggle()}
    }
    private var player:MediaPlayer?=null
    var key by mutableStateOf("");private set
    var playing by mutableStateOf(false);private set
    var ready by mutableStateOf(false);private set
    var position by mutableIntStateOf(0);private set
    var duration by mutableIntStateOf(0);private set
    var rate by mutableFloatStateOf(1f);private set
    private val notificationId get()=600+Accounts.slot
    override fun onBind(intent:Intent?)=null
    override fun onCreate(){
        super.onCreate()
        session=MediaSession(this,"VoiceNotes-"+Accounts.slot)
        session.setCallback(object:MediaSession.Callback(){
            override fun onPause(){if(wantsPlay)toggle()}
            override fun onPlay(){if(!wantsPlay)toggle()}
            override fun onStop(){stopSelf()}
            override fun onSeekTo(pos:Long){if(duration>0)seek(pos.toFloat()/duration)}
        })
        session.isActive=true
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("voice_playback","Voice notes",NotificationManager.IMPORTANCE_LOW))
        androidx.core.content.ContextCompat.registerReceiver(this,unplug,IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            var paused=0
            while(isActive){
                delay(200)
                if(playing){paused=0;position=runCatching{player?.currentPosition?:0}.getOrDefault(0)}
                else if(++paused>1500)stopSelf()
            }
        }
    }
    private fun publishState(){
        val state=when {
            !wantsPlay -> PlaybackState.STATE_PAUSED
            playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_BUFFERING
        }
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
            .setState(state,position.toLong(),if(playing)rate else 0f).build())
    }
    private fun show(){
        publishState()
        fun action(label:String,id:String,icon:Int)=Notification.Action.Builder(icon,label,
            PendingIntent.getService(this,notificationId,Intent(this,javaClass).setAction(id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val n=Notification.Builder(this,"voice_playback").setContentTitle("Voice note")
            .setContentText(if(playing)"Playing · "+speedLabel(rate) else if(!wantsPlay)"Paused · "+speedLabel(rate) else "Loading…")
            .setSmallIcon(app.orubus.exwa.R.drawable.ic_exwa_chat).setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this,notificationId,Intent(this,Accounts.activity()),PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(if(wantsPlay)"Pause" else "Play","toggle",if(wantsPlay)android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play))
            .addAction(action("Stop","stop",android.R.drawable.ic_menu_close_clear_cancel))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0,1)).build()
        if(Build.VERSION.SDK_INT>=29)
            startForeground(notificationId,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(notificationId,n)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        when(intent?.action){
            "play"->{
                val request=pending
                pending=null
                // Multiple quick play taps coalesce to the last request.
                if(request!=null){
                    load?.cancel()
                    rate=playbackSettings.getFloat("speed",1f)
                        .takeIf { it in listOf(.5f,1f,1.5f,2f,2.5f,3f) } ?: 1f
                    owner=null
                    wantsPlay=true
                    current=this
                    resetTrack()
                    key=request.first
                    show()
                    load=scope.launch {
                        try {
                            val item=request.second.message
                            if(item==null)prepare(request.second)
                            else {
                                owner=prefs.automationOwner.first()
                                open(item,false)
                            }
                        } catch(e:CancellationException){throw e}
                        catch(_:Exception){fail()}
                    }
                } else if(current!==this)stopSelf(startId)
            }
            "toggle"->if(current===this)toggle() else stopSelf(startId)
            else->stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun resetTrack(){
        val old=player
        player=null
        old?.release()
        message=null
        started=false
        ready=false
        playing=false
        position=0
        duration=0
        session.setMetadata(null)
    }

    private suspend fun allowed(chat:String):Boolean {
        if(owner==null || owner!=prefs.automationOwner.first())return false
        val options=prefs.options.first()
        if(options.concealed(chat) || options.on("private",chat))return false
        val hidden=org.json.JSONArray(prefs.vaultChats.first())
        return (0 until hidden.length()).none{hidden.optString(it)==chat}
    }

    // A Service job owns downloading and preparation. Neither the outgoing
    // bubble nor its Activity needs to remain composed while playback advances.
    private suspend fun open(item:Message,automatic:Boolean){
        require(!item.viewOnce && !item.deleted && item.kind in setOf("ptt","audio"))
        val file=StickerMedia.mediaFile(applicationContext,item)
        if(automatic){
            val fresh=history.quoted(item.chatId,item.id)
            if(fresh==null || fresh.kind!="ptt" || fresh.deleted || fresh.viewOnce ||
               fresh.ts!=item.ts || !allowed(item.chatId)){stopSelf();return}
        }
        currentCoroutineContext().ensureActive()
        message=item
        prepare(NoteInput(file=file))
    }

    private fun prepare(media:NoteInput){
        val audio=MediaPlayer()
        player=audio
        audio.setAudioAttributes(attributes)
        audio.setWakeMode(applicationContext,PowerManager.PARTIAL_WAKE_LOCK)
        if(media.file!=null)audio.setDataSource(media.file.absolutePath)
        else audio.setDataSource(VoiceSource(requireNotNull(media.bytes)))
        audio.setOnPreparedListener{
            if(player===it){
                duration=it.duration.coerceAtLeast(0)
                ready=true
                session.setMetadata(MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,"Voice note")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION,duration.toLong()).build())
                if(wantsPlay)playReady() else show()
            }
        }
        audio.setOnCompletionListener{if(it===player)advance()}
        audio.setOnErrorListener{a,_,_->if(player===a)fail();true}
        audio.prepareAsync()
    }

    private fun advance(){
        val last=message
        if(last==null || last.kind!="ptt" || !wantsPlay){stopSelf();return}
        resetTrack()
        key=""
        show()
        load=scope.launch {
            try {
                if(!allowed(last.chatId)){stopSelf();return@launch}
                val next=history.nextVoiceNote(last.chatId,last.id)
                if(next==null){stopSelf();return@launch}
                key=next.chatId+"/"+next.id
                open(next,true)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){fail()}
        }
    }

    private fun fail(){android.widget.Toast.makeText(this,"Voice note unavailable",android.widget.Toast.LENGTH_SHORT).show();stopSelf()}
    fun toggle(){
        if(current!==this)return
        wantsPlay=!wantsPlay
        if(wantsPlay && ready){playReady();return}
        if(!wantsPlay){
            if(playing)runCatching{player?.pause()}
            playing=false
            getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        }
        show()
    }
    private fun playReady(){
        val audio=player?:return
        runCatching{
            if(getSystemService(AudioManager::class.java).requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
                audio.start()
                playing=true
                applyRate(audio,rate)
                if(!started){
                    started=true
                    message?.takeUnless{it.fromMe}?.let{item->
                        scope.launch {
                            runCatching {
                                val options=prefs.options.first()
                                if(allowed(item.chatId) && !options.quiet(item.chatId) && !options.on("played",default=true))
                                    CoreBus.request("messages.played",JSONObject().put("id",item.id).put("chatId",item.chatId))
                            }
                        }
                    }
                }
            }else wantsPlay=false
            show()
        }.onFailure{fail()}
    }
    private fun applyRate(audio:MediaPlayer,next:Float){
        rate=runCatching {
            audio.playbackParams=audio.playbackParams.setPitch(1f).setSpeed(next)
            audio.playbackParams.speed
        }.getOrElse {runCatching{audio.playbackParams.speed}.getOrDefault(1f)}
        if(kotlin.math.abs(rate-next)>.01f)
            android.widget.Toast.makeText(this,"This speed is unavailable",android.widget.Toast.LENGTH_SHORT).show()
    }
    fun speed(){
        val audio=player?:return
        if(!ready)return
        val next=nextSpeed(rate)
        // Setting playbackParams on a paused player can resume it.
        if(playing)applyRate(audio,next) else rate=next
        if(rate==next)playbackSettings.edit().putFloat("speed",next).apply()
        show()
    }
    fun seek(value:Float){if(ready){position=(duration*value.coerceIn(0f,1f)).toInt();runCatching{player?.seekTo(position)};publishState()}}
    override fun onDestroy(){
        scope.cancel();unregisterReceiver(unplug)
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        resetTrack()
        session.release()
        if(current===this)current=null
        super.onDestroy()
    }
}

@Composable
internal fun PlaybackStrip(modifier:Modifier,header:Color=LocalPal.current.bg){
    val active=NotePlayback.current
    var compact by remember(active?.key){mutableStateOf(false)}
    val motion=app.orubus.exwa.features.LocalMotion.current
    val ink=LocalPal.current.text
    var last by remember{mutableStateOf<NotePlayback?>(null)}
    if(active!=null)SideEffect{last=active}
    AnimatedVisibility(active!=null,modifier,
        enter=if(motion)fadeIn()+slideInVertically{ -it/2 }else EnterTransition.None,
        exit=if(motion)fadeOut()+slideOutVertically{ -it/2 }else ExitTransition.None){
        val player=active?:last?:return@AnimatedVisibility
        DisposableEffect(player){onDispose{if(NotePlayback.current==null)last=null}}
        BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.TopCenter){
            if(compact){
                FilledTonalIconButton(onClick={compact=false},modifier=Modifier.align(Alignment.TopEnd).padding(end=8.dp)){
                    Icon(Icons.Filled.GraphicEq,"Expand voice note")
                }
            }else{
                val wide=maxWidth>=350.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale<=1.3f
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent,
                    .24f to header.copy(.81f),.56f to header.copy(.91f),.76f to header.copy(.72f),1f to Color.Transparent))
                    .padding(start=5.dp,end=5.dp,top=7.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=player::toggle){Icon(if(player.playing)Icons.Filled.Pause else Icons.Filled.PlayArrow,"Play or pause",tint=ink)}
                    if(wide)Text(java.lang.String.format(java.util.Locale.ROOT,"%d:%02d",player.position/60000,player.position/1000%60),
                        color=ink,style=MaterialTheme.typography.labelMedium,maxLines=1)
                    val fraction=(player.position.toFloat()/player.duration.coerceAtLeast(1)).coerceIn(0f,1f)
                    val accent=MaterialTheme.colorScheme.primary
                    Box(Modifier.weight(1f).height(48.dp).padding(horizontal=9.dp),contentAlignment=Alignment.Center){
                        Canvas(Modifier.fillMaxWidth().height(14.dp)){
                            val y=size.height/2
                            val x=size.width*fraction
                            drawLine(ink.copy(.24f),androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y),3.dp.toPx())
                            drawLine(accent,androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(x,y),3.dp.toPx())
                            drawCircle(ink,radius=5.dp.toPx(),center=androidx.compose.ui.geometry.Offset(x,y))
                        }
                        Slider(fraction,player::seek,Modifier.fillMaxWidth().alpha(0f))
                    }
                    TextButton(onClick=player::speed,contentPadding=PaddingValues(2.dp)){Text(speedLabel(player.rate),maxLines=1)}
                    IconButton(onClick={compact=true}){Icon(Icons.Filled.KeyboardArrowUp,"Minimize voice note",tint=ink)}
                    IconButton(onClick={player.stopSelf()}){Icon(Icons.Filled.Close,"Stop voice note",tint=ink)}
                }
            }
        }
    }
}

internal fun nextSpeed(rate:Float)=when(rate){1f->1.5f;1.5f->2f;2f->2.5f;2.5f->3f;3f->.5f;else->1f}
internal fun speedLabel(rate:Float)=rate.toString().removeSuffix(".0")+"×"
