package app.orubus.exwa.features

import android.content.Context
import android.media.*
import android.net.Uri
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.*

/** Older Android software encoders can reject Surface input. Short SDR clips only.
 * Feed planar YUV frames instead. Keep AAC timestamps and refuse incompatible audio. */
internal suspend fun softwareVideo(ctx:Context,uri:Uri,dest:File,w:Int,h:Int,bitrate:Int,
                                   trimStart:Long=0,trimEnd:Long=0,mute:Boolean=false,turns:Int=0,
                                   cut:android.graphics.RectF=android.graphics.RectF(0f,0f,1f,1f),
                                   overlay:android.graphics.Bitmap?=null,mirror:Boolean=false,progress:(Int)->Unit)=withContext(Dispatchers.IO) {
    check(Build.VERSION.SDK_INT>=28)
    val v=MediaMetadataRetriever()
    var decoder:MediaCodec?=null
    val extractor=MediaExtractor()
    var muxer:MediaMuxer?=null
    try {
        v.setDataSource(ctx,uri)
        extractor.setDataSource(ctx,uri,null)
        val tracks=(0 until extractor.trackCount).map(extractor::getTrackFormat)
        val video=tracks.single{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
        if(video.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
            require(video.getInteger(MediaFormat.KEY_COLOR_TRANSFER) !in listOf(MediaFormat.COLOR_TRANSFER_ST2084,MediaFormat.COLOR_TRANSFER_HLG))
        }
        val audio=if(mute)emptyList() else tracks.indices.filter {tracks[it].getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
        require(audio.size<=1 && audio.all {tracks[it].getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_AUDIO_AAC})
        val count=requireNotNull(v.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)).toInt()
        val length=requireNotNull(v.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()*1000
        require(length in 1..90_000_000L && count in 1..2800)
        val inputSize=video.getInteger(MediaFormat.KEY_WIDTH).toLong()*video.getInteger(MediaFormat.KEY_HEIGHT)
        require(inputSize in 1..8_400_000L)
        val fmt=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE,bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,((count*1000000L+length/2)/length).toInt().coerceIn(1,60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        val encoder=PlanarMovie(w,h,fmt)
        val mux=MediaMuxer(dest.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer=mux
        val begin=trimStart*1000
        val stop=if(trimEnd==0L)length else minOf(trimEnd*1000,length)
        require(begin in 0 until stop)
        val audioTrack=audio.firstOrNull()?.let {mux.addTrack(tracks[it])}
        val info=MediaCodec.BufferInfo()
        // Decode sequentially. Repeated random seeks can time out in Android 10's
        // software retriever, even on an intact short file with just one keyframe.
        val videoTrack=tracks.indexOf(video)
        extractor.selectTrack(videoTrack)
        val rotation=if(video.containsKey(MediaFormat.KEY_ROTATION)) video.getInteger(MediaFormat.KEY_ROTATION) else 0
        video.setInteger(MediaFormat.KEY_ROTATION,0)
        video.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val dec=MediaCodec.createDecoderByType(requireNotNull(video.getString(MediaFormat.KEY_MIME)))
        decoder=dec
        dec.configure(video,null,null,0)
        dec.start()
        val decoded=MediaCodec.BufferInfo()
        val yuv=ByteArray(w*h*3/2)
        val alpha=overlay?.let{b->IntArray(w*h).also{b.getPixels(it,0,w,0,0,w,h)}}
        val paint=alpha?.let{pixels->ByteArray(yuv.size).also{toYuv(pixels,it,w,h)}}
        val bounds=when((rotation%360+360)%360){
            90->android.graphics.RectF(cut.top,1f-cut.right,cut.bottom,1f-cut.left)
            180->android.graphics.RectF(1f-cut.right,1f-cut.bottom,1f-cut.left,1f-cut.top)
            270->android.graphics.RectF(1f-cut.bottom,cut.left,1f-cut.top,cut.right)
            else->cut
        }
        var supplied=false
        var decodedEnd=false
        var pending:Long?=null
        var written=0
        var tick=android.os.SystemClock.elapsedRealtime()
        while(true) {
            currentCoroutineContext().ensureActive()
            check(android.os.SystemClock.elapsedRealtime()-tick<15000){"Video codec stalled"}
            if(!supplied && pending==null) {
                val input=dec.dequeueInputBuffer(2000)
                if(input>=0){
                    val buffer=requireNotNull(dec.getInputBuffer(input))
                    buffer.clear()
                    val size=extractor.readSampleData(buffer,0)
                    if(size<0){
                        dec.queueInputBuffer(input,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        supplied=true
                    } else {
                        dec.queueInputBuffer(input,0,size,extractor.sampleTime,0)
                        extractor.advance()
                    }
                }
            }
            if(pending==null && !decodedEnd){
                val output=dec.dequeueOutputBuffer(decoded,4000)
                if(output>=0){
                    try{
                        if(decoded.size>0 && decoded.presentationTimeUs.coerceAtLeast(0L) in begin until stop){
                            requireNotNull(dec.getOutputImage(output)).use {image->
                                planarFrame(image,yuv,w,h,rotation+turns*90,bounds,mirror && turns%2==0,mirror && turns%2!=0)
                                if(alpha!=null && paint!=null){
                                    val pixels=w*h
                                    for(j in yuv.indices){
                                        val k=if(j<pixels)j else ((j-pixels)%(pixels/4)).let{(it/(w/2))*2*w+(it%(w/2))*2}
                                        val a=alpha[k] ushr 24
                                        if(a>0)yuv[j]=(((paint[j].toInt() and 255)*a+(yuv[j].toInt() and 255)*(255-a))/255).toByte()
                                    }
                                }
                            }
                            pending=(decoded.presentationTimeUs-begin).coerceAtLeast(0L)
                        }
                        decodedEnd=decoded.presentationTimeUs>=stop || decoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }finally{dec.releaseOutputBuffer(output,false)}
                }
            }
            val pts=pending
            if(pts!=null){
                encoder.frame(mux,yuv,pts)
                pending=null
                written++
                tick=android.os.SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main){progress((pts*100/(stop-begin)).toInt().coerceIn(0,99))}
            }
            if(decodedEnd)break
        }
        check(written>0)
        if(audioTrack!=null){
            extractor.unselectTrack(videoTrack)
            extractor.selectTrack(audio.single())
            extractor.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf=ByteBuffer.allocateDirect(1024*1024)
            while(true) {
                currentCoroutineContext().ensureActive()
                buf.clear()
                val n=extractor.readSampleData(buf,0)
                if(n<0)break
                if(extractor.sampleTime>=stop)break
                if(extractor.sampleTime<begin){extractor.advance();continue}
                info.set(0,n,extractor.sampleTime-begin,MediaCodec.BUFFER_FLAG_KEY_FRAME)
                mux.writeSampleData(audioTrack,buf,info)
                extractor.advance()
            }
        }
        mux.stop()
        withContext(Dispatchers.Main){progress(100)}
    } finally {
        runCatching {decoder?.release()}
        runCatching {muxer?.release()}
        v.release()
        extractor.release()
    }
}

internal fun toYuv(rgb:IntArray,out:ByteArray,w:Int,h:Int) {
    var u=w*h
    var v=u+u/4
    var k=0
    for(y in 0 until h) for(x in 0 until w){
        val p=rgb[k]
        val r=p ushr 16 and 255
        val g=p ushr 8 and 255
        val b=p and 255
        out[k++]=(((66*r+129*g+25*b+128) shr 8)+16).toByte()
        if((x or y) and 1==0) {
            out[u++]=(((-38*r-74*g+112*b+128) shr 8)+128).toByte()
            out[v++]=(((112*r-94*g-18*b+128) shr 8)+128).toByte()
        }
    }
}

// YUV_420_888 exposes planar and interleaved chroma through separate strides.
private fun planarFrame(image:Image,out:ByteArray,w:Int,h:Int,rotation:Int,bounds:android.graphics.RectF,flipX:Boolean,flipY:Boolean){
    require(image.format==android.graphics.ImageFormat.YUV_420_888)
    val base=image.cropRect
    val crop=android.graphics.Rect(base.left+(base.width()*bounds.left).toInt(),base.top+(base.height()*bounds.top).toInt(),
        base.left+(base.width()*bounds.right).toInt(),base.top+(base.height()*bounds.bottom).toInt())
    require(crop.width()>=2 && crop.height()>=2)
    val angle=(rotation%360+360)%360
    var dst=0
    for((index,plane) in image.planes.withIndex()){
        val div=if(index==0)1 else 2
        val cols=w/div
        val rows=h/div
        val sw=crop.width()/div
        val sh=crop.height()/div
        val bytes=plane.buffer
        val step=plane.pixelStride
        val row=plane.rowStride
        val origin=bytes.position()+crop.top/div*row+crop.left/div*step
        // Mirror in upright crop space, before the editor quarter-turns and overlay.
        // A 90/270 degree turn maps the horizontal flip to the output Y axis.
        for(rowIndex in 0 until rows) for(colIndex in 0 until cols){
            val x=if(flipX)cols-1-colIndex else colIndex
            val y=if(flipY)rows-1-rowIndex else rowIndex
            val sx=when(angle){
                90->y*sw/rows
                180->sw-1-x*sw/cols
                270->sw-1-y*sw/rows
                else->x*sw/cols
            }
            val sy=when(angle){
                90->sh-1-x*sh/cols
                180->sh-1-y*sh/rows
                270->x*sh/cols
                else->y*sh/rows
            }
            out[dst++]=bytes.get(origin+sy*row+sx*step)
        }
    }
    check(dst==out.size)
}

// Used only in the Android 10 software-only path. Its platform C2 encoder
// can accept valid YUV buffers yet produce an entirely green recording.
internal class PlanarMovie(w:Int,h:Int,private val format:MediaFormat){
    private val encoder=org.jcodec.codecs.h264.H264Encoder.createH264Encoder()
    private val image=org.jcodec.common.model.Picture.create(w,h,org.jcodec.common.model.ColorSpace.YUV420J)
    private val output=ByteBuffer.allocate(w*h*3+65536)
    private var track=-1
    private fun unit(nal:ByteBuffer):ByteBuffer=ByteBuffer.allocate(4+nal.remaining()).apply{
        putInt(1);put(nal.duplicate());flip()
    }
    fun frame(mux:MediaMuxer,source:ByteArray,pts:Long){
        var i=0
        for(plane in image.data)for(j in plane.indices)plane[j]=(source[i++].toInt()-128).toByte()
        output.clear()
        val encoded=encoder.encodeFrame(image,output)
        val parts=org.jcodec.codecs.h264.H264Utils.splitFrame(encoded.data)
        fun type(b:ByteBuffer)=b.get(b.position()).toInt() and 31
        if(track<0){
            format.setByteBuffer("csd-0",unit(parts.first{type(it)==7}))
            format.setByteBuffer("csd-1",unit(parts.first{type(it)==8}))
            track=mux.addTrack(format)
            mux.start()
        }
        val body=parts.filter{type(it)!=7 && type(it)!=8}
        val packet=ByteBuffer.allocateDirect(body.sumOf{it.remaining()+4})
        for(b in body){packet.putInt(1);packet.put(b.duplicate())}
        packet.flip()
        val info=MediaCodec.BufferInfo().apply{set(0,packet.remaining(),pts,if(encoded.isKeyFrame)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)}
        mux.writeSampleData(track,packet,info)
    }
}
