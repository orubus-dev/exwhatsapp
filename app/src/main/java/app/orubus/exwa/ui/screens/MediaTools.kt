package app.orubus.exwa.ui.screens

import app.orubus.exwa.Accounts

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.media3.common.*
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.media3.common.util.UnstableApi
import androidx.lifecycle.lifecycleScope
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.Message
import kotlinx.coroutines.*
import java.io.File
import org.json.JSONObject

@Composable
internal fun SpeakButton(body:String) {
    val ctx=LocalContext.current
    var active by remember {mutableStateOf(false)}
    var ready by remember {mutableStateOf(false)}
    var speech by remember {mutableStateOf<TextToSpeech?>(null)}
    DisposableEffect(Unit) {onDispose {speech?.stop();speech?.shutdown()}}
    LaunchedEffect(ready) {
        if(ready && active) {
            val result=speech?.speak(body.take(TextToSpeech.getMaxSpeechInputLength()),TextToSpeech.QUEUE_FLUSH,null,"exwa")
            if(result!=TextToSpeech.SUCCESS){ctx.notice("Speech unavailable");active=false}
        }
    }
    TextButton(onClick={
        if(active){speech?.stop();active=false}
        else {
            active=true
            if(speech==null) speech=TextToSpeech(ctx) { status ->
                if(status==TextToSpeech.SUCCESS) ready=true else { ctx.notice("No speech engine");active=false }
            } else if(ready) speech?.speak(body.take(4000),TextToSpeech.QUEUE_FLUSH,null,"exwa")
        }
    }){Text(if(active)"Stop reading" else "Read aloud")}
}

internal fun localMedia(ctx:Context,path:String):File? = runCatching {
    val root=Accounts.files(ctx).resolve("media").canonicalFile
    val file=File(path).canonicalFile
    file.takeIf {it.path.startsWith(root.path+File.separator) && it.isFile && it.length() in 1..67_108_864L}
}.getOrNull()

@Composable
internal fun MediaItem(m:Message,options:ExwaPrefs.Options) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    if(m.deleted || m.viewOnce) return
    val file by produceState<File?>(null,m.meta) {
        value=withContext(Dispatchers.IO){runCatching {
            localMedia(ctx,JSONObject(m.meta).optString("localPath"))
        }.getOrNull()}
    }
    val f=file
    var remote by remember(m.id,m.meta){mutableStateOf<ByteArray?>(null)}
    var busy by remember(m.id){mutableStateOf(false)}
    var failure by remember(m.id){mutableStateOf(false)}
    if(f==null && remote==null) {
        TextButton(enabled=!busy,onClick={
            scope.launch {
                busy=true
                try {remote=StickerMedia.mediaBytes(ctx,m)}
                catch(e:CancellationException){throw e}
                catch(_:Exception){failure=true}
                finally {busy=false}
            }
        }){Text(when {busy->"Downloading…"; failure->"Unavailable or over 12 MB · Retry";else->"Download "+m.kind})}
        return
    }
    if(m.kind=="image") {
        var expanded by remember(m.id){mutableStateOf(false)}
        coil.compose.AsyncImage(f?:remote,"Image",modifier=Modifier.fillMaxWidth().heightIn(max=220.dp).clickable{expanded=true})
        if(expanded) androidx.compose.ui.window.Dialog(onDismissRequest={expanded=false},
            properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false,
                securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn)){
            Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(12.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={expanded=false}){Text("Close")}
                        if(options.on("export",default=true) && permanentEligible(m))SavePermanent(m,"Download")
                    }
                    coil.compose.AsyncImage(f?:remote,"Full image",modifier=Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
    if(m.kind=="video") TextButton(onClick={
        ClipPlayer.open(ctx,f,remote,options.on("pip",default=true) && !options.concealed(m.chatId),options.on("speed",default=true),download=options.on("export",default=true))
    }){Text("Play video")}
    if(!options.on("export",default=true)) return
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(when(m.kind) {
        "image"->when(mediaSuffix(m)){"png"->"image/png"; "webp"->"image/webp";else->"image/jpeg"}
        "video"->"video/mp4";else->"application/octet-stream"
    })){uri->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {out->
                    if(f!=null) f.inputStream().use {it.copyTo(out)} else out.write(requireNotNull(remote))
                }
            }.isSuccess}
            ctx.notice(if(ok)"File saved" else "Couldn’t save file")
        }
    }
    TextButton(onClick={save.launch("exwa."+mediaSuffix(m))}){Text("Save original")}
}

// Only the private activity can claim this single-use, short-lived in-memory video.
// No media keys, raw video or chat identifiers cross Binder or enter saved state.
open class ClipPlayer:ComponentActivity() {
    companion object {
        private var pending:Pair<String,ByteArray>?=null
        fun open(ctx:Context,file:File?,bytes:ByteArray?,pip:Boolean,speed:Boolean,expires:Long=0,download:Boolean=false) {
            val token=java.util.UUID.randomUUID().toString()
            if(file==null && bytes!=null) {
                pending=token to bytes
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if(pending?.first==token)pending=null
                },15000)
            }
            runCatching {ctx.startActivity(Intent(ctx,Accounts.player())
                .putExtra("file",file?.path).putExtra("token",token).putExtra("pip",pip)
                .putExtra("download",download).putExtra("speed",speed).putExtra("expires",expires))}
                .onFailure {pending=null;ctx.notice("Video player unavailable")}
        }
    }
    private var player:ExoPlayer?=null
    private var controls:PlayerView?=null
    private var bar:android.view.View?=null
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val file=localMedia(this,intent.getStringExtra("file").orEmpty())
        val bytes=pending?.takeIf {it.first==intent.getStringExtra("token")}?.second
        if(bytes!=null)pending=null
        val expiry=intent.getLongExtra("expires",0)
        if(expiry>0){
            val left=expiry-System.currentTimeMillis()
            if(left<=0){finish();return}
            lifecycleScope.launch {delay(left);finish()}
        }
        if(file==null && bytes==null){notice("Please reopen this video");finish();return}
        val layout=android.widget.LinearLayout(this).apply {orientation=android.widget.LinearLayout.VERTICAL;setBackgroundColor(android.graphics.Color.BLACK)}
        val actions=android.widget.LinearLayout(this)
        bar=actions
        val surface=PlayerView(this)
        controls=surface
        layout.addView(surface,android.widget.LinearLayout.LayoutParams(-1,0,1f))
        layout.addView(actions)
        setContentView(layout)
        val p=ExoPlayer.Builder(this).build()
        player=p
        surface.player=p
        p.setAudioAttributes(AudioAttributes.DEFAULT,true)
        p.addListener(object:Player.Listener {
            override fun onPlayerError(error:PlaybackException){notice("Video unavailable");finish()}
        })
        val save=registerForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")){uri->
            if(uri!=null)lifecycleScope.launch {
                val ok=withContext(Dispatchers.IO) {runCatching {
                    requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{out->
                        if(file!=null)file.inputStream().use{it.copyTo(out)} else out.write(requireNotNull(bytes))
                    }
                }.isSuccess}
                notice(if(ok)"Video saved" else "Couldn’t save video")
            }
        }
        if(expiry==0L && intent.getBooleanExtra("download",false)) actions.addView(android.widget.Button(this).apply {
            text="Download"
            setOnClickListener{save.launch("exwa-video.mp4")}
        })
        if(intent.getBooleanExtra("speed",true)) actions.addView(android.widget.Button(this).apply{
            text="1×"
            var at=0
            val rates=floatArrayOf(1f,1.25f,1.5f,2f,.75f)
            setOnClickListener {at=(at+1)%rates.size;p.setPlaybackSpeed(rates[at]);text=rates[at].toString()+"×"}
        })
        if(intent.getBooleanExtra("pip",false) && packageManager.hasSystemFeature("android.software.picture_in_picture")){
            actions.addView(android.widget.Button(this).apply {
                text="Picture in picture"
                setOnClickListener{runCatching {enterPictureInPictureMode(PictureInPictureParams.Builder().build())}.onFailure{notice("Picture in picture unavailable")}}
            })
        }
        if(file!=null) p.setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.fromFile(file)))
        else p.setMediaSource(ProgressiveMediaSource.Factory { ByteArrayDataSource(requireNotNull(bytes)) }
            .createMediaSource(androidx.media3.common.MediaItem.fromUri("memory:///video.mp4")))
        p.prepare()
        p.play()
    }
    override fun onStop(){player?.pause();super.onStop()}
    override fun onDestroy(){controls?.player=null;player?.release();player=null;super.onDestroy()}
    override fun onPictureInPictureModeChanged(on:Boolean,config:android.content.res.Configuration){
        super.onPictureInPictureModeChanged(on,config)
        controls?.useController=!on
        bar?.visibility=if(on)8 else 0
    }
}

@Composable
internal fun StoryMedia(m:Message,canSave:Boolean,speed:Boolean) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val mime=remember(m.meta) {runCatching {JSONObject(m.meta).optString("mimetype").substringBefore(';')}.getOrNull()}
    val type=when(mime) {
        "image/jpeg","image/png","image/webp"->"image"
        "video/mp4"->"video"
        "audio/ogg","audio/mp4"->"audio"
        else->{Text("Unsupported status media");return}
    }
    val story=m.copy(kind=type)
    var bytes by remember(m.id){mutableStateOf<ByteArray?>(null)}
    var error by remember(m.id){mutableStateOf(false)}
    var busy by remember(m.id){mutableStateOf(false)}
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(requireNotNull(mime))) {uri->
        if(uri!=null)scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                check(System.currentTimeMillis()-m.ts in 0L until 86400000L)
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {it.write(requireNotNull(bytes))}
            }.isSuccess}
            ctx.notice(if(ok)"Saved status" else "Status unavailable")
        }
    }
    if(bytes==null) {
        TextButton(enabled=!busy,onClick={
            scope.launch {
                busy=true
                try { bytes=StickerMedia.mediaBytes(ctx,story) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){error=true}
                finally {busy=false}
            }
        }){Text(when {busy->"Loading…";error->"Unavailable or over 12 MB · Retry";else->"Load "+type})}
    } else {
        if(type=="image") coil.compose.AsyncImage(bytes,"Image update",Modifier.fillMaxWidth().heightIn(max=280.dp))
        if(type=="video") TextButton(onClick={ClipPlayer.open(ctx,null,bytes,false,speed,m.ts+86400000L)}){Text("Play video")}
        if(type=="audio") VoicePlayer(MaterialTheme.colorScheme.primary,0){requireNotNull(bytes)}
        if(canSave) TextButton(onClick={writer.launch("status."+mime.substringAfter('/'))}){Text("Save "+type)}
    }
}
