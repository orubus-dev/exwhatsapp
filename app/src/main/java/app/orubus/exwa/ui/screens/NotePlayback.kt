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

class NotePlayback2:NotePlayback()
class NotePlayback3:NotePlayback()

internal data class NoteInput(val bytes:ByteArray?=null,val file:java.io.File?=null)
open class NotePlayback:Service(){
    companion object {
        private var pending:Triple<String,NoteInput,()->Unit>?=null
        internal var current by mutableStateOf<NotePlayback?>(null)
            private set
        internal fun start(ctx:Context,key:String,bytes:NoteInput,onPlay:()->Unit){
            val type=when(Accounts.slot){2->NotePlayback2::class.java;3->NotePlayback3::class.java;else->NotePlayback::class.java}
            pending=Triple(key,bytes,onPlay)
            try{ctx.startForegroundService(Intent(ctx,type).setAction("play"))}
            catch(e:Exception){pending=null;throw e}
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val attributes=AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener {if(it<0 && playing)toggle()}.build()
    private val unplug=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){if(playing)toggle()}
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
    private fun show(){
        fun action(label:String,id:String,icon:Int)=Notification.Action.Builder(icon,label,
            PendingIntent.getService(this,notificationId,Intent(this,javaClass).setAction(id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val n=Notification.Builder(this,"voice_playback").setContentTitle("Voice note")
            .setContentText(if(playing)"Playing · "+speedLabel(rate) else if(ready)"Paused · "+speedLabel(rate) else "Loading…")
            .setSmallIcon(android.R.drawable.ic_media_play).setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this,notificationId,Intent(this,Accounts.activity()),PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(if(playing)"Pause" else "Play","toggle",if(playing)android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play))
            .addAction(action("Stop","stop",android.R.drawable.ic_menu_close_clear_cancel))
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(0,1)).build()
        startForeground(notificationId,n)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        when(intent?.action){
            "play"->{
                val request=pending
                pending=null
                if(request==null){stopSelf();return START_NOT_STICKY}
                ready=false;playing=false;position=0;duration=0;rate=1f
                key=request.first;current=this
                show()
                player?.release()
                val callback=request.third
                runCatching{
                    val audio=MediaPlayer()
                    player=audio
                    audio.setAudioAttributes(attributes)
                    val media=request.second
                    if(media.file!=null)audio.setDataSource(media.file.absolutePath)
                    else audio.setDataSource(VoiceSource(requireNotNull(media.bytes)))
                    audio.setOnPreparedListener{
                        if(player===it){
                            duration=it.duration;ready=true;toggle()
                            if(playing)callback()
                            it.setOnPreparedListener(null)
                        }
                    }
                    audio.setOnCompletionListener{if(it===player)stopSelf()}
                    audio.setOnErrorListener{a,_,_->if(player===a)fail();true}
                    audio.prepareAsync()
                }.onFailure{fail()}
            }
            "toggle"->if(player==null)stopSelf() else toggle()
            else->stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun fail(){android.widget.Toast.makeText(this,"Voice note unavailable",android.widget.Toast.LENGTH_SHORT).show();stopSelf()}
    fun toggle(){
        val audio=player?:return
        if(!ready)return
        val am=getSystemService(AudioManager::class.java)
        runCatching{
            if(playing){audio.pause();playing=false;am.abandonAudioFocusRequest(focus)}
            else if(am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
                audio.start();playing=true
                applyRate(audio,rate)
            }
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
        show()
    }
    fun seek(value:Float){if(ready){position=(duration*value).toInt();runCatching{player?.seekTo(position)}}}
    override fun onDestroy(){
        scope.cancel();unregisterReceiver(unplug)
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
        player?.release();player=null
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
