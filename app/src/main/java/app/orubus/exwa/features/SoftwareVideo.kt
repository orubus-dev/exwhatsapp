package app.orubus.exwa.features

import android.content.Context
import android.graphics.Bitmap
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
        val pixels=IntArray(w*h)
        val yuv=ByteArray(w*h*3/2)
        var next=0
        var written=0
        var tick=android.os.SystemClock.elapsedRealtime()
        while(true) {
            currentCoroutineContext().ensureActive()
            check(android.os.SystemClock.elapsedRealtime()-tick<10000)
            val slot=if(next<=count)c.dequeueInputBuffer(8000) else -1
            if(slot>=0) {
                if(next==count)c.queueInputBuffer(slot,0,0,length,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    val frame=requireNotNull(v.getFrameAtIndex(next))
                    try {
                        val scaled=Bitmap.createScaledBitmap(frame,w,h,true)
                        try {scaled.getPixels(pixels,0,w,0,0,w,h)}
                        finally {if(scaled!==frame)scaled.recycle()}
                    } finally {frame.recycle()}
                    toYuv(pixels,yuv,w,h)
                    val buffer=requireNotNull(c.getInputBuffer(slot))
                    buffer.clear()
                    buffer.put(yuv)
                    c.queueInputBuffer(slot,0,yuv.size,next*length/count,0)
                    withContext(Dispatchers.Main){progress((next+1)*100/count)}
                }
                next++
                tick=android.os.SystemClock.elapsedRealtime()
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
            extractor.selectTrack(audio.single())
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
    } finally {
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
