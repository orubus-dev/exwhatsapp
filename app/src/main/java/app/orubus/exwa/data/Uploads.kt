package app.orubus.exwa.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import app.orubus.exwa.Accounts
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

internal object Uploads {
    // The queued original and temporary encrypted stream coexist during POST.
    internal fun checkRoom(file:java.io.File,length:Long){
        val free=requireNotNull(file.parentFile).usableSpace
        require(free==0L || free>length+16L*1024*1024){"Free up space to send this file."}
    }
    fun fresh(ctx:Context,p:JSONObject):java.io.File{
        p.put("file",UUID.randomUUID().toString().replace("-",""))
        return requireNotNull(Outbox.file(ctx,p)).also{it.parentFile?.mkdirs()}
    }
    suspend fun stage(ctx:Context,u:Uri,caption:String="",once:Boolean=false,force:String="",hd:Boolean=false,encoding:(Int)->Unit={},progress:(Long)->Unit={})=withContext(Dispatchers.IO){
        require(u.scheme=="content")
        val resolver=ctx.contentResolver
        var mime=resolver.getType(u)?:"application/octet-stream"
        val kind=force.ifBlank{when{
            mime.startsWith("video/")->"video"
            mime.startsWith("image/")->"image"
            mime.startsWith("audio/")->"audio"
            else->"document"
        }}
        require(!once || kind=="image" || kind=="video")
        require(caption.length<=4096)
        val name=runCatching{resolver.query(u,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst())it.getString(0) else null}}.getOrNull()?.substringAfterLast('/')?:"Attachment"
        val p=JSONObject().put("name",name.take(128)).put("kind",kind).put("text",caption).put("once",once)
        val file=fresh(ctx,p)
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun sink()=java.security.DigestOutputStream(file.outputStream(),digest)
        try{
            if(kind=="image"){
                val cap=if(hd)3072 else 2048
                val bitmap=if(android.os.Build.VERSION.SDK_INT>=28){
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver,u)){decoder,info,_->
                        decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        val w=info.size.width;val h=info.size.height
                        val scale=minOf(1.0,cap.toDouble()/maxOf(w,h))
                        decoder.setTargetSize(maxOf(1,(w*scale).toInt()),maxOf(1,(h*scale).toInt()))
                    }
                }else{
                    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
                    resolver.openInputStream(u)!!.use{BitmapFactory.decodeStream(it,null,opts)}
                    while(maxOf(opts.outHeight,opts.outWidth)/opts.inSampleSize>cap)opts.inSampleSize*=2
                    opts.inJustDecodeBounds=false
                    requireNotNull(resolver.openInputStream(u)!!.use{BitmapFactory.decodeStream(it,null,opts)})
                }
                try{sink().use{check(bitmap.compress(Bitmap.CompressFormat.JPEG,if(hd)96 else 91,it))}}finally{bitmap.recycle()}
                mime="image/jpeg"
            }else{

                // Hash videos only after encoding and moving the MP4 index.
                val target=if(kind=="video")file.outputStream() else sink()
                target.use{out->resolver.openInputStream(u)!!.use{input->
                    val buf=ByteArray(65536)
                    var size=0L
                    while(true){
                        ensureActive()
                        val n=input.read(buf)
                        if(n<0)break
                        size+=n
                        if(size%(4L*1024*1024)<n)checkRoom(file,if(kind=="video")0L else size)
                        out.write(buf,0,n)
                        if(size%(4L*1024*1024)<n)progress(size)
                    }
                }}
                if(kind=="video"){
                    p.put("mime",mime)
                    VideoUpload.prepare(ctx,file,p,hd,progress=encoding)
                    checkRoom(file,file.length())
                    progress(file.length())
                    return@withContext p
                }
                if(kind=="audio"){
                    val retriever=MediaMetadataRetriever()
                    try{
                        retriever.setDataSource(file.absolutePath)
                        p.put("seconds",((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)+999)/1000)
                    }finally{retriever.release()}
                }
            }
            require(file.length()>0)
            checkRoom(file,file.length())
            progress(file.length())
            p.put("stagedHash",java.math.BigInteger(1,digest.digest()).toString(16).padStart(64,'0')).put("mime",mime)
        }catch(e:Throwable){file.delete();throw e}
    }
    // Editor exports already use the upload encoder. Move the private result into
    // the queue, validate playback and hash it without a second copy or encode.
    suspend fun stageMovie(ctx:Context,movie:java.io.File,caption:String,once:Boolean,hd:Boolean)=withContext(Dispatchers.IO){
        require(caption.length<=4096)
        val p=JSONObject().put("name",movie.name).put("kind","video").put("mime","video/mp4")
            .put("text",caption).put("once",once)
        val file=fresh(ctx,p)
        try{
            check(movie.renameTo(file))
            VideoUpload.prepare(ctx,file,p,hd,rendered=true)
            p
        }catch(e:Throwable){file.delete();throw e}
    }
    suspend fun queue(ctx:Context,to:String,p:JSONObject){
        try{Outbox.enqueue(ctx,"messages.media",p.put("to",to))}
        catch(e:Exception){Outbox.file(ctx,p)?.delete();throw e}
    }
}
