package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.media.MediaMetadataRetriever as Retriever
import android.os.Build
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.*
import androidx.media3.transformer.*
import app.orubus.exwa.data.Uploads
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

// Coordinates are normalized against the cropped, upright output. The preview
// and the file renderer share the same painter, including text metrics.
internal data class Cut(val left:Float=0f,val top:Float=0f,val right:Float=1f,val bottom:Float=1f){
    val width get()=right-left
    val height get()=bottom-top
}
internal enum class PhotoBrush { Ink, Pixelate, Blur }
internal data class LineInk(val points:List<Pair<Float,Float>>,val color:Int,val width:Float,
    val brush:PhotoBrush=PhotoBrush.Ink)
internal data class Decal(val text:String="",val sticker:Bitmap?=null,val x:Float=.5f,val y:Float=.5f,
    val scale:Float=1f,val angle:Float=0f,val color:Int=Color.WHITE,val font:Int=0,val align:Int=1,val backing:Int=0)
internal data class TrackPick(val uri:Uri,val title:String,val artist:String,val genre:String,val length:Long,val offset:Long=0)
internal data class UploadEdit(val cut:Cut=Cut(),val turns:Int=0,val ink:List<LineInk> = emptyList(),
    val layers:List<Decal> = emptyList(),val start:Long=0,val end:Long=0,val muted:Boolean=false,
    val track:TrackPick?=null,val photoMs:Long=15000,val mirror:Boolean=false){
    val painted get()=ink.isNotEmpty() || layers.isNotEmpty()
    val changed get()=mirror || painted || cut!=Cut() || turns!=0 || start>0 || end>0 || muted || track!=null
    fun ratio(src:Float)=(src*cut.width/cut.height).let{if(turns%2==0)it else 1f/it}
}

internal val faceNames=listOf("sans-serif","serif","cursive","sans-serif-medium","serif","sans-serif-black","monospace","sans-serif-condensed")
internal fun face(i:Int)=Typeface.create(faceNames[i],if(i>=4)Typeface.BOLD else Typeface.NORMAL)

// Sample the same upright crop for both the preview and the published photo.
// Bound working memory independently of the original camera resolution.
internal fun brushSample(input:Bitmap,edit:UploadEdit):Bitmap {
    val ratio=edit.ratio(input.width.toFloat()/input.height)
    val w=(48*ratio).roundToInt().coerceIn(1,48)
    val h=(48/ratio).roundToInt().coerceIn(1,48)
    val bitmap=Bitmap.createBitmap(w*4,h*4,Bitmap.Config.ARGB_8888)
    val c=Canvas(bitmap)
    c.translate(w*2f,h*2f)
    c.rotate(90f*edit.turns)
    val rw=if(edit.turns%2==0)w else h
    val rh=if(edit.turns%2==0)h else w
    c.scale((if(edit.mirror)-1f else 1f)*4*rw/(edit.cut.width*input.width),4f*rh/(edit.cut.height*input.height))
    c.drawBitmap(input,-input.width*(edit.cut.left+edit.cut.right)/2,
        -input.height*(edit.cut.top+edit.cut.bottom)/2,Paint(Paint.FILTER_BITMAP_FLAG))
    val mid=Bitmap.createScaledBitmap(bitmap,w*2,h*2,true)
    bitmap.recycle()
    return Bitmap.createScaledBitmap(mid,w,h,true).also{mid.recycle()}
}

internal fun paintEdits(c:Canvas,edit:UploadEdit,w:Int,h:Int,sample:Bitmap?=null){
    val unit=min(w,h).toFloat()
    val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    for(line in edit.ink){
        val points=line.points
        if(points.isEmpty())continue
        val filtered=line.brush!=PhotoBrush.Ink
        p.shader=if(filtered){
            val texture=requireNotNull(sample)
            BitmapShader(texture,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply{
                setLocalMatrix(Matrix().apply{setScale(w.toFloat()/texture.width,h.toFloat()/texture.height)})
            }
        }else null
        p.isFilterBitmap=line.brush!=PhotoBrush.Pixelate
        p.color=if(filtered)Color.WHITE else line.color
        p.style=Paint.Style.STROKE;p.strokeWidth=unit*line.width
        p.strokeCap=Paint.Cap.ROUND;p.strokeJoin=Paint.Join.ROUND
        if(points.size==1)c.drawPoint(points[0].first*w,points[0].second*h,p)
        else {
            val path=Path()
            points.forEachIndexed{i,(x,y)->if(i==0)path.moveTo(x*w,y*h) else path.lineTo(x*w,y*h)}
            c.drawPath(path,p)
        }
    }
    p.shader=null
    p.isFilterBitmap=true
    p.style=Paint.Style.FILL
    for(d in edit.layers){
        c.save()
        c.translate(w*d.x,h*d.y);c.rotate(d.angle);c.scale(d.scale,d.scale)
        val img=d.sticker
        p.color=Color.WHITE
        if(img!=null){
            val factor=.35f*unit/max(img.width,img.height)
            val dx=img.width*factor/2;val dy=img.height*factor/2
            c.drawBitmap(img,null,RectF(-dx,-dy,dx,dy),p)
        }else{
            p.typeface=face(d.font);p.textSize=unit*.063f
            val lines=d.text.lines()
            val full=lines.maxOfOrNull{p.measureText(it)}?:0f
            if(full>w*.9f)p.textSize*=w*.9f/full
            val width=lines.maxOfOrNull{p.measureText(it)}?:0f
            val step=p.fontSpacing
            val height=step*lines.size
            val pad=step*.18f
            if(d.backing!=0){
                p.color=if(d.backing==1)Color.BLACK else Color.WHITE
                c.drawRoundRect(RectF(-width/2-pad,-height/2-pad,width/2+pad,height/2+pad),pad,pad,p)
            }
            p.color=d.color
            p.textAlign=when(d.align){0->Paint.Align.LEFT;2->Paint.Align.RIGHT;else->Paint.Align.CENTER}
            lines.forEachIndexed{i,line->c.drawText(line,(d.align-1)*width/2,i*step-height/2-p.ascent(),p)}
        }
        c.restore()
    }
}

internal fun readPhoto(ctx:Context,uri:Uri,limit:Int):Bitmap{
    if(Build.VERSION.SDK_INT<28)return app.orubus.exwa.features.picture(ctx,uri,limit)
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver,uri)){d,info,_->
        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val s=info.size
        val k=min(1f,limit.toFloat()/max(s.width,s.height))
        d.setTargetSize(max(1,(s.width*k).roundToInt()),max(1,(s.height*k).roundToInt()))
    }
}

internal fun applyPhoto(input:Bitmap,edit:UploadEdit):Bitmap {
    val crop=edit.cut
    val sw=input.width;val sh=input.height
    val w=max(1,(sw*crop.width).roundToInt());val h=max(1,(sh*crop.height).roundToInt())
    val rotated=edit.turns%2==1
    val out=Bitmap.createBitmap(if(rotated)h else w,if(rotated)w else h,Bitmap.Config.ARGB_8888)
    val c=Canvas(out)
    c.save();c.translate(out.width*.5f,out.height*.5f);c.rotate(90f*edit.turns)
    if(edit.mirror)c.scale(-1f,1f)
    c.drawBitmap(input,-sw*crop.left-w*.5f,-sh*crop.top-h*.5f,Paint(Paint.FILTER_BITMAP_FLAG))
    c.restore()
    val sample=if(edit.ink.any{it.brush!=PhotoBrush.Ink})brushSample(input,edit) else null
    try{paintEdits(c,edit,out.width,out.height,sample)}finally{sample?.recycle()}
    return out
}

internal fun exportUri(ctx:Context,f:File)=androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".fileprovider",f)
internal fun tempExport(ctx:Context,ext:String):File{
    val dir=File(ctx.cacheDir,"captures").apply{mkdirs()}
    return File.createTempFile("edit-",ext,dir)
}
internal suspend fun stageEdited(ctx:Context,uri:Uri,edit:UploadEdit?,caption:String,once:Boolean=false,force:String="",hd:Boolean=false,
    progress:(Long)->Unit={}):org.json.JSONObject=withContext(Dispatchers.IO){
    if(edit==null || !edit.changed || force=="document")return@withContext Uploads.stage(ctx,uri,caption,once,force,hd,progress)
    val video=ctx.contentResolver.getType(uri)?.startsWith("video/")==true
    val dest=tempExport(ctx,if(video || edit.track!=null)".mp4" else ".png")
    try{
        if(video || edit.track!=null)renderMovie(ctx,uri,video,edit,dest,hd)
        else {
            val source=readPhoto(ctx,uri,if(hd)3072 else 2048)
            val rendered=try{applyPhoto(source,edit)}finally{source.recycle()}
            try{dest.outputStream().use{check(rendered.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{rendered.recycle()}
        }
        ensureActive()
        Uploads.stage(ctx,exportUri(ctx,dest),caption,once,force,hd,progress)
    }finally{dest.delete()}
}

@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun renderMovie(ctx:Context,uri:Uri,video:Boolean,edit:UploadEdit,dest:File,hd:Boolean)=withContext(Dispatchers.IO){
    var softFile:File?=null
    var still:File?=null
    var overlay:Bitmap?=null
    try{
        val input:MediaItem
        val aspect:Float
        val duration:Long
        if(video){
            val info=Retriever()
            try{
                info.setDataSource(ctx,uri)
                val total=requireNotNull(info.extractMetadata(Retriever.METADATA_KEY_DURATION)).toLong()
                val end=if(edit.end>0)min(total,edit.end) else total
                duration=end-edit.start
                require(duration>0)
                val w=requireNotNull(info.extractMetadata(Retriever.METADATA_KEY_VIDEO_WIDTH)).toFloat()
                val h=requireNotNull(info.extractMetadata(Retriever.METADATA_KEY_VIDEO_HEIGHT)).toFloat()
                val r=info.extractMetadata(Retriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0
                aspect=edit.ratio(if(r%180==0)w/h else h/w)
                val cut=MediaItem.ClippingConfiguration.Builder().setStartPositionMs(edit.start).setEndPositionMs(end).build()
                input=MediaItem.Builder().setUri(uri).setClippingConfiguration(cut).build()
            }finally{info.release()}
        }else{
            val src=readPhoto(ctx,uri,1920)
            val art=try{applyPhoto(src,edit)}finally{src.recycle()}
            aspect=art.width.toFloat()/art.height
            val tmp=tempExport(ctx,".png");still=tmp
            try{tmp.outputStream().use{check(art.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{art.recycle()}
            duration=edit.photoMs
            input=MediaItem.Builder().setUri(exportUri(ctx,tmp)).setMimeType("image/png").setImageDurationMs(duration).build()
        }
        require(aspect>0 && aspect.isFinite())
        val software=Build.VERSION.SDK_INT==29 && EncoderSelector.DEFAULT.selectEncoderInfos(MimeTypes.VIDEO_H264)
            .firstOrNull()?.name=="c2.android.avc.encoder"
        val side=if(software)864 else if(hd)1920 else 1280
        fun even(x:Float)=if(software)((x/16).roundToInt()*16).coerceIn(64,side) else ((x/2).roundToInt()*2).coerceIn(64,side)
        val w=even(side*min(1f,aspect));val h=even(side*min(1f,1/aspect))
        val effects=mutableListOf<androidx.media3.common.Effect>()
        if(video && edit.cut!=Cut())with(edit.cut){effects.add(Crop(2*left-1,2*right-1,1-2*bottom,1-2*top))}
        if(video && edit.mirror)effects.add(ScaleAndRotateTransformation.Builder().setScale(-1f,1f).build())
        if(video && edit.turns!=0)effects.add(ScaleAndRotateTransformation.Builder().setRotationDegrees(-90f*edit.turns).build())
        effects.add(Presentation.createForWidthAndHeight(w,h,Presentation.LAYOUT_SCALE_TO_FIT))
        if(video && edit.painted){
            val bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            overlay=bmp;paintEdits(Canvas(bmp),edit,w,h)
            effects.add(OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(bmp))))
        }
        val clip=if(software){
            val out=if(edit.track==null)dest else tempExport(ctx,".mp4").also{softFile=it}
            withTimeout(900000){
                if(video)app.orubus.exwa.features.softwareVideo(ctx,uri,out,w,h,1800000,edit.start,edit.end,edit.muted,edit.turns,
                    with(edit.cut){RectF(left,top,right,bottom)},overlay){}
                else{
                    val bitmap=requireNotNull(BitmapFactory.decodeFile(requireNotNull(still).path))
                    try{app.orubus.exwa.features.stillMovie(bitmap,out,w,h,duration)}finally{bitmap.recycle()}
                }
            }
            if(edit.track==null)return@withContext
            EditedMediaItem.Builder(MediaItem.fromUri(exportUri(ctx,out))).build()
        }else EditedMediaItem.Builder(input).setRemoveAudio(edit.muted || !video)
            .setEffects(Effects(emptyList(),effects)).apply{if(!video)setFrameRate(30)}.build()
        val sequences=mutableListOf(EditedMediaItemSequence.Builder(clip).build())
        edit.track?.let{song->
            val cut=MediaItem.ClippingConfiguration.Builder().setStartPositionMs(song.offset)
                .setEndPositionMs(min(song.length,song.offset+duration)).build()
            val audio=EditedMediaItem.Builder(MediaItem.Builder().setUri(song.uri).setClippingConfiguration(cut).build())
                .setRemoveVideo(true).build()
            sequences+=EditedMediaItemSequence.Builder(audio).setIsLooping(true).build()
        }
        val composition=Composition.Builder(sequences).apply{if(software)setTransmuxVideo(true)}.build()
        withContext(Dispatchers.Main){
            val result=CompletableDeferred<Unit>()
            val engine=Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object:Transformer.Listener{
                    override fun onCompleted(composition:Composition,exportResult:ExportResult){
                        if(exportResult.videoFrameCount>0)result.complete(Unit) else result.completeExceptionally(IllegalStateException("No video frames"))
                    }
                    override fun onError(composition:Composition,exportResult:ExportResult,exportException:ExportException){
                        result.completeExceptionally(exportException)
                    }
                }).build()
            try{
                engine.start(composition,dest.path)
                withTimeout(900000){result.await()}
            }finally{if(!result.isCompleted)engine.cancel()}
        }
        check(dest.length()>0)
    }finally{overlay?.recycle();still?.delete();softFile?.delete()}
}


internal fun clipClock(ms:Long)=(ms/60000).toString()+":"+(ms/1000%60).toString().padStart(2,'0')
