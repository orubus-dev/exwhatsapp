package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.data.rememberDeviceSave
import app.orubus.exwa.data.registerDeviceSave
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import app.orubus.exwa.data.Outbox
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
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
    val cache=ctx.cacheDir.resolve(Accounts.scoped("playback")).canonicalFile
    val outgoing=root.resolve("outbox").canonicalFile
    file.takeIf {(it.path.startsWith(root.path+File.separator) || it.path.startsWith(cache.path+File.separator)) &&
        !it.path.startsWith(outgoing.path+File.separator) && it.isFile && it.length()>0}
}.getOrNull()

@Composable
internal fun PendingContent(job:Outbox.Job,ink:Color){
    val ctx=LocalContext.current
    val data=remember(job.payload){JSONObject(job.payload)}
    val kind=data.optString("kind")
    val video=kind=="video"
    val file=if(job.method=="messages.media" && !data.optBoolean("once") && (video || kind=="image"))
        Outbox.file(ctx,data) else null
    if(file==null){Text(job.preview(),color=ink,maxLines=5);return}
    // Only a job owned by this outbox may read its own staging file. The
    // general viewer and download actions still reject all outbox paths.
    val preview by produceState<Any?>(null,file){
        value=withContext(Dispatchers.IO){
            if(video)runCatching{videoStill(file)}.getOrNull() else file
        }
    }
    Box(Modifier.widthIn(max=255.dp).fillMaxWidth(.84f).height(148.dp).clip(RoundedCornerShape(11.dp))
        .background(Color(0xff1e2224)),contentAlignment=Alignment.Center){
        if(preview!=null)coil.compose.AsyncImage(preview,"Pending "+kind,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        if(video)Icon(Icons.Filled.Videocam,"Pending video",Modifier.align(Alignment.BottomStart).padding(7.dp)
            .background(Color.Black.copy(.55f),CircleShape).padding(5.dp),tint=Color.White)
    }
    if(data.optString("text").isNotBlank())Text(data.optString("text"),color=ink,maxLines=5)
}

// This bounds speculative network traffic only. Tapping always uses the file-backed transfer.
internal const val AUTO_PREVIEW_BYTES=8L*1024*1024
internal fun chatThumbnail(m:Message,meta:JSONObject):ByteArray? {
    if(m.deleted || m.viewOnce || m.kind !in setOf("image","video","document"))return null
    val encoded=meta.optString("thumbnail").takeIf{it.length in 1..45000}?:return null
    return runCatching{android.util.Base64.decode(encoded,android.util.Base64.DEFAULT)}.getOrNull()
        ?.takeIf{it.size in 4..32768 && it[0]==(-1).toByte() && it[1]==(-40).toByte()}
}

internal fun mayFetchPreview(m:Message,meta:JSONObject):Boolean =
    eligibleMedia(m) && m.kind in setOf("image","video") && meta.optLong("fileLength") in 1..AUTO_PREVIEW_BYTES &&
        meta.optString("directPath").startsWith("/") && meta.optString("mediaKey").isNotBlank()

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun MediaItem(m:Message,options:ExwaPrefs.Options,hold:(()->Unit)?=null,present:((Message,File)->Unit)?=null,heightLimit:Int?=null,ink:Color=MaterialTheme.colorScheme.onSurface) {
    if(!eligibleMedia(m))return
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val video=m.kind=="video"
    val doc=m.kind=="document"
    val meta=remember(m.meta){runCatching{JSONObject(m.meta)}.getOrElse{JSONObject()}}
    val thumbnail=remember(m.id,m.meta){chatThumbnail(m,meta)}
    val seconds=meta.optInt("seconds").coerceAtLeast(0)
    val identity=remember(m.chatId,m.id,meta){listOf(m.chatId,m.id,meta.optString("directPath"),meta.optString("mediaKey"))}
    var file by remember(identity){mutableStateOf<File?>(null)}
    var stream by remember(identity){mutableStateOf<VerifiedVideo?>(null)}
    var opened by remember(identity){mutableStateOf(false)}
    var failed by remember(identity){mutableStateOf(false)}
    var loading by remember(identity){mutableStateOf(false)}
    var request by remember(identity){mutableIntStateOf(0)}
    val restricted=options.quiet(m.chatId) || options.on("previews",m.chatId)
    LaunchedEffect(identity,m.meta,request,restricted){
        failed=false
        loading=true
        try {
            val cached=withContext(Dispatchers.IO){StickerMedia.cached(ctx,m,meta)}
            if(cached!=null){file=cached;return@LaunchedEffect}
            if(request==0){
                // Give media.ready priority. Historic messages may have only a remote pointer.
                if(restricted || (video && thumbnail!=null) || !mayFetchPreview(m,meta))return@LaunchedEffect
                delay(400)
                val net=ctx.getSystemService(android.net.ConnectivityManager::class.java)
                if(net==null || net.isActiveNetworkMetered ||
                    net.restrictBackgroundStatus==android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
                    return@LaunchedEffect
            }
            file=StickerMedia.mediaFile(ctx,m,previewOnly=request==0,
                stream=if(request>0 && video)({item:VerifiedVideo->stream=item})else null)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){if(request>0){stream=null;failed=true;opened=false}}
        finally{loading=false}
    }
    val f=file
    val posters=LocalPosters.current
    val poster by produceState<android.graphics.Bitmap?>(null,identity,f){
        value=if(video && f!=null)withContext(Dispatchers.IO){runCatching{if(posters==null)videoStill(f) else posters.get(f)}.getOrNull()}else null
    }
    fun openItem(){
        opened=true
        if(f==null && stream==null) request++
    }
    val title=meta.optString("fileName").ifBlank{m.body.ifBlank{"Document"}}
    val bytes=meta.optLong("fileLength").coerceAtLeast(0L)
    val fileSize=if(bytes>0)android.text.format.Formatter.formatShortFileSize(ctx,bytes)else ""
    val action=when{failed->"Retry";doc->"Open document";video->"Play video";else->"View photo"}
    val tap=Modifier.combinedClickable(onClickLabel=action,onClick={openItem()},onLongClick=hold)
    if(doc){
        val pages=meta.optInt("pages")
        val details=listOf(mediaSuffix(m).uppercase(),fileSize,when{pages==1->"1 page";pages>1->"$pages pages";else->""})
            .filter{it.isNotBlank()}.joinToString(" · ")
        DocumentTile(title,details,f.takeUnless{restricted},mediaSuffix(m),thumbnail.takeUnless{restricted},
            loading && opened,failed,action,tap,ink)
    }else{
        val w=meta.optInt("width")
        val h=meta.optInt("height")
        var ratio by remember(identity){mutableFloatStateOf(if(w>0 && h>0)w.toFloat()/h else if(video)1.45f else 1f)}
        val preview:Any?=(if(video)poster else f)?:thumbnail
        val tileRatio=ratio.coerceIn(if(LocalIos.current).65f else .86f,1.91f)
        val tile=if(heightLimit==null)Modifier.aspectRatio(tileRatio) else Modifier.layout{child,limits->
            val height=limits.constrainHeight(minOf(heightLimit.dp.roundToPx(),(limits.maxWidth/tileRatio).roundToInt()))
            val placeable=child.measure(limits.copy(minHeight=height,maxHeight=height))
            layout(placeable.width,placeable.height){placeable.placeRelative(0,0)}
        }
        Box(Modifier.fillMaxWidth().then(tile)
            .clip(RoundedCornerShape(11.dp)).background(Color(0xff222729)).then(tap),contentAlignment=Alignment.Center){
            if(preview!=null)coil.compose.AsyncImage(preview,action,Modifier.fillMaxSize(),contentScale=ContentScale.Crop,
                onSuccess={state->
                    val d=state.result.drawable
                    if((w<=0 || h<=0) && d.intrinsicWidth>0 && d.intrinsicHeight>0)
                        ratio=d.intrinsicWidth.toFloat()/d.intrinsicHeight
                })
            when{
                loading && (opened || preview==null)->CircularProgressIndicator(Modifier.size(30.dp),color=Color.White,strokeWidth=2.dp)
                failed || video || preview==null->Icon(when{failed->Icons.Filled.Refresh;video->Icons.Filled.PlayArrow;else->Icons.Filled.Photo},
                    action,Modifier.size(50.dp).background(Color.Black.copy(.48f),CircleShape).padding(8.dp),tint=Color.White)
            }
            if(video && (seconds>0 || fileSize.isNotEmpty()))Row(Modifier.align(Alignment.BottomStart).padding(6.dp)
                .background(Color.Black.copy(.62f),CircleShape).padding(horizontal=8.dp,vertical=3.dp),
                verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Filled.Videocam,null,Modifier.size(16.dp),tint=Color.White)
                Text(if(seconds>0)" %d:%02d".format(seconds/60,seconds%60)else " "+fileSize,color=Color.White,fontSize=12.sp)
            }
            if(failed)Text("Tap to retry",Modifier.align(Alignment.TopCenter).padding(8.dp)
                .background(Color.Black.copy(.7f),CircleShape).padding(horizontal=10.dp,vertical=4.dp),color=Color.White,fontSize=13.sp)
        }
    }
    if(!opened)return
    // Do not replace the player when this same download completes.
    val currentStream=stream
    if(currentStream!=null){
        ConversationMedia(m,currentStream.target,options,currentStream,f!=null){
            opened=false
            if(file!=null)stream=null
        }
        return
    }
    if(f==null)return
    if(present!=null){
        LaunchedEffect(f){opened=false;present(m,f)}
    }else ConversationMedia(m,f,options){opened=false}
}

@Composable
internal fun ConversationMedia(m:Message,f:File,options:ExwaPrefs.Options,
    stream:VerifiedVideo?=null,complete:Boolean=true,close:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val doc=m.kind=="document"
    val video=m.kind=="video"
    val meta=remember(m.meta){runCatching{JSONObject(m.meta)}.getOrElse{JSONObject()}}
    val title=meta.optString("fileName").ifBlank{m.body.ifBlank{"Document"}}
    val fileSize=android.text.format.Formatter.formatShortFileSize(ctx,f.length())
    val save=rememberDeviceSave(when(m.kind) {
        "image"->when(mediaSuffix(m)){"png"->"image/png"; "webp"->"image/webp";else->"image/jpeg"}
        "video"->"video/mp4";else->"application/octet-stream"
    }){uri->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                uri.write(ctx) {out->
                    f.inputStream().use{it.copyTo(out,65536)}
                }
            }.isSuccess}
            ctx.notice(if(ok)uri.result else "Couldn’t save file")
        }
    }
    if(doc){
        val ext=mediaSuffix(m)
        DocumentViewer(m,f,options,title,ext.uppercase()+" · "+fileSize,{save.launch("exwa."+ext)},close)
        return
    }
    var forward by remember{mutableStateOf(false)}
    var sticker by remember{mutableStateOf(false)}
    var reply by remember{mutableStateOf("")}
    var sending by remember{mutableStateOf(false)}
    MediaWindow(close){
        var controls by remember{mutableStateOf(true)}
        val captionPosition=rememberScrollState()
        var clipError by remember(f){mutableStateOf<ClipProblem?>(null)}
        var clipAttempt by remember(f){mutableIntStateOf(0)}
        val focus=androidx.compose.ui.platform.LocalFocusManager.current
        Surface(Modifier.fillMaxSize(),color=Color(0xff17232d),contentColor=Color.White){
            val ambient by produceState(Color(0xff273540),f){
                if(!video)value=withContext(Dispatchers.IO){
                    runCatching{
                        val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        android.graphics.BitmapFactory.decodeFile(f.path,options)
                        options.inJustDecodeBounds=false
                        var sample=1
                        while(maxOf(options.outWidth,options.outHeight)/sample>48)sample*=2
                        options.inSampleSize=sample
                        val b=android.graphics.BitmapFactory.decodeFile(f.path,options)?:return@runCatching Color(0xff273540)
                        val mean=android.graphics.Bitmap.createScaledBitmap(b,1,1,true)
                        val tint=Color(mean.getPixel(0,0))
                        if(mean!==b)mean.recycle()
                        b.recycle()
                        tint
                    }.getOrDefault(Color(0xff273540))
                }
            }
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(Color(0xff17232d),androidx.compose.ui.graphics.lerp(Color(0xff17232d),ambient,.42f),Color(0xff17232d)))))
            BoxWithConstraints(Modifier.fillMaxSize().then(if(video)Modifier else viewerEntrance()).windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))){
            val typing=WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)>0
            val compact=maxHeight<215.dp
            var imageRatio by remember(f){mutableFloatStateOf(
                if(video)clipRatio(meta.optInt("width"),meta.optInt("height"),1f) else 0f)}
            val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
            val side=controls && useSideViewer(maxWidth.value,maxHeight.value,imageRatio,typing,scale)
            val captionLimit=if(side)minOf(126.dp,(maxHeight-152.dp).coerceAtLeast(32.dp)) else 86.dp
            val rail=if(side)viewerRailWidth(maxWidth.value,scale).dp else 0.dp
            // Measure the controls first. The media gets the entire remaining rectangle.
            // Keep one composition for the field so a keyboard change cannot lose its focus.
            androidx.compose.ui.layout.Layout(content={
                Box{
                if(controls && !(compact && typing))Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick={close()}){Icon(Icons.Filled.ArrowBackIosNew,"Close",Modifier.size(20.dp))}
                    Column(Modifier.weight(1f)){
                        Text(when{m.fromMe->"You";m.senderName.isNotBlank()->m.senderName;video->"Video";else->"Photo"},
                            color=Color.White,fontSize=15.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(if(side)android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(m.ts))
                            else android.text.format.DateUtils.getRelativeTimeSpanString(m.ts,System.currentTimeMillis(),60000).toString(),
                            fontSize=12.sp,lineHeight=16.sp,color=Color.White.copy(.78f),maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    if(!complete)CircularProgressIndicator(Modifier.size(22.dp),color=Color.White,strokeWidth=2.dp)
                    if(complete && options.on("export",default=true)){
                        IconButton(onClick={save.launch("exwa."+mediaSuffix(m))}){Icon(Icons.Filled.Download,"Download")}
                        IconButton(onClick={forward=true}){Icon(Icons.Filled.Forward,"Forward")}
                        IconButton(onClick={sticker=true}){LineSymbol("sticker",Color.White,"Create sticker")}
                    }
                }
                }
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                    if(video){
                        val problem=clipError
                        if(problem==null)key(f,clipAttempt){
                            InlineClip(f,!sticker && !forward,{imageRatio=it},{clipError=it},stream=stream)
                        }else{
                            Column(Modifier.padding(horizontal=12.dp).verticalScroll(rememberScrollState()),
                                horizontalAlignment=Alignment.CenterHorizontally){
                                Icon(Icons.Filled.VideocamOff,null,Modifier.size(32.dp),tint=Color.White.copy(.84f))
                                Text(problem.description,Modifier.padding(vertical=8.dp),color=Color.White,
                                    fontSize=15.sp,lineHeight=20.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                                if(problem==ClipProblem.TEMPORARY)TextButton(onClick={clipAttempt++;clipError=null}){
                                    Text("Retry",color=Color.White,fontWeight=FontWeight.SemiBold)
                                }
                            }
                        }
                    }else{
                        val orientation=androidx.compose.ui.platform.LocalConfiguration.current.orientation
                        var zoom by remember(f,orientation) {mutableFloatStateOf(1f)}
                        var offset by remember(f,orientation) {mutableStateOf(Offset.Zero)}
                        var loadError by remember(f){mutableStateOf(false)}
                        var attempt by remember(f){mutableIntStateOf(0)}
                        var viewport by remember(f) {mutableStateOf(androidx.compose.ui.unit.IntSize.Zero)}
                        fun clamp(p:Offset):Offset=clampPhotoPan(p,viewport.width.toFloat(),viewport.height.toFloat(),imageRatio,zoom)
                        val transform=rememberTransformableState{factor,pan,_->
                            val prior=zoom
                            val start=clamp(offset)
                            zoom=(zoom*factor).coerceIn(1f,5f)
                            offset=clamp(start*(zoom/prior)+pan)
                        }
                        Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged{next->
                            // The keyboard may invert the viewport aspect. Keep the
                            // user's zoom and pan until an actual orientation change.
                            viewport=next
                        }.transformable(transform).pointerInput(f,orientation,typing){
                            detectTapGestures(onTap={focus.clearFocus();if(!typing)controls=!controls},onDoubleTap={pt->
                                zoom=if(zoom>1f)1f else 2.5f
                                offset=clamp((Offset(size.width*.5f,size.height*.5f)-pt)*(zoom-1))
                            })
                        }){
                            key(attempt){
                            coil.compose.AsyncImage(f,"Full image",contentScale=ContentScale.Fit,
                                onError={loadError=true},onSuccess={result->
                                    loadError=false
                                    val d=result.result.drawable
                                    if(d.intrinsicWidth>0 && d.intrinsicHeight>0)imageRatio=d.intrinsicWidth.toFloat()/d.intrinsicHeight
                                },modifier=Modifier.fillMaxSize().graphicsLayer{
                                    scaleX=zoom;scaleY=zoom
                                    val safe=clamp(offset)
                                    translationX=safe.x;translationY=safe.y
                                })
                            }
                            if(loadError)TextButton(onClick={loadError=false;attempt++},
                                modifier=Modifier.align(Alignment.Center)){
                                Text("Couldn’t open photo · Retry",color=Color.White)
                            }else if(imageRatio<=0f)CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp),
                                color=Color.White,strokeWidth=2.dp)
                        }
                    }
                }
                Column{
                if(controls){
                if(!typing && !compact && m.body.isNotBlank())Text(m.body,Modifier.fillMaxWidth().heightIn(max=captionLimit)
                    .verticalScroll(captionPosition).padding(horizontal=16.dp,vertical=6.dp),
                    color=Color.White,fontSize=15.sp,lineHeight=20.sp)

                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=9.dp),
                        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                        if(complete && video && clipError==null && options.on("pip",default=true) && !options.concealed(m.chatId))
                            IconButton(onClick={close();ClipPlayer.open(ctx,f,null,true,options.on("speed",default=true),download=options.on("export",default=true))}){
                                Icon(Icons.Filled.PictureInPictureAlt,"Speed and picture in picture",tint=Color.White)
                            }
                        BasicTextField(reply,{reply=it.take(4096)},Modifier.weight(1f).popupPanel(Color(0x80202020),22.dp)
                            .heightIn(min=44.dp).padding(horizontal=15.dp,vertical=10.dp),maxLines=if(compact)1 else 3,enabled=!sending,
                            cursorBrush=androidx.compose.ui.graphics.SolidColor(Color(0xff25d366)),
                            textStyle=LocalTextStyle.current.copy(color=Color.White,fontSize=16.sp,lineHeight=21.sp),
                            decorationBox={edit->Box(contentAlignment=Alignment.CenterStart){
                                if(reply.isEmpty())Text("Reply",fontSize=16.sp,color=Color.White.copy(.72f));edit()
                            }})
                        IconButton(modifier=Modifier.size(44.dp).background(if(reply.isBlank())Color.White.copy(.18f) else Color(0xff25d366),CircleShape),
                            enabled=!sending && reply.isNotBlank(),onClick={
                            sending=true
                            scope.launch{
                                val ok=runCatching{
                                    val author=if(m.fromMe)ExwaPrefs(ctx).phone.first().filter{it.isDigit()}+"@s.whatsapp.net" else m.sender.ifBlank{m.chatId}
                                    Outbox.enqueue(ctx,"messages.reply",JSONObject().put("to",m.chatId).put("text",reply.trim())
                                        .put("quoteId",m.id).put("quoteAuthor",author).put("quoteBody",m.body.ifBlank{m.kind}))
                                }.isSuccess
                                if(ok){reply="";close()}else ctx.notice("Couldn’t save reply")
                                sending=false
                            }
                        }){Icon(Icons.Filled.Send,"Send reply",tint=if(reply.isBlank())Color.LightGray else Color.Black)}
                    }
                }
                }
            },modifier=Modifier.fillMaxSize()){children,limits->
                val w=limits.maxWidth
                val h=limits.maxHeight
                val controlsWidth=if(side)rail.roundToPx().coerceAtMost(w) else w
                val available=limits.copy(minWidth=controlsWidth,maxWidth=controlsWidth,minHeight=0)
                val footer=children[2].measure(available.copy(maxHeight=if(side || typing)h else minOf(h,maxOf(62.dp.roundToPx(),h/2))))
                val header=children[0].measure(available.copy(maxHeight=(h-footer.height).coerceAtLeast(0)))
                val mw=if(side)w-controlsWidth else w
                val mh=if(side)h else (h-header.height-footer.height).coerceAtLeast(0)
                val media=children[1].measure(androidx.compose.ui.unit.Constraints.fixed(mw,mh))
                layout(w,h){
                    media.placeRelative(0,if(side)0 else header.height)
                    header.placeRelative(w-controlsWidth,0)
                    footer.placeRelative(w-controlsWidth,h-footer.height)
                }
            }
        }
        }
        if(sticker)StickerEditor(m){sticker=false}
        if(forward)ForwardMessage(m){forward=false}
    }
}

internal enum class ClipProblem(val description:String){
    FORMAT("This video is damaged or in an unsupported format."),
    MISSING("This video is no longer on this device."),
    TEMPORARY("Couldn’t play this video.")
}

internal fun clipProblem(code:Int)=when(code){
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES->ClipProblem.FORMAT
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND->ClipProblem.MISSING
    else->ClipProblem.TEMPORARY
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun InlineClip(file:File,active:Boolean,onRatio:(Float)->Unit,fail:(ClipProblem)->Unit,documentZoom:DocumentZoom?=null,stream:VerifiedVideo?=null){
    val ctx=LocalContext.current
    val player=remember(file){
        try{ExoPlayer.Builder(ctx).build()}catch(_:RuntimeException){null}
    }
    if(player==null){
        LaunchedEffect(file){fail(ClipProblem.TEMPORARY)}
        return
    }
    // Listen before preparing. A bad file can fail before the first frame.
    val updateRatio by rememberUpdatedState(onRatio)
    val failure by rememberUpdatedState(fail)
    DisposableEffect(player){
        val observer=object:Player.Listener{
            override fun onVideoSizeChanged(videoSize:VideoSize){
                val ratio=clipRatio(videoSize.width,videoSize.height,videoSize.pixelWidthHeightRatio)
                if(ratio>0f)updateRatio(ratio)
            }
            override fun onPlayerError(error:PlaybackException){failure(clipProblem(error.errorCode))}
        }
        player.addListener(observer)
        try{
            player.setAudioAttributes(AudioAttributes.DEFAULT,true)
            if(stream!=null)player.setMediaSource(stream.source())
            else player.setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.fromFile(file)))
            player.prepare()
            if(active)player.play()
        }catch(_:RuntimeException){failure(ClipProblem.TEMPORARY)}
        onDispose{player.removeListener(observer);player.release()}
    }
    LaunchedEffect(active){if(!active)player.pause()}
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP){player.pause()}
    androidx.compose.ui.viewinterop.AndroidView(factory={context->
        val view=if(documentZoom==null)PlayerView(context) else android.view.LayoutInflater.from(context)
            .inflate(app.orubus.exwa.R.layout.document_video,android.widget.FrameLayout(context),false) as PlayerView
        view.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        view.player=player
        view
    },onRelease={it.player=null},modifier=Modifier.fillMaxSize(),update={view->
        // Transform only the decoded picture. Transport controls and seeking remain accessible.
        if(documentZoom!=null)view.videoSurfaceView?.let{surface->
            surface.scaleX=documentZoom.scale
            surface.scaleY=documentZoom.scale
            surface.translationX=documentZoom.offset.x*surface.width
            surface.translationY=documentZoom.offset.y*surface.height
        }
    })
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
        val save=registerDeviceSave("video/mp4"){uri->
            if(uri!=null)lifecycleScope.launch {
                val ok=withContext(Dispatchers.IO) {runCatching {
                    uri.write(this@ClipPlayer){out->
                        if(file!=null)file.inputStream().use{it.copyTo(out)} else out.write(requireNotNull(bytes))
                    }
                }.isSuccess}
                notice(if(ok)uri.result else "Couldn’t save video")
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
        bar?.visibility=if(on)android.view.View.GONE else android.view.View.VISIBLE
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
    var bytes by remember(m.id){mutableStateOf<File?>(null)}
    var error by remember(m.id){mutableStateOf(false)}
    var busy by remember(m.id){mutableStateOf(false)}
    val writer=rememberDeviceSave(requireNotNull(mime)) {uri->
        if(uri!=null)scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                check(System.currentTimeMillis()-m.ts in 0L until 86400000L)
                uri.write(ctx) {out->requireNotNull(bytes).inputStream().use{it.copyTo(out,65536)}}
            }.isSuccess}
            ctx.notice(if(ok)uri.result else "Status unavailable")
        }
    }
    if(bytes==null) {
        TextButton(enabled=!busy,onClick={
            scope.launch {
                busy=true
                try { bytes=StickerMedia.mediaFile(ctx,story) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){error=true}
                finally {busy=false}
            }
        }){Text(when {busy->"Loading…";error->"Unavailable · Retry";else->"Load "+type})}
    } else {
        if(type=="image") coil.compose.AsyncImage(bytes,"Image update",Modifier.fillMaxWidth().heightIn(max=280.dp))
        if(type=="video") TextButton(onClick={ClipPlayer.open(ctx,bytes,null,false,speed,m.ts+86400000L)}){Text("Play video")}
        if(type=="audio") VoicePlayer(MaterialTheme.colorScheme.primary,0,fileSource={requireNotNull(bytes)})
        if(canSave) TextButton(onClick={writer.launch("status."+(android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"))}){Text("Save "+type)}
    }
}

// Only crop the inline tile. Reserve space for the header, composer, time
// and caption on a short display, so the center play target stays reachable.
internal fun tileHeightLimit(width:Int,height:Int,fontScale:Float,caption:Boolean):Int?{
    if(height>=480 || width<=height)return null
    val reserve=if(caption)(38*fontScale.coerceIn(1f,2f)).roundToInt() else 0
    return (height-152-reserve).coerceAtLeast(112)
}

internal fun clipRatio(width:Int,height:Int,pixelRatio:Float):Float{
    if(width<=0 || height<=0 || !pixelRatio.isFinite() || pixelRatio<=0f)return 0f
    return (width.toFloat()/height*pixelRatio).takeIf{it.isFinite()} ?: 0f
}

internal fun viewerRailWidth(width:Float,fontScale:Float):Float{
    // Leave room for a full time label alongside the four actions.
    val minimum=286f+50f*(fontScale-1f).coerceIn(0f,1f)
    return minOf((width-200f).coerceAtLeast(0f),(width*.38f).coerceIn(minimum,356f))
}

internal fun useSideViewer(width:Float,height:Float,ratio:Float,typing:Boolean,fontScale:Float=1f):Boolean{
    if(width<500f || width<=height*1.28f || height<=0f)return false
    if(typing)return true
    val available=width-viewerRailWidth(width,fontScale)
    // Choose the layout that shows the larger uncropped photo or video.
    return ratio>0f && minOf(available,height*ratio)>minOf(width,(height-110f)*ratio)
}

internal fun clampPhotoPan(p:Offset,w:Float,h:Float,ratio:Float,zoom:Float):Offset{
    if(w<=0f || h<=0f || ratio<=0f || zoom<=1f)return Offset.Zero
    val x=maxOf(0f,(minOf(w,h*ratio)*zoom-w)*.5f)
    val y=maxOf(0f,(minOf(h,w/ratio)*zoom-h)*.5f)
    return Offset(if(x==0f)0f else p.x.coerceIn(-x,x),if(y==0f)0f else p.y.coerceIn(-y,y))
}
