package app.orubus.exwa.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import app.orubus.exwa.features.UploadEncoding
import app.orubus.exwa.features.convertVideo
import app.orubus.exwa.features.usesSoftwareVideo
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest

internal object VideoUpload {
    private data class Tracks(val compatible:Boolean,val sound:Boolean,val duration:Long,val width:Int,val height:Int)
    private fun inspect(file:File):Tracks{
        val extractor=MediaExtractor()
        val meta=MediaMetadataRetriever()
        try{
            extractor.setDataSource(file.path)
            val formats=(0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video=formats.first{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
            val audio=formats.filter{it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
            val transfer=if(video.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) video.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else null
            val hdr=transfer==MediaFormat.COLOR_TRANSFER_HLG || transfer==MediaFormat.COLOR_TRANSFER_ST2084
            val compatible=!hdr && video.getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_VIDEO_AVC &&
                audio.all{it.getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_AUDIO_AAC} &&
                maxOf(video.getInteger(MediaFormat.KEY_WIDTH),video.getInteger(MediaFormat.KEY_HEIGHT))<=1920 &&
                (!video.containsKey(MediaFormat.KEY_PROFILE) || video.getInteger(MediaFormat.KEY_PROFILE) in setOf(1,2,4,8,65536,524288))
            meta.setDataSource(file.path)
            val duration=requireNotNull(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
            require(duration>0)
            val width=video.getInteger(MediaFormat.KEY_WIDTH)
            val height=video.getInteger(MediaFormat.KEY_HEIGHT)
            val rotated=(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0)%180!=0
            return Tracks(compatible,audio.isNotEmpty(),duration,if(rotated)height else width,if(rotated)width else height)
        }finally{extractor.release();meta.release()}
    }

    internal fun needsConversion(compatible:Boolean,bytes:Long)=!compatible || bytes>=8L*1024*1024

    // Only operates on the app's private staging copy. Documents remain byte-exact.
    suspend fun prepare(ctx:Context,file:File,p:JSONObject,hd:Boolean,rendered:Boolean=false,
                        progress:(Int)->Unit={})=withContext(Dispatchers.IO){
        val input=inspect(file)
        if(!rendered && convertIfUseful(ctx,file,p,input,hd,progress))p.put("converted",true)
        else describe(file,p,input,input)
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{stream->
            val chunk=ByteArray(131072)
            while(true){
                ensureActive()
                val count=stream.read(chunk)
                if(count<0)break
                sha.update(chunk,0,count)
            }
        }
        p.put("stagedHash",java.math.BigInteger(1,sha.digest()).toString(16).padStart(64,'0'))
    }

    private suspend fun convertIfUseful(ctx:Context,file:File,p:JSONObject,input:Tracks,hd:Boolean,
                                        progress:(Int)->Unit):Boolean{
        val playable=input.compatible && p.optString("mime")=="video/mp4"
        if(!needsConversion(playable,file.length()))return false
        val settings=UploadEncoding.forUpload(input.width,input.height,hd,usesSoftwareVideo())
        if(playable){
            // Discount large free/skip boxes before estimating the source bitrate.
            // Avoid copying an entire camera video to strip an eight-byte free box.
            fastStart(file,compactOnly=true,minPadding=1024*1024L)
            if(!needsConversion(true,file.length()) ||
                !settings.worthEncoding(file.length(),input.duration,input.sound))return false
        }
        val source=File.createTempFile("encode-",".mp4",ctx.cacheDir)
        try{
            check(file.renameTo(source))
            try{
                convertVideo(ctx,Uri.fromFile(source),file,hd,settings,progress)
                if(!playable || settings.keepResult(source.length(),file.length())){
                    describe(file,p,input,inspect(file))
                    return true
                }
            }catch(failure:Exception){
                currentCoroutineContext().ensureActive()
                // An optional compression failure must not block an otherwise playable send.
                if(!playable)throw failure
            }
            check(source.renameTo(file))
            return false
        }finally{source.delete()}
    }

    private suspend fun describe(file:File,p:JSONObject,input:Tracks,output:Tracks){
        require(output.compatible) {
            "Choose another video or send as a document. The encoder couldn’t produce a compatible H.264 video."
        }
        require(!input.sound || output.sound) {
            "Choose another video or send as a document. Optimization lost the audio track."
        }
        require(kotlin.math.abs(input.duration-output.duration)<=maxOf(1000L,input.duration/100)) {
            "Choose another video or send as a document. Optimization changed the length of the clip."
        }
        Uploads.checkRoom(file,file.length())
        fastStart(file)
        val meta=MediaMetadataRetriever()
        try{
            meta.setDataSource(file.path)
            val w=meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h=meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            require(w in 1..65535 && h in 1..65535)
            val rotated=(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0)%180!=0
            p.put("width",if(rotated)h else w).put("height",if(rotated)w else h)
                .put("mime","video/mp4").put("seconds",(output.duration+999)/1000)
            val scale=minOf(1.0,220.0/maxOf(w,h))
            val dw=(w*scale).toInt().coerceAtLeast(1)
            val dh=(h*scale).toInt().coerceAtLeast(1)
            val frame=requireNotNull(if(android.os.Build.VERSION.SDK_INT>=27)
                meta.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,dw,dh)
                else meta.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let{full->
                    val scaled=Bitmap.createScaledBitmap(full,dw,dh,true)
                    if(scaled!==full)full.recycle()
                    scaled
                }){
                "Choose a playable video or send the original as a document."
            }
            try{
                if(!p.optBoolean("once")){
                    val jpeg=ByteArrayOutputStream()
                    if(frame.compress(Bitmap.CompressFormat.JPEG,72,jpeg) && jpeg.size() in 4..32768)
                        p.put("thumbnail",Base64.encodeToString(jpeg.toByteArray(),Base64.NO_WRAP))
                }
            }finally{frame.recycle()}
        }finally{meta.release()}
    }

    // Progressive MP4. Move a trailing moov in front of mdat without touching
    // samples. Only stco/co64 offsets in known, non-fragmented tracks are moved.
    internal suspend fun fastStart(file:File,compactOnly:Boolean=false,minPadding:Long=0):Boolean{
        RandomAccessFile(file,"r").use{src->
            var media=-1L
            var mediaEnd=-1L
            var mediaBegin=-1L
            val padding=mutableListOf<Pair<Long,Long>>()
            var moov=-1L
            var size=0L
            val length=src.length()
            var count=0
            while(src.filePointer<length){
                val start=src.filePointer
                require(++count<=100000 && length-start>=8)
                var bytes=src.readInt().toLong() and 0xffffffffL
                val tag=src.readInt()
                if(bytes==1L)bytes=src.readLong()
                if(bytes==0L)bytes=length-start
                require(bytes>=src.filePointer-start && bytes<=length-start)
                when(tag){
                    0x6d6f6f66,0x73696478->return false // fragmented file
                    0x66726565,0x736b6970->padding.add(start to bytes) // ISO free / skip
                    0x6d646174->{
                        if(media>=0)return false
                        media=start
                        mediaBegin=src.filePointer
                        mediaEnd=start+bytes
                    }
                    0x6d6f6f76->{if(moov>=0)return false;moov=start;size=bytes}
                }
                src.seek(start+bytes)
            }
            if(media<=0 || moov<0 || size !in 16L..16_777_216L)return false
            if(padding.isEmpty() && (compactOnly || moov<media))return false
            val delta=(if(moov>media)size else 0L)-padding.filter{it.first<media}.sumOf{it.second}
            val compacted=length-padding.sumOf{it.second}
            if(compactOnly && (length-compacted<minPadding || file.usableSpace in 1..(compacted+16L*1024*1024)))return false
            val bytes=ByteArray(size.toInt())
            src.seek(moov);src.readFully(bytes)
            val data=ByteBuffer.wrap(bytes)
            if(data.getInt(0)!=bytes.size)return false
            var moved=0
            fun adjust(begin:Int,end:Int,depth:Int):Boolean{
                var pos=begin
                while(pos<end){
                    if(end-pos<8 || depth>5)return false
                    val n=data.getInt(pos)
                    if(n !in 8..end-pos)return false
                    val tag=data.getInt(pos+4)
                    when(tag){
                        0x7472616b,0x6d646961,0x6d696e66,0x7374626c->if(!adjust(pos+8,pos+n,depth+1))return false
                        0x6d766578,0x636d6f76,0x7361696f->return false
                        0x7374636f,0x636f3634->{
                            if(n<16)return false
                            val width=if(tag==0x7374636f)4 else 8
                            val entries=data.getInt(pos+12)
                            if(entries !in 0..(n-16)/width)return false
                            repeat(entries){index->
                                val at=pos+16+index*width
                                val old=if(width==4)data.getInt(at).toLong() and 0xffffffffL else data.getLong(at)
                                if(old !in mediaBegin until mediaEnd)return false
                                if(width==4){
                                    if(old+delta>0xffffffffL)return false
                                    data.putInt(at,(old+delta).toInt())
                                }else data.putLong(at,old+delta)
                                moved++
                            }
                        }
                    }
                    pos+=n
                }
                return true
            }
            if(!adjust(8,bytes.size,0) || moved==0)return false
            val tmp=File.createTempFile(".index-",".mp4",file.parentFile)
            try{
                tmp.outputStream().use{out->
                    val buffer=ByteArray(131072)
                    suspend fun copy(start:Long,limit:Long){
                        src.seek(start)
                        var rest=limit-start
                        while(rest>0){
                            currentCoroutineContext().ensureActive()
                            val n=minOf(rest,buffer.size.toLong()).toInt()
                            src.readFully(buffer,0,n);out.write(buffer,0,n);rest-=n
                        }
                    }
                    var cursor=0L
                    for((start,skip) in (padding+listOf(moov to size,media to 0L)).sortedBy{it.first}){
                        copy(cursor,start)
                        if(start==minOf(moov,media))out.write(bytes)
                        cursor=start+skip
                    }
                    copy(cursor,length)
                }
                check(tmp.length()==compacted && tmp.renameTo(file))
            }finally{tmp.delete()}
            return true
        }
    }
}
