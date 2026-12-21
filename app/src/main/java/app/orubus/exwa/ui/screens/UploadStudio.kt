package app.orubus.exwa.ui.screens

import android.net.Uri
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever as Metadata
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlin.math.*

private val jade=Color(0xff20d478)
private val glass=Color(0xa5272727)
private val white=Color.White
private data class Frames(val ratio:Float,val ms:Long,val bytes:Long,val shots:List<Bitmap>)

@Composable
private fun Tool(icon:ImageVector,label:String,active:Boolean=false,click:()->Unit){
    IconButton(onClick=click,modifier=Modifier.size(41.dp)){
        Box(Modifier.size(35.dp).background(if(active)jade else glass,CircleShape),contentAlignment=Alignment.Center){
            Icon(icon,label,Modifier.size(21.dp),tint=if(active)Color.Black else white)
        }
    }
}

@Composable
internal fun UploadStudio(uri:Uri,video:Boolean,edit:UploadEdit,update:(UploadEdit)->Unit,
    immersive:(Boolean)->Unit={},back:(()->Unit)?=null,stickerSource:Bitmap?=null,caption:String="",more:(@Composable ()->Unit)?=null){
    val ctx=LocalContext.current
    val focusManager=androidx.compose.ui.platform.LocalFocusManager.current
    val stickerMode=stickerSource!=null
    val history=remember{mutableStateListOf<UploadEdit>()}
    var marker by remember{mutableStateOf(false)}
    var brush by remember(uri){mutableStateOf(PhotoBrush.Ink)}
    val redo=remember{mutableStateListOf<UploadEdit>()}
    val latest by rememberUpdatedState(edit)
    var mode by remember{mutableStateOf("")}
    var before by remember{mutableStateOf(edit)}
    var style by remember{mutableStateOf(Decal())}
    var writing by remember{mutableStateOf("")}
    var selected by remember{mutableIntStateOf(-1)}
    var moving by remember{mutableStateOf(false)}
    val undoneStrokes=remember{mutableStateListOf<LineInk>()}
    var width by remember{mutableFloatStateOf(.014f)}
    var color by remember{mutableIntStateOf(android.graphics.Color.WHITE)}
    var playing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    val player=remember{if(video)ExoPlayer.Builder(ctx).build() else null}
    val audio=remember{if(stickerMode)null else ExoPlayer.Builder(ctx).build()}
    val frames by produceState<Frames?>(null,uri,stickerSource){
        if(stickerSource!=null){
            value=Frames(stickerSource.width.toFloat()/stickerSource.height,0,0,listOf(stickerSource))
            return@produceState
        }
        try{
            val bytes=withContext(Dispatchers.IO){runCatching{ctx.contentResolver.openAssetFileDescriptor(uri,"r")?.use{it.length}}.getOrNull()?:-1}
            if(!video){
                val pic=withContext(Dispatchers.IO){readPhoto(ctx,uri,1440)}
                value=Frames(pic.width.toFloat()/pic.height,0,bytes,listOf(pic))
            }else withContext(Dispatchers.IO){
                val m=Metadata()
                try{
                    m.setDataSource(ctx,uri)
                    fun read(k:Int)=m.extractMetadata(k)?.toIntOrNull()?:0
                    val w=read(Metadata.METADATA_KEY_VIDEO_WIDTH);val h=read(Metadata.METADATA_KEY_VIDEO_HEIGHT)
                    val length=read(Metadata.METADATA_KEY_DURATION).toLong()
                    require(w>0 && h>0 && length>0)
                    val ratio=if(read(Metadata.METADATA_KEY_VIDEO_ROTATION)%180==0)w.toFloat()/h else h.toFloat()/w
                    val shots=mutableListOf<Bitmap>()
                    withContext(Dispatchers.Main){value=Frames(ratio,length,bytes,emptyList())}
                    for(i in 0..11){
                        ensureActive()
                        val stamp=i*length*1000/12
                        val bmp=runCatching{
                            if(android.os.Build.VERSION.SDK_INT>=27)m.getScaledFrameAtTime(stamp,Metadata.OPTION_CLOSEST_SYNC,120,120)
                            else m.getFrameAtTime(stamp,Metadata.OPTION_CLOSEST_SYNC)?.let{Bitmap.createScaledBitmap(it,96,96,true)}
                        }.getOrNull()?:continue
                        shots+=bmp
                        if(i%3==0 || i==11)withContext(Dispatchers.Main){value=Frames(ratio,length,bytes,shots.toList())}
                    }
                }finally{m.release()}
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){error=true}
    }
    DisposableEffect(uri){
        player?.apply{
            setMediaItem(androidx.media3.common.MediaItem.fromUri(uri))
            addListener(object:androidx.media3.common.Player.Listener{
                override fun onPlayerError(e:androidx.media3.common.PlaybackException){error=true;playing=false}
            })
            prepare()
        }
        onDispose{player?.release();audio?.release()}
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE){
        playing=false;player?.pause();audio?.pause()
    }
    val data=frames
    val duration=if(video)data?.ms?:0L else edit.photoMs
    val stop=if(edit.end>0)edit.end else duration
    var position by remember{mutableLongStateOf(0)}
    LaunchedEffect(edit.muted){player?.volume=if(edit.muted)0f else 1f}
    LaunchedEffect(playing,edit.start,stop,edit.track,mode=="preview"){
        if(!playing){
            player?.pause();audio?.pause()
            if(position !in edit.start until stop){position=edit.start;player?.seekTo(edit.start)}
            return@LaunchedEffect
        }
        if(stop<=edit.start){playing=false;return@LaunchedEffect}
        if(position>=stop-80 || position<edit.start)position=edit.start
        player?.seekTo(position)
        player?.play()
        if(audio!=null)edit.track?.let{
            audio.setMediaItem(androidx.media3.common.MediaItem.Builder().setUri(it.uri)
                .setClippingConfiguration(androidx.media3.common.MediaItem.ClippingConfiguration.Builder().setStartPositionMs(it.offset).build()).build(),
                (position-edit.start)%(it.length-it.offset).coerceAtLeast(1L))
            audio.repeatMode=androidx.media3.common.Player.REPEAT_MODE_ONE
            audio.prepare();audio.play()
        }
        val t=android.os.SystemClock.elapsedRealtime()-position
        while(isActive){
            delay(40)
            position=player?.currentPosition?:android.os.SystemClock.elapsedRealtime()-t
            if(position>=stop-30 || player?.playbackState==androidx.media3.common.Player.STATE_ENDED){
                position=edit.start;player?.seekTo(position);playing=false
                break
            }
        }
    }
    fun save(e:UploadEdit){redo.clear();if(history.size>=18)history.removeAt(0);if(history.lastOrNull()!=e)history.add(e)}
    fun commit(e:UploadEdit){if(e!=latest){save(latest);update(e)}}
    fun enter(tool:String){
        playing=false;before=latest;mode=tool
        selected=-1
        if(tool=="ink")undoneStrokes.clear()
        if(tool=="preview"){
            focusManager.clearFocus()
            position=edit.start
            playing=video || edit.track!=null
        }
        immersive(tool in listOf("text","ink","crop","preview"))
    }
    fun leave(){
        if(mode=="preview")playing=false
        mode="";selected=-1;immersive(false)
    }
    fun cancel(){update(before);leave()}
    fun insert(d:Decal){
        val index=latest.layers.size
        commit(latest.copy(layers=latest.layers+d));leave();selected=index
    }
    fun text(initial:String="",which:Int=-1){
        enter("text");selected=which
        style=edit.layers.getOrNull(which)?:Decal(color=color)
        writing=if(which<0)initial else style.text
        color=style.color
    }
    fun confirm(){
        if(mode=="text"){
            if(writing.isNotBlank()){
                val d=style.copy(text=writing.trim(),color=color)
                val layers=if(selected in edit.layers.indices)edit.layers.toMutableList().apply{set(selected,d)} else edit.layers+d
                val index=if(selected in edit.layers.indices)selected else edit.layers.size
                commit(edit.copy(layers=layers))
                leave();selected=index
                return
            }
        }else if(before!=edit)save(before)
        leave()
    }
    androidx.activity.compose.BackHandler(enabled=mode.isNotEmpty() || selected>=0){if(mode.isEmpty())selected=-1 else cancel()}
    if(mode=="music")MusicLibrary(edit.track,stop-edit.start,!video,::leave){song,ms->
        commit(edit.copy(track=song,photoMs=ms,muted=if(song!=null && edit.track==null)true else edit.muted))
        position=edit.start;leave()
    }
    if(mode=="art")ArtLibrary(::leave,::insert,allowMusic=!stickerMode){t->
        if(t=="Music")enter("music") else text(when(t){"Location"->"📍 ";"Question"->"❓ ";"Reaction"->"💚 ";else->"📷 Add yours  "})
    }
    val trim=mode=="crop"
    val previewing=mode=="preview"
    val typing=mode=="text"
    val draw=mode=="ink"
    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds(),contentAlignment=Alignment.Center){
        if(data==null && !error)CircularProgressIndicator(color=white)
        if(error)Text("Preview unavailable",color=white)
        if(data!=null){
            val angle=if(trim)0 else edit.turns
            val cut=if(trim)Cut() else edit.cut
            val ratio=if(trim)data.ratio else edit.ratio(data.ratio)
            BoxWithConstraints(Modifier.fillMaxSize().then(if(trim)Modifier.padding(horizontal=16.dp,vertical=60.dp) else Modifier),contentAlignment=Alignment.Center){
                val w=minOf(maxWidth,maxHeight*ratio)
                val h=w/ratio
                if(w<=0.dp || h<=0.dp)return@BoxWithConstraints
                Box(Modifier.size(w,h).clipToBounds(),contentAlignment=Alignment.Center){
                    // Never measure a TextureView at the inverse crop size.
                    // A tight crop could otherwise create a 10,000px surface.
                    val frame=Modifier.fillMaxSize().graphicsLayer{
                        val transform=studioTransform(size.width,size.height,cut,angle,!trim && edit.mirror)
                        rotationZ=angle*90f
                        scaleX=transform.sx
                        scaleY=transform.sy
                        translationX=transform.x
                        translationY=transform.y
                    }
                    if(video)androidx.compose.ui.viewinterop.AndroidView(factory={context->
                        android.view.TextureView(context).also{player?.setVideoTextureView(it)}
                    },modifier=frame)
                    else Image(data.shots.first().asImageBitmap(),null,frame,contentScale=ContentScale.FillBounds)
                    if(trim)CropGuides(edit.cut){update(latest.copy(cut=it))}
                    else {
                        val obscured=edit.ink.any{it.brush!=PhotoBrush.Ink}
                        val sample=remember(data,obscured,edit.cut,edit.turns,edit.mirror){
                            if(!video && obscured)brushSample(data.shots.first(),edit) else null
                        }
                        val rendered=if(typing && selected>=0)edit.copy(layers=edit.layers.filterIndexed{i,_->i!=selected}) else edit
                        val layouts=rendered.layers.map { d ->
                            remember(d.text,d.sticker,d.color,d.backing,d.align,d.font){DecalLayout(d)}
                        }
                        Canvas(Modifier.fillMaxSize()){
                            paintEdits(drawContext.canvas.nativeCanvas,rendered,size.width.roundToInt(),size.height.roundToInt(),sample,layouts)
                        }
                        if(draw)Box(Modifier.fillMaxSize().pointerInput(width,color,marker,brush){
                            awaitEachGesture{
                                val start=awaitFirstDown()
                                val pts=mutableListOf<Pair<Float,Float>>()
                                val old=latest
                                fun line(at:Offset){
                                    pts+=at.x/size.width to at.y/size.height
                                    update(old.copy(ink=old.ink+LineInk(pts.toList(),if(marker)(color and 0xffffff) or 0x66000000 else color,when{brush!=PhotoBrush.Ink->width*5f;marker->width*2.2f;else->width},brush)))
                                }
                                undoneStrokes.clear();start.consume();line(start.position)
                                drag(start.id){it.consume();line(it.position)}
                            }
                        })
                        if(mode.isEmpty()){
                            LayerControls(edit,layouts,selected,onTap={found->
                                when{
                                    found>=0 && selected==found && edit.layers[found].sticker==null -> text(which=found)
                                    found>=0 -> {selected=found;playing=false}
                                    selected>=0 -> selected=-1
                                    video || latest.track!=null -> playing=!playing
                                }
                            },onBegin={index,original->
                                save(original)
                                selected=index
                                playing=false
                            },update=update,onMoving={moving=it})
                        }
                    }
                }
            }
            if((video || edit.track!=null) && !playing && mode.isEmpty() && selected<0)
                IconButton(onClick={playing=true},Modifier.then(if(edit.layers.isNotEmpty())Modifier.align(Alignment.BottomCenter).padding(bottom=9.dp) else Modifier)
                    .size(if(edit.layers.isNotEmpty())43.dp else 56.dp).background(white.copy(.7f),CircleShape)){
                    Icon(Icons.Default.PlayArrow,"Play preview",Modifier.size(40.dp),tint=Color.Black)
                }
        }
        if(previewing){
            Column(Modifier.fillMaxSize().padding(vertical=4.dp)){
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Tool(Icons.Default.ArrowBack,"Back to editing"){leave()}
                    Spacer(Modifier.weight(1f))
                    if(video || edit.track!=null){
                        Text(clipClock((position-edit.start).coerceAtLeast(0L))+" / "+clipClock(stop-edit.start),
                            Modifier.background(glass,CircleShape).padding(horizontal=10.dp,vertical=6.dp),
                            color=white,fontSize=13.sp)
                        Tool(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,
                            if(playing)"Pause preview" else "Play preview"){playing=!playing}
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.BottomCenter){
                    if(caption.isNotBlank())StoryCaption(caption,rememberScrollState()){playing=false}
                }
            }
        }
        if(typing)Box(Modifier.fillMaxSize().background(Color.Black.copy(.54f)))
        if(!moving && !previewing)Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal=6.dp,vertical=6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                if(typing || draw || trim){
                    Tool(Icons.Default.Check,"Apply",true,::confirm)
                    Spacer(Modifier.weight(1f))
                    if(typing){
                        Tool(listOf(Icons.Default.FormatAlignLeft,Icons.Default.FormatAlignCenter,Icons.Default.FormatAlignRight)[style.align],"Text alignment"){
                            style=style.copy(align=(style.align+1)%3)}
                        Tool(Icons.Default.FormatColorText,"Text background"){
                            val next=(style.backing+1)%3;style=style.copy(backing=next)
                            if(next==2 && color==android.graphics.Color.WHITE)color=android.graphics.Color.BLACK
                            else if(next==1 && color==android.graphics.Color.BLACK)color=android.graphics.Color.WHITE
                        }
                    }
                    if(trim)Tool(Icons.Default.Refresh,"Reset crop"){update(edit.copy(cut=Cut(),turns=0,mirror=false))}
                    if(draw && edit.ink.size>before.ink.size)Tool(Icons.Default.Undo,"Undo stroke"){
                        undoneStrokes.add(edit.ink.last());update(edit.copy(ink=edit.ink.dropLast(1)))
                    }
                    if(draw && undoneStrokes.isNotEmpty())Tool(Icons.Default.Redo,"Redo stroke"){
                        update(edit.copy(ink=edit.ink+undoneStrokes.removeAt(undoneStrokes.lastIndex)))
                    }
                    Tool(Icons.Default.Close,"Cancel tool",click=::cancel)
                }else{
                    if(back!=null)Tool(Icons.Default.Close,"Back",click=back)
                    if(history.isNotEmpty())Tool(Icons.Default.Undo,"Undo"){redo.add(edit);update(history.removeAt(history.lastIndex));selected=-1}
                    if(redo.isNotEmpty())Tool(Icons.Default.Redo,"Redo"){history.add(edit);update(redo.removeAt(redo.lastIndex));selected=-1}
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.weight(12f,false).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                        if(!stickerMode && data!=null && !error)Tool(Icons.Default.Visibility,"Preview edits"){enter("preview")}
                        if(!stickerMode)Tool(Icons.Default.MusicNote,"Music",edit.track!=null){enter("music")}
                        Tool(Icons.Default.CropRotate,"Crop and rotate"){enter("crop")}
                        Tool(Icons.Default.StickyNote2,"Stickers"){enter("art")}
                        Tool(Icons.Default.TextFields,"Add text"){text()}
                        Tool(Icons.Default.Edit,"Draw"){enter("ink")}
                        more?.invoke()
                    }
                }
            }
            if(video && data!=null && !trim && !typing && !draw && selected<0 && data.ms>0){
                TrimStrip(data,edit,position,{save(edit);playing=false}){l,r,seek->
                    update(latest.copy(start=l,end=if(r==data.ms)0 else r))
                    position=seek;player?.seekTo(seek)
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    Tool(if(edit.muted)Icons.Default.VolumeOff else Icons.Default.VolumeUp,"Original audio",edit.muted){commit(edit.copy(muted=!edit.muted))}
                    val bytes=if(data.bytes>0 && !edit.changed)"  ·  "+android.text.format.Formatter.formatShortFileSize(ctx,data.bytes) else ""
                    Text(clipClock(stop-edit.start)+bytes,Modifier.background(glass,RoundedCornerShape(8.dp)).padding(7.dp),color=white,fontSize=12.sp)
                }
            }
            if(!typing && !draw && !trim)edit.track?.let{
                Text("♫  "+it.title,Modifier.clip(CircleShape).background(glass).clickable{enter("music")}.padding(8.dp),
                    maxLines=1,overflow=TextOverflow.Ellipsis,color=white,fontSize=12.sp)
            }
        }
        if((draw && brush==PhotoBrush.Ink) || typing)Spectrum(Modifier.align(Alignment.CenterEnd).padding(end=8.dp).fillMaxHeight(.52f)){color=it}
        if(typing){
            val focus=remember{androidx.compose.ui.focus.FocusRequester()}
            LaunchedEffect(Unit){focus.requestFocus()}
            val align=listOf(TextAlign.Start,TextAlign.Center,TextAlign.End)[style.align]
            val bg=when(style.backing){1->Color.Black;2->white;else->Color.Transparent}
            BasicTextField(writing,{writing=it.take(320)},Modifier.fillMaxWidth(.79f).padding(vertical=54.dp).background(bg,RoundedCornerShape(6.dp)).padding(6.dp)
                .focusRequester(focus),cursorBrush=SolidColor(jade),maxLines=6,
                textStyle=TextStyle(fontSize=22.sp,color=Color(color),textAlign=align,fontFamily=FontFamily(face(style.font))),
                decorationBox={inner->if(writing.isEmpty())Text("Add text",color=Color(color).copy(.7f),textAlign=TextAlign.Center);inner()})
        }
        if(!moving && !previewing)Row(Modifier.align(Alignment.BottomCenter).padding(6.dp)
            .then(if(mode.isEmpty() && selected>=0)Modifier.background(Color.Black.copy(.68f),CircleShape) else Modifier)
            .horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
            if(typing)for(i in faceNames.indices){
                Text("Aa",Modifier.padding(3.dp).semantics{contentDescription=faceTitles[i]+" font"}.clip(CircleShape).background(if(i==style.font)white else glass)
                    .clickable{style=style.copy(font=i)}.padding(9.dp),color=if(i==style.font)Color.Black else white,fontFamily=FontFamily(face(i)),fontSize=16.sp)
            }
            if(draw){
                Tool(Icons.Default.BorderColor,"Highlighter",marker){brush=PhotoBrush.Ink;marker=!marker}
                if(!video){
                    Tool(Icons.Default.GridOn,"Pixelate",brush==PhotoBrush.Pixelate){
                        brush=if(brush==PhotoBrush.Pixelate)PhotoBrush.Ink else PhotoBrush.Pixelate
                        marker=false
                    }
                    Tool(Icons.Default.BlurOn,"Blur",brush==PhotoBrush.Blur){
                        brush=if(brush==PhotoBrush.Blur)PhotoBrush.Ink else PhotoBrush.Blur
                        marker=false
                    }
                }
            }
            if(draw)for(v in listOf(.006f,.014f,.034f)){
                Box(Modifier.padding(horizontal=18.dp).size(42.dp).clip(CircleShape).background(if(width==v)white else glass)
                    .clickable{width=v},contentAlignment=Alignment.Center){
                    Canvas(Modifier.size(24.dp)){
                        val path=Path().apply{moveTo(2f,size.height*.75f);cubicTo(size.width*.5f,-size.height,size.width*.45f,size.height*1.7f,size.width,size.height*.25f)}
                        drawPath(path,if(width==v)Color.Black else white,style=Stroke(width=size.width*(.04f+v*4)))
                    }
                }
            }
            if(trim && data!=null){
                Tool(Icons.Default.Flip,"Flip horizontally",edit.mirror){update(edit.copy(mirror=!edit.mirror))}
                Tool(Icons.Default.RotateRight,"Rotate 90 degrees"){update(edit.copy(turns=(edit.turns+1)%4))}
                for((label,r) in listOf("Free" to 0f,"1:1" to 1f,"4:5" to .8f,"9:16" to .5625f,"16:9" to 1.7778f)){
                    Text(label,Modifier.clip(CircleShape).background(glass).clickable{
                        val f=if(edit.turns%2==1 && r>0)1/r else r
                        val dx=if(f==0f)0f else (1-min(1f,f/data.ratio))/2
                        val dy=if(f==0f)0f else (1-min(1f,data.ratio/f))/2
                        update(edit.copy(cut=Cut(dx,dy,1-dx,1-dy)))
                    }.padding(horizontal=10.dp,vertical=12.dp),color=white,fontSize=13.sp)
                }
                Text((edit.turns*90).toString()+"°",color=white)
            }
            if(mode.isEmpty() && selected in edit.layers.indices){
                val d=edit.layers[selected]
                if(d.sticker==null)Tool(Icons.Default.TextFields,"Edit selected text"){text(which=selected)}
                Tool(Icons.Default.Remove,"Shrink"){commit(edit.copy(layers=edit.layers.toMutableList().apply{set(selected,d.copy(scale=max(.25f,d.scale*.85f)))}))}
                Tool(Icons.Default.Add,"Enlarge"){commit(edit.copy(layers=edit.layers.toMutableList().apply{set(selected,d.copy(scale=min(6f,d.scale*1.15f)))}))}
                Tool(Icons.Default.RotateRight,"Rotate layer 15 degrees"){
                    commit(edit.copy(layers=edit.layers.toMutableList().apply{set(selected,d.copy(angle=(d.angle+15)%360f))}))
                }
                Tool(Icons.Default.Delete,"Remove layer"){commit(edit.copy(layers=edit.layers.filterIndexed{i,_->i!=selected}));selected=-1}
                Tool(Icons.Default.Check,"Done",true){selected=-1}
            }
        }
    }
}

@Composable
private fun Spectrum(modifier:Modifier,change:(Int)->Unit){
    val colors=remember{listOf(white,Color.Black)+List(13){Color.hsv(it*30f,1f,1f)}}
    Box(modifier.width(17.dp).clip(CircleShape).border(1.dp,white,CircleShape).background(Brush.verticalGradient(colors))
        .pointerInput(Unit){awaitEachGesture{
            val down=awaitFirstDown()
            fun pick(y:Float){
                val pos=(y/size.height).coerceIn(0f,.999f)*colors.lastIndex
                val i=pos.toInt()
                change(lerp(colors[i],colors[i+1],pos-i).toArgb())
            }
            down.consume();pick(down.position.y);drag(down.id){it.consume();pick(it.position.y)}
        }})
}

@Composable
private fun CropGuides(cut:Cut,change:(Cut)->Unit){
    val latest by rememberUpdatedState(cut)
    Canvas(Modifier.fillMaxSize().pointerInput(Unit){
        awaitEachGesture{
            val down=awaitFirstDown()
            val x=down.position.x/size.width;val y=down.position.y/size.height
            val start=latest
            val left=abs(x-start.left)<.11f;val right=!left && abs(x-start.right)<.11f
            val top=abs(y-start.top)<.09f;val bottom=!top && abs(y-start.bottom)<.09f
            down.consume()
            drag(down.id){e->
                e.consume()
                val a=(e.position.x/size.width).coerceIn(0f,1f)
                val b=(e.position.y/size.height).coerceIn(0f,1f)
                if(left||right||top||bottom){
                    change(Cut(if(left)min(a,start.right-.12f) else start.left,if(top)min(b,start.bottom-.12f) else start.top,
                        if(right)max(a,start.left+.12f) else start.right,if(bottom)max(b,start.top+.12f) else start.bottom))
                }else{
                    val dx=(a-x).coerceIn(-start.left,1-start.right)
                    val dy=(b-y).coerceIn(-start.top,1-start.bottom)
                    change(Cut(start.left+dx,start.top+dy,start.right+dx,start.bottom+dy))
                }
            }
        }
    }){
        val l=cut.left*size.width;val t=cut.top*size.height
        val r=cut.right*size.width;val b=cut.bottom*size.height
        val dark=Color.Black.copy(.64f)
        drawRect(dark,size=Size(size.width,t))
        drawRect(dark,Offset(0f,b),Size(size.width,size.height-b))
        drawRect(dark,Offset(0f,t),Size(l,b-t))
        drawRect(dark,Offset(r,t),Size(size.width-r,b-t))
        drawRect(white,Offset(l,t),Size(r-l,b-t),style=Stroke(1.dp.toPx()))
        for(i in 1..2){
            val x=l+(r-l)*i/3;val y=t+(b-t)*i/3
            drawLine(white.copy(.45f),Offset(x,t),Offset(x,b))
            drawLine(white.copy(.45f),Offset(l,y),Offset(r,y))
        }
        for(x in listOf(l,r))for(y in listOf(t,b)){
            drawLine(white,Offset(x,y),Offset(x+(if(x==l)1 else -1)*15.dp.toPx(),y),4.dp.toPx())
            drawLine(white,Offset(x,y),Offset(x,y+(if(y==t)1 else -1)*15.dp.toPx()),4.dp.toPx())
        }
    }
}

@Composable
private fun TrimStrip(data:Frames,edit:UploadEdit,position:Long,begin:()->Unit,move:(Long,Long,Long)->Unit){
    val current by rememberUpdatedState(edit)
    Box(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=4.dp).height(35.dp).background(glass)
        .pointerInput(data.ms){
            awaitEachGesture{
                val d=awaitFirstDown()
                d.consume()
                val start=current.start
                val stop=current.end.takeIf{it>0}?:data.ms
                val unit=data.ms.toFloat()/size.width
                val delta=min(500L,data.ms)
                val pressed=d.position.x*unit
                val handle=when{
                    abs(pressed-start)<min(unit*28.dp.toPx(),(stop-start)/2f)->0
                    abs(pressed-stop)<min(unit*28.dp.toPx(),(stop-start)/2f)->1
                    else->2
                }
                begin()
                fun change(x:Float){
                    val at=(x*unit).roundToLong().coerceIn(0L,data.ms)
                    when(handle){
                        0->{val v=at.coerceAtMost(stop-delta);move(v,stop,v)}
                        1->{val v=at.coerceAtLeast(start+delta);move(start,v,v-1)}
                        else->move(start,stop,at.coerceIn(start,stop-1))
                    }
                }
                change(d.position.x)
                drag(d.id){it.consume();change(it.position.x)}
            }
        }){
        Row(Modifier.fillMaxSize()){data.shots.forEach{Image(it.asImageBitmap(),null,Modifier.weight(1f).fillMaxHeight(),contentScale=ContentScale.Crop)}}
        Canvas(Modifier.fillMaxSize()){
            val l=edit.start*size.width/data.ms;val r=(edit.end.takeIf{it>0}?:data.ms)*size.width/data.ms
            val height=size.height
            drawRect(Color.Black.copy(.72f),size=Size(l,height))
            drawRect(Color.Black.copy(.72f),Offset(r,0f),Size(size.width-r,height))
            drawRect(white,Offset(l,0f),Size(r-l,height),style=Stroke(1.dp.toPx()))
            for(x in listOf(l,r))drawLine(white,Offset(x,0f),Offset(x,height),4.dp.toPx())
            val x=position*size.width/data.ms
            drawLine(jade,Offset(x,0f),Offset(x,height),2.dp.toPx())
        }
    }
}

internal data class StudioTransform(val sx:Float,val sy:Float,val x:Float,val y:Float)
internal fun studioTransform(width:Float,height:Float,cut:Cut,turns:Int,mirror:Boolean):StudioTransform{
    if(width<=0 || height<=0 || cut.width<=0 || cut.height<=0)return StudioTransform(1f,1f,0f,0f)
    val rawWidth=(if(turns%2==0)width else height)/cut.width
    val rawHeight=(if(turns%2==0)height else width)/cut.height
    val sign=if(mirror)-1f else 1f
    val x=(.5f-(cut.left+cut.right)/2)*rawWidth*sign
    val y=(.5f-(cut.top+cut.bottom)/2)*rawHeight
    return StudioTransform(sign*rawWidth/width,rawHeight/height,
        when(turns){1->-y;2->-x;3->y;else->x},
        when(turns){1->x;2->-y;3->-x;else->y})
}
