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
                                   progress:(Int)->Unit)=withContext(Dispatchers.IO) {
    check(Build.VERSION.SDK_INT>=28)
    val v=MediaMetadataRetriever()
    var decoder:MediaCodec?=null
    val extractor=MediaExtractor()
    var codec:MediaCodec?=null
    var muxer:MediaMuxer?=null
    try {
        v.setDataSource(ctx,uri)
        extractor.setDataSource(ctx,uri,null)
        val tracks=(0 until extractor.trackCount).map(extractor::getTrackFormat)
        val video=tracks.single{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
        if(video.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
            require(video.getInteger(MediaFormat.KEY_COLOR_TRANSFER) !in listOf(MediaFormat.COLOR_TRANSFER_ST2084,MediaFormat.COLOR_TRANSFER_HLG))
        }
        val audio=tracks.indices.filter {tracks[it].getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
        require(audio.size<=1 && audio.all {tracks[it].getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_AUDIO_AAC})
        val count=requireNotNull(v.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)).toInt()
        val length=requireNotNull(v.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()*1000
        require(length in 1..90_000_000L && count in 1..2800)
        val inputSize=video.getInteger(MediaFormat.KEY_WIDTH).toLong()*video.getInteger(MediaFormat.KEY_HEIGHT)
        require(inputSize in 1..8_400_000L)
        val fmt=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
            setInteger(MediaFormat.KEY_BIT_RATE,bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,((count*1000000L+length/2)/length).toInt().coerceIn(1,60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        val name=requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(fmt))
        val c=MediaCodec.createByCodecName(name)
        codec=c
        c.configure(fmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        val mux=MediaMuxer(dest.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer=mux
        val audioTrack=audio.firstOrNull()?.let {mux.addTrack(tracks[it])}
        var track=-1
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
        var supplied=false
        var decodedEnd=false
        var queuedEnd=false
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
                        if(decoded.size>0){
                            requireNotNull(dec.getOutputImage(output)).use {image->
                                planarFrame(image,yuv,w,h,rotation)
                            }
                            pending=decoded.presentationTimeUs.coerceAtLeast(0L)
                        }
                        decodedEnd=decoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }finally{dec.releaseOutputBuffer(output,false)}
                }
            }
            if(!queuedEnd && (pending!=null || decodedEnd)) {
                val slot=c.dequeueInputBuffer(4000)
                if(slot>=0){
                    val pts=pending
                    if(pts==null){
                        c.queueInputBuffer(slot,0,0,length,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        queuedEnd=true
                    }else{
                        val buffer=requireNotNull(c.getInputBuffer(slot))
                        buffer.clear()
                        buffer.put(yuv)
                        c.queueInputBuffer(slot,0,yuv.size,pts,0)
                        pending=null
                        withContext(Dispatchers.Main){progress((pts*100/length).toInt().coerceIn(0,99))}
                    }
                    tick=android.os.SystemClock.elapsedRealtime()
                }
            }
            val i=c.dequeueOutputBuffer(info,8000)
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                track=mux.addTrack(c.outputFormat)
                mux.start()
            } else if(i>=0){
                tick=android.os.SystemClock.elapsedRealtime()
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                    mux.writeSampleData(track,requireNotNull(c.getOutputBuffer(i)),info)
                    written++
                }
                c.releaseOutputBuffer(i,false)
                if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
            }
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
                info.set(0,n,extractor.sampleTime,MediaCodec.BUFFER_FLAG_KEY_FRAME)
                mux.writeSampleData(audioTrack,buf,info)
                extractor.advance()
            }
        }
        mux.stop()
        withContext(Dispatchers.Main){progress(100)}
    } finally {
        runCatching {decoder?.release()}
        runCatching {codec?.release()}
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
private fun planarFrame(image:Image,out:ByteArray,w:Int,h:Int,rotation:Int){
    require(image.format==android.graphics.ImageFormat.YUV_420_888)
    val crop=image.cropRect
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
        for(y in 0 until rows) for(x in 0 until cols){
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
