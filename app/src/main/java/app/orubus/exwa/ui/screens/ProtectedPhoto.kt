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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged

// Decode upright from RAM without writing the user's one-use media to a cache.
internal fun decodeProtectedPhoto(bytes:ByteArray):android.graphics.Bitmap =
    try { decodeProtectedPhoto(bytes,3072) }
    catch(_:OutOfMemoryError) {
        // Reuse this download, never request a second copy.
        decodeProtectedPhoto(bytes,1280)
    }

private fun decodeProtectedPhoto(bytes:ByteArray,bound:Int):android.graphics.Bitmap {
    if(android.os.Build.VERSION.SDK_INT>=28){
        try {
            val source=android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
            return android.graphics.ImageDecoder.decodeBitmap(source){decoder,info,_->
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val size=info.size
                val longest=maxOf(size.width,size.height)
                if(longest>bound)decoder.setTargetSize(
                    (size.width.toLong()*bound/longest).toInt().coerceAtLeast(1),
                    (size.height.toLong()*bound/longest).toInt().coerceAtLeast(1))
            }
        } catch(_:java.io.IOException) {
            // The ticket is already spent. Try the other decoder on these same bytes.
        } catch(_:RuntimeException) {
            // A vendor decoder may reject the color space or target size.
        }
    }
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    require(opts.outWidth>0 && opts.outHeight>0)
    opts.inSampleSize=1
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>bound)opts.inSampleSize*=2
    opts.inJustDecodeBounds=false
    val bitmap=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts))
    val orientation=runCatching {
        bytes.inputStream().use {
            android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1)
        }
    }.getOrDefault(1)
    val transform=android.graphics.Matrix()
    when(orientation){
        2->transform.setScale(-1f,1f)
        3->transform.setRotate(180f)
        4->transform.setScale(1f,-1f)
        5->{transform.setRotate(90f);transform.postScale(-1f,1f)}
        6->transform.setRotate(90f)
        7->{transform.setRotate(-90f);transform.postScale(-1f,1f)}
        8->transform.setRotate(-90f)
        else->return bitmap
    }
    return android.graphics.Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,transform,true)
        .also{if(it!==bitmap)bitmap.recycle()}
}

internal fun Message.protectedOpened() = status=="played" ||
    runCatching{JSONObject(meta).optBoolean("opened")}.getOrDefault(false)

internal fun Message.canOpenProtected() = viewOnce && !fromMe && !deleted && !protectedOpened()

@Composable
internal fun ProtectedPhoto(photo:Message,close:()->Unit,shareOpened:Boolean,
    pictureModifier:Modifier=Modifier,
    fetch:suspend (JSONObject)->JSONObject={CoreBus.request("photo.open",it)},opened:()->Unit){
    if(!photo.canOpenProtected()){
        LaunchedEffect(photo.chatId,photo.id){close()}
        return
    }
    var original by remember(photo.id){mutableStateOf<ByteArray?>(null)}
    var image by remember(photo.id){mutableStateOf<android.graphics.Bitmap?>(null)}
    var clip by remember(photo.id){mutableStateOf<ByteArray?>(null)}
    var audio by remember(photo.id){mutableStateOf(false)}
    var discarded by remember(photo.id){mutableStateOf(false)}
    var playback by remember(photo.id){mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null)}
    fun discard(){
        discarded=true
        runCatching{playback?.pause()}
        original?.fill(0)
        original=null
        clip?.fill(0)
        clip=null
        image=null
    }
    fun exit(){discard();close()}
    DisposableEffect(photo.id){onDispose{discard()}}
    var failure by remember(photo.id){mutableStateOf("")}
    var retryable by remember(photo.id){mutableStateOf(false)}
    var ready by remember(photo.chatId,photo.id){mutableStateOf(false)}
    var attempt by remember(photo.id){mutableIntStateOf(0)}
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE,owner){exit()}
    // Keep redemption outside MediaWindow. Recreating the window while
    // handling an inset or theme change must not redeem the ticket twice.
    LaunchedEffect(photo.chatId,photo.id,ready,attempt){
        if(!ready || discarded)return@LaunchedEffect
        // Do not spend a single-use open while the secure window is still
        // starting or the app is in the background.
        withFrameNanos { }
        if(discarded || !owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            exit()
            return@LaunchedEffect
        }
        var decoded:ByteArray?=null
        var consumed=false
        try {
            if(photo.kind=="view_once_notice"){
                failure="WhatsApp sent a view-once notice without the file. Check your primary phone before opening it."
                return@LaunchedEffect
            }
            if(runCatching{JSONObject(photo.meta).optString("protectedKind")}.getOrNull()=="unsupported"){
                failure="This type of view-once attachment isn’t supported on this device."
                return@LaunchedEffect
            }
            val answer=fetch(JSONObject().put("chatId",photo.chatId).put("id",photo.id).put("shareOpened",shareOpened))
            if(!answer.optBoolean("ok")){
                retryable=answer.optString("error") !in setOf("Photo unavailable","Unsupported media","Invalid photo")
                failure=when(answer.optString("error")){
                    "Photo unavailable"->"This attachment has expired, was opened, or wasn’t delivered to this device."
                    "Unsupported media","Invalid photo"->"This attachment is damaged or unsupported."
                    else->"Couldn’t load the attachment. Check your connection."
                }
                return@LaunchedEffect
            }
            consumed=true
            if(discarded)return@LaunchedEffect
            val result=answer.getJSONObject("result")
            val kind=result.optString("kind","image")
            require(kind in setOf("video","ptt","image"))
            val bitmap=withContext(Dispatchers.Default){
                val bytes=android.util.Base64.decode(result.remove("photo") as String,android.util.Base64.DEFAULT)
                decoded=bytes
                if(kind=="image")decodeProtectedPhoto(bytes) else null
            }
            if(!discarded){
                if(bitmap!=null){image=bitmap;original=decoded;decoded=null}
                else {audio=kind=="ptt";clip=decoded;decoded=null}
            }
        }catch(e:CancellationException){
            // An IPC timeout or socket restart cancels only the request. Let a
            // genuine composition cancellation propagate normally.
            currentCoroutineContext().ensureActive()
            failure="The connection was interrupted. The attachment may have been opened."
            retryable=!consumed
        }catch(_:OutOfMemoryError){
            failure="There isn’t enough memory to display this attachment."
        }catch(_:Exception){
            failure=if(consumed)"This device couldn’t display this attachment." else "Couldn’t load the attachment. Check your connection."
            retryable=!consumed
        }finally{
            decoded?.fill(0)
            if(consumed)opened()
        }
    }
    if(discarded)return
    MediaWindow({exit()}){
        val window=androidx.compose.ui.platform.LocalView.current
        Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().onSizeChanged {
            if(it.width>0 && it.height>0 && window.isAttachedToWindow)ready=true
        },contentAlignment=Alignment.Center){
            val bitmap=image
            when{
                clip!=null->ProtectedStream(requireNotNull(clip),audio,{exit()},{playback=it}){
                    failure="This attachment could not be played.";clip?.fill(0);clip=null
                }
                bitmap!=null->ProtectedPicture(bitmap,pictureModifier)
                failure.isNotEmpty()->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text(failure,Modifier.padding(30.dp),color=Color.White,textAlign=TextAlign.Center)
                    if(retryable)Button(onClick={failure="";retryable=false;attempt++}){Text("Retry download")}
                }
                else->CircularProgressIndicator(color=Color.White)
            }
            val payload=original ?: clip
            if(!audio && payload!=null && failure.isEmpty()){
                AuthorizedDownload(payload,bitmap!=null,playback,Modifier.align(Alignment.TopEnd).padding(10.dp))
            }
            IconButton(onClick={exit()},modifier=Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(.55f),CircleShape)){
                Icon(Icons.Filled.Close,"Close",tint=Color.White)
            }
        }
    }
}

@Composable
private fun ProtectedPicture(bitmap:android.graphics.Bitmap,modifier:Modifier){
    var zoom by remember(bitmap){mutableFloatStateOf(1f)}
    var offset by remember(bitmap){mutableStateOf(Offset.Zero)}
    val ratio=bitmap.width.toFloat()/bitmap.height
    fun bounded(p:Offset,size:androidx.compose.ui.unit.IntSize)=
        clampPhotoPan(p,size.width.toFloat(),size.height.toFloat(),ratio,zoom)
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged{offset=bounded(offset,it)}.pointerInput(bitmap){
        detectTapGestures(onDoubleTap={point->
            zoom=if(zoom>1f)1f else 2.5f
            val center=Offset(size.width/2f,size.height/2f)
            offset=bounded((center-point)*(zoom-1f),size)
        })
    }.pointerInput(bitmap){
        detectTransformGestures { point,pan,factor,_ ->
            val old=zoom
            zoom=(zoom*factor).coerceIn(1f,4f)
            val focus=point-Offset(size.width/2f,size.height/2f)
            offset=bounded(focus+(offset-focus)*(zoom/old)+pan,size)
        }
    }){
        Image(bitmap.asImageBitmap(),"View once photo",modifier.fillMaxSize().graphicsLayer {
            scaleX=zoom;scaleY=zoom;translationX=offset.x;translationY=offset.y
        },contentScale=ContentScale.Fit)
    }
}

// Playback uses RAM only. No seek bar, replay or automatic disk cache.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ProtectedStream(bytes:ByteArray,audio:Boolean,close:()->Unit,
    changed:(androidx.media3.exoplayer.ExoPlayer?)->Unit,error:()->Unit){
    val context=LocalContext.current
    val exit by rememberUpdatedState(close)
    val failed by rememberUpdatedState(error)
    var player by remember(bytes){mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null)}
    DisposableEffect(bytes){
        val p=runCatching{androidx.media3.exoplayer.ExoPlayer.Builder(context).build()}.getOrNull()
        if(p==null)failed() else {
            player=p
            changed(p)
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
        onDispose{
            player=null
            changed(null)
            runCatching{p?.release()}
            bytes.fill(0)
        }
    }
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        if(!audio)androidx.compose.ui.viewinterop.AndroidView(factory={ctx->
            androidx.media3.ui.PlayerView(ctx).apply{
                useController=false
                (videoSurfaceView as? android.view.SurfaceView)?.setSecure(true)
            }
        },update={it.player=player},onRelease={it.player=null},modifier=Modifier.fillMaxSize())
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
        Column(Modifier.fillMaxWidth().align(if(audio)Alignment.Center else Alignment.BottomCenter)
            .background(if(audio)Color.Transparent else Color.Black.copy(.55f)).padding(horizontal=32.dp,vertical=16.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(18.dp)){
            if(audio){
                Icon(Icons.Filled.LooksOne,null,tint=Color.White,modifier=Modifier.size(50.dp))
                Text("Listen once",color=Color.White,fontSize=22.sp)
            }
            if(duration>0)LinearProgressIndicator(progress={ (time.toFloat()/duration).coerceIn(0f,1f) },
                modifier=Modifier.fillMaxWidth()) else LinearProgressIndicator()
            Text("%d:%02d".format(time/60000,(time/1000)%60)+
                if(duration>0)" / %d:%02d".format(duration/60000,(duration/1000)%60) else "",color=Color.White)
            FilledIconButton(onClick={player?.let{
                if(it.playbackState!=androidx.media3.common.Player.STATE_ENDED){
                    if(it.playWhenReady)it.pause() else it.play()
                }
            }}){
                Icon(if(playing)Icons.Filled.Pause else Icons.Filled.PlayArrow,if(playing)"Pause" else "Resume")
            }
        }
    }
}
