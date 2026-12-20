package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import app.orubus.exwa.ui.components.*
import org.json.JSONObject
import kotlinx.coroutines.*

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.BitmapFactory

// Decode upright from RAM without writing the user's one-use media to a cache.
internal fun decodeProtectedPhoto(bytes:ByteArray):android.graphics.Bitmap {
    val bound=3072
    if(android.os.Build.VERSION.SDK_INT>=28){
        val source=android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
        return android.graphics.ImageDecoder.decodeBitmap(source){decoder,info,_->
            decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val size=info.size
            val longest=maxOf(size.width,size.height)
            if(longest>bound)decoder.setTargetSize(
                (size.width.toLong()*bound/longest).toInt().coerceAtLeast(1),
                (size.height.toLong()*bound/longest).toInt().coerceAtLeast(1))
        }
    }
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    require(opts.outWidth>0 && opts.outHeight>0)
    opts.inSampleSize=1
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>bound)opts.inSampleSize*=2
    opts.inJustDecodeBounds=false
    return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts))
}

@Composable
internal fun ProtectedPhoto(photo:Message,close:()->Unit,opened:()->Unit){
    if(photo.fromMe || photo.deleted || !photo.viewOnce)return
    var image by remember(photo.id){mutableStateOf<android.graphics.Bitmap?>(null)}
    var clip by remember(photo.id){mutableStateOf<ByteArray?>(null)}
    var audio by remember(photo.id){mutableStateOf(false)}
    DisposableEffect(photo.id){onDispose{clip?.fill(0)}}
    var failure by remember(photo.id){mutableStateOf("")}
    var retryable by remember(photo.id){mutableStateOf(false)}
    var attempt by remember(photo.id){mutableIntStateOf(0)}
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE,owner){close()}
    MediaWindow(close){
        Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding(),contentAlignment=Alignment.Center){
            LaunchedEffect(photo.id,attempt){
                try{
                    if(runCatching{JSONObject(photo.meta).optString("protectedKind")}.getOrNull()=="unsupported"){
                        failure="This type of view-once attachment isn’t supported on this device."
                        return@LaunchedEffect
                    }
                    val answer=CoreBus.request("photo.open",JSONObject().put("chatId",photo.chatId).put("id",photo.id))
                    if(!answer.optBoolean("ok")){
                        retryable=answer.optString("error")=="Download failed"
                        failure=when(answer.optString("error")){
                            "Photo unavailable"->"This attachment has expired, was opened, or wasn’t delivered to this device."
                            "Unsupported media","Invalid photo"->"This attachment is damaged or unsupported."
                            else->"Couldn’t load the attachment. Check your connection and try again."
                        }
                        return@LaunchedEffect
                    }
                    opened()
                    val result=answer.getJSONObject("result")
                    if(result.optString("kind") in listOf("video","ptt")){
                        audio=result.optString("kind")=="ptt"
                        val bytes=withContext(Dispatchers.Default){android.util.Base64.decode(result.getString("photo"),android.util.Base64.DEFAULT)}
                        clip=bytes
                        return@LaunchedEffect
                    }
                    image=withContext(Dispatchers.Default){
                        val bytes=android.util.Base64.decode(answer.getJSONObject("result").getString("photo"),android.util.Base64.DEFAULT)
                        try{
                            decodeProtectedPhoto(bytes)
                        }finally{bytes.fill(0)}
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){failure="Couldn’t open this attachment."}
            }
            val bitmap=image
            when{
                clip!=null->ProtectedStream(requireNotNull(clip),audio,close){failure="This attachment could not be played.";clip?.fill(0);clip=null}
                bitmap!=null->Image(bitmap.asImageBitmap(),"View once photo",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                failure.isNotEmpty()->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text(failure,Modifier.padding(30.dp),color=Color.White,textAlign=TextAlign.Center)
                    if(retryable)Button(onClick={failure="";retryable=false;attempt++}){Text("Retry download")}
                }
                else->CircularProgressIndicator(color=Color.White)
            }
            IconButton(onClick=close,modifier=Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(.55f),CircleShape)){
                Icon(Icons.Filled.Close,"Close",tint=Color.White)
            }
        }
    }
}

// Keep the single-use stream in memory. No seek bar, replay, downloads or disk cache.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ProtectedStream(bytes:ByteArray,audio:Boolean,close:()->Unit,error:()->Unit){
    val context=LocalContext.current
    val exit by rememberUpdatedState(close)
    val failed by rememberUpdatedState(error)
    var player by remember(bytes){mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null)}
    DisposableEffect(bytes){
        val p=runCatching{androidx.media3.exoplayer.ExoPlayer.Builder(context).build()}.getOrNull()
        if(p==null)failed() else {
            player=p
            runCatching {
                p.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT,true)
                p.setHandleAudioBecomingNoisy(true)
                p.addListener(object:androidx.media3.common.Player.Listener {
                    override fun onPlaybackStateChanged(state:Int){
                        if(state==androidx.media3.common.Player.STATE_ENDED && player===p)exit()
                    }
                    override fun onPlayerError(e:androidx.media3.common.PlaybackException){if(player===p)failed()}
                })
                val source=androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory {
                    androidx.media3.datasource.ByteArrayDataSource(bytes)
                }.createMediaSource(androidx.media3.common.MediaItem.fromUri(if(audio)"memory:///single.ogg" else "memory:///single.mp4"))
                p.setMediaSource(source)
                p.prepare()
                p.play()
            }.onFailure{failed()}
        }
        onDispose{player=null;p?.release();bytes.fill(0)}
    }
    if(audio){
        var time by remember(bytes){mutableLongStateOf(0L)}
        var duration by remember(bytes){mutableLongStateOf(0L)}
        var playing by remember(bytes){mutableStateOf(false)}
        LaunchedEffect(player){
            val active=player ?: return@LaunchedEffect
            while(isActive && player===active){
                time=active.currentPosition
                duration=active.duration
                playing=active.playWhenReady
                delay(150)
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal=40.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(18.dp)){
            Icon(Icons.Filled.LooksOne,null,tint=Color.White,modifier=Modifier.size(50.dp))
            Text("Listen once",color=Color.White,fontSize=22.sp)
            if(duration>0)LinearProgressIndicator(progress={ (time.toFloat()/duration).coerceIn(0f,1f) },
                modifier=Modifier.fillMaxWidth()) else LinearProgressIndicator()
            Text("%d:%02d".format(time/60000,(time/1000)%60),color=Color.White)
            FilledIconButton(onClick={player?.let{if(it.playWhenReady)it.pause() else it.play()}}){
                Icon(if(playing)Icons.Filled.Pause else Icons.Filled.PlayArrow,if(playing)"Pause" else "Resume")
            }
        }
    }else androidx.compose.ui.viewinterop.AndroidView(factory={ctx->
        androidx.media3.ui.PlayerView(ctx).apply{
            useController=false
            (videoSurfaceView as? android.view.SurfaceView)?.setSecure(true)
        }
    },update={it.player=player},modifier=Modifier.fillMaxSize())
}
