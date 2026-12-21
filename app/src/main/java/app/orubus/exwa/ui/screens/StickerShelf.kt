package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

internal fun folder(ctx:Context)=Accounts.files(ctx).resolve("stickers").apply{mkdirs()}

internal object StickerPack {
    private fun hex(bytes:ByteArray)=java.math.BigInteger(1,bytes).toString(16).padStart(64,'0')
    fun id(bytes:ByteArray)=hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun fileId(file:File):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer=ByteArray(16384)
            while(true){
                val n=stream.read(buffer)
                if(n<0)break
                digest.update(buffer,0,n)
            }
        }
        return hex(digest.digest())
    }
    @Synchronized fun index(dir:File):Map<String,File>{
        val files=linkedMapOf<String,File>()
        dir.listFiles().orEmpty().filter{it.isFile && it.extension=="webp" && it.length()>0L}
            .sortedByDescending{it.lastModified()}.forEach{file->
                val key=if(file.nameWithoutExtension.length==64)file.nameWithoutExtension
                    else runCatching{fileId(file)}.getOrNull()?:return@forEach
                files.putIfAbsent(key,file)
            }
        return files
    }
    fun removed(dir:File,hash:String)=hash.matches(Regex("[a-f0-9]{64}")) && dir.resolve("$hash.removed").isFile

    // Keep a hash only so a background history scan cannot undo a local removal.
    @Synchronized fun removeLocal(dir:File,hash:String){
        require(hash.matches(Regex("[a-f0-9]{64}")))
        val file=index(dir)[hash]?:return
        require(file.canonicalFile.parentFile==dir.canonicalFile && fileId(file)==hash)
        val marker=dir.resolve("$hash.removed")
        check(marker.createNewFile() || marker.isFile)
        if(!file.delete()){marker.delete();error("Cannot remove sticker")}
    }

    @Synchronized fun importFile(dir:File,file:File,expected:String=""):String{
        if(expected.length==64 && expected.all{it in 'a'..'f' || it in '0'..'9'} &&
            dir.resolve(expected+".webp").isFile)return expected
        val hash=fileId(file)
        require(expected.isBlank() || expected==hash)
        if(removed(dir,hash) || dir.resolve(hash+".webp").isFile || hash in index(dir))return hash
        val tmp=File.createTempFile("received-",".part",dir)
        try{
            file.inputStream().buffered().use{input->
                val header=ByteArray(12)
                java.io.DataInputStream(input).readFully(header)
                check(String(header,0,4,Charsets.US_ASCII)=="RIFF" && String(header,8,4,Charsets.US_ASCII)=="WEBP")
                tmp.outputStream().use{it.write(header);input.copyTo(it,65536)}
            }
            check(fileId(tmp)==hash)
            check(tmp.renameTo(dir.resolve(hash+".webp")))
            return hash
        }finally{tmp.delete()}
    }
    @Synchronized fun save(dir:File,image:ByteArray):Boolean {
        require(image.isNotEmpty())
        val key=id(image)
        if(key in index(dir))return false
        val temp=File.createTempFile("sticker-",".part",dir)
        try {
            temp.writeBytes(image)
            check(temp.renameTo(dir.resolve(key+".webp")))
            dir.resolve("$key.removed").delete()
            return true
        } finally {temp.delete()}
    }
}

// API 29 software decoders can return a uniform green buffer when scaling.
// Retry at a second sync point. Never decode an unbounded full-size frame.
internal fun codecPlaceholder(b:Bitmap):Boolean {
    val rgb=b.getPixel(0,0)
    return (rgb and 0xff00ff)==0 && (rgb ushr 8 and 255) in 80..170 &&
        (1..15).all{b.getPixel(it%4*b.width/4,it/4*b.height/4)==rgb}
}

internal fun MediaMetadataRetriever.previewFrame(limit:Int):Bitmap? {
    val w=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toLongOrNull()?:0
    val h=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toLongOrNull()?:0
    val original=android.os.Build.VERSION.SDK_INT<=29 && w*h in 1..2500000L
    for(at in longArrayOf(0L,500000L)){
        val b=try{
            if(original)getFrameAtTime(at,MediaMetadataRetriever.OPTION_CLOSEST)
            else getScaledFrameAtTime(at,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,limit,limit)
        }catch(_:RuntimeException){null}?:continue
        if(codecPlaceholder(b)){b.recycle();continue}
        val ratio=minOf(limit.toFloat()/b.width,limit.toFloat()/b.height,1f)
        if(ratio>=1f)return b
        return Bitmap.createScaledBitmap(b,(ratio*b.width).toInt().coerceAtLeast(1),
            (ratio*b.height).toInt().coerceAtLeast(1),true).also{if(it!==b)b.recycle()}
    }
    return null
}

// One short-lived cache per open conversation. Only normal chat previews use it.
// Editing, stickers, Status, view-once and pending uploads have separate lifetimes.
internal class ConversationPosters {
    private val memory=object:android.util.LruCache<String,Bitmap>(6*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val locks=Array(4){Any()}
    fun get(file:File):Bitmap? {
        if(!file.isFile || file.length()<=0L)return null
        val id=file.path+":"+file.lastModified()+":"+file.length()
        synchronized(locks[Math.floorMod(id.hashCode(),locks.size)]){
            memory.get(id)?.let{return it}
            return videoStill(file)?.also{memory.put(id,it)}
        }
    }
}
internal val LocalPosters=androidx.compose.runtime.staticCompositionLocalOf<ConversationPosters?>{null}

internal fun videoStill(file:File):Bitmap?{
    val reader=MediaMetadataRetriever()
    return try{reader.setDataSource(file.absolutePath);reader.previewFrame(512)}
        finally{reader.release()}
}

internal fun videoStill(data:ByteArray):Bitmap?{
    val reader=MediaMetadataRetriever()
    return try{reader.setDataSource(VoiceSource(data));reader.previewFrame(512)}
        finally{reader.release()}
}

private fun stickerSource(bytes:ByteArray):Bitmap {
    if(android.os.Build.VERSION.SDK_INT>=28){
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))){decoder,info,_->
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            val longest=maxOf(info.size.width,info.size.height)
            if(longest>1024)decoder.setTargetSize(maxOf(1,info.size.width*1024/longest),maxOf(1,info.size.height*1024/longest))
        }
    }
    val options=BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
    while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>1024)options.inSampleSize*=2
    options.inJustDecodeBounds=false
    return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,options))
}

internal fun makeSticker(bytes:ByteArray,video:Boolean,rotate:Int,mirror:Boolean):ByteArray{
    val bitmap=if(video)requireNotNull(videoStill(bytes)) else stickerSource(bytes)
    return try{encodeSticker(bitmap,rotate,mirror)}finally{bitmap.recycle()}
}

@Suppress("DEPRECATION")
internal fun encodeSticker(bitmap:Bitmap,rotate:Int=0,mirror:Boolean=false):ByteArray{
    val dest=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
    try{
        val canvas=Canvas(dest)
        canvas.translate(256f,256f)
        canvas.rotate(rotate.toFloat())
        val k=500f/maxOf(bitmap.width,bitmap.height)
        canvas.scale(if(mirror)-k else k,k)
        canvas.drawBitmap(bitmap,-bitmap.width/2f,-bitmap.height/2f,Paint(Paint.FILTER_BITMAP_FLAG))
        return ByteArrayOutputStream().use{check(dest.compress(Bitmap.CompressFormat.WEBP,84,it));it.toByteArray()}
    }finally{dest.recycle()}
}

@Composable
internal fun StickerEditor(m:Message,initial:ByteArray?=null,close:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var edit by remember(m.id){mutableStateOf(UploadEdit())}
    var immersive by remember(m.id){mutableStateOf(false)}
    var preview by remember(m.id){mutableStateOf<ByteArray?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    val data by produceState<ByteArray?>(null,m.id){value=runCatching{initial ?: if(m.kind=="video")withContext(Dispatchers.IO){
        val still=requireNotNull(videoStill(StickerMedia.mediaFile(ctx,m)))
        try{ByteArrayOutputStream().use{check(still.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}}finally{still.recycle()}
    }else StickerMedia.mediaBytes(ctx,m)}.onFailure{error=true}.getOrNull()}
    val frame by produceState<Bitmap?>(null,data){
        val bytes=data?:return@produceState
        value=withContext(Dispatchers.Default){runCatching{stickerSource(bytes)}.getOrNull()}
        if(value==null)error=true
    }
    var askStill by remember(m.id){mutableStateOf(false)}
    val animation=remember(data){AnimatedSticker.animated(data)}
    if(preview==null){
        val input=frame
        val original=data
        fun render(still:Boolean){
            if(input==null || original==null || busy)return
            val draft=edit
            busy=true
            scope.launch{
                try{
                    preview=withContext(Dispatchers.Default){
                        when{
                            animation && !still->AnimatedSticker.edit(original,draft)
                            m.kind=="sticker" && !draft.changed->original
                            else->{
                                val rendered=applyPhoto(input,draft)
                                try{encodeSticker(rendered)}finally{rendered.recycle()}
                            }
                        }
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    if(animation && !still)askStill=true
                    else ctx.notice("Couldn’t preview the sticker. Your edits are still here.")
                }finally{busy=false}
            }
        }
        Dialog(onDismissRequest={if(!busy)close()},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
            Column(Modifier.fillMaxSize().background(UiColor.Black).safeDrawingPadding().imePadding()){
                Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){
                    when{
                        error->Text("Sticker unavailable",color=UiColor.White)
                        input==null->CircularProgressIndicator(color=UiColor.White)
                        else->UploadStudio(android.net.Uri.EMPTY,false,edit,{edit=it},{immersive=it},stickerSource=input)
                    }
                    if(busy)Box(Modifier.fillMaxSize().background(UiColor.Black.copy(.65f)).clickable{},contentAlignment=Alignment.Center){
                        CircularProgressIndicator(color=UiColor.White)
                    }
                }
                if(!immersive)Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=!busy,onClick=close){Text("Cancel",color=UiColor.White)}
                    Text(when{
                        m.kind=="video"->"First frame"
                        animation->"Animated sticker"
                        m.kind=="sticker"->"Sticker"
                        else->"New sticker"
                    },Modifier.weight(1f),color=UiColor.White,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    Button(enabled=!busy && input!=null && original!=null,onClick={render(false)}){Text("Preview")}
                }
            }
            if(askStill)AlertDialog(onDismissRequest={askStill=false},
                title={Text("Create a still copy?")},
                text={Text("This animation couldn’t be edited within the device’s limits. You can save your edits on the first frame. The original animation stays unchanged.")},
                confirmButton={TextButton({askStill=false;render(true)}){Text("Preview still")}},
                dismissButton={TextButton({askStill=false}){Text("Keep editing")}})
        }
        return
    }
    val saved by key(preview) { produceState<Boolean?>(null){
        val image=preview?:return@produceState
        value=withContext(Dispatchers.IO){StickerPack.id(image) in StickerPack.index(folder(ctx))}
    } }
    val export=app.orubus.exwa.data.rememberDeviceSave("image/webp"){target->
        val image=preview
        if(target!=null && image!=null && !busy) scope.launch{
            busy=true
            try{
                withContext(Dispatchers.IO){target.write(ctx){it.write(image)}}
                ctx.notice(target.result)
            }catch(_:java.io.IOException){ctx.notice("Couldn’t save sticker. Check storage.")}
            catch(_:SecurityException){ctx.notice("Storage unavailable.")}
            catch(_:IllegalArgumentException){ctx.notice("Couldn’t save sticker.")}
            catch(_:IllegalStateException){ctx.notice("Couldn’t save sticker.")}
            finally{busy=false}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)preview=null},title={Text(if(saved==true)"In My stickers" else if(m.kind=="video")"Sticker from first frame" else "Save sticker")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally){
            StickerPreview(preview,Modifier.size(192.dp))
            if(animation)Text(if(AnimatedSticker.animated(preview))"Animated sticker" else "Still copy")
            TextButton(enabled=preview!=null && !busy,onClick={export.launch("sticker-"+System.currentTimeMillis()+".webp")}){Text("Save to device")}
        }
    },confirmButton={TextButton(enabled=preview!=null && saved==false && !busy,onClick={
        val image=preview?:return@TextButton
        busy=true
        scope.launch{
            val added=withContext(Dispatchers.IO){runCatching{StickerPack.save(folder(ctx),image)}.getOrNull()}
            ctx.notice(when(added){true->"Saved to My stickers";false->"Already saved";null->"Can’t save sticker"})
            if(added!=null)close() else busy=false
        }
    }){Text(if(saved==true)"Already saved" else "Add to pack")}},dismissButton={TextButton(enabled=!busy,onClick={preview=null}){Text("Edit")}})
}
