package app.orubus.exwa.features

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.*
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.orubus.exwa.ui.screens.notice
import app.orubus.exwa.ui.screens.writeWave
import kotlinx.coroutines.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

private data class Frame(val data:ByteArray,val ts:Long,val flags:Int)
private data class Track(val format:MediaFormat,val frames:List<Frame>)

// Encode bounded tracks separately, then interleave by presentation timestamp.
private suspend fun track(format:MediaFormat,feed:(ByteBuffer)->Long?):Track {
    val name=requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format))
    val encoder=MediaCodec.createByCodecName(name)
    try {
        encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val info=MediaCodec.BufferInfo()
        var end=false
        var result:MediaFormat?=null
        val frames=mutableListOf<Frame>()
        var size=0
        var last=0L
        while(true) {
            currentCoroutineContext().ensureActive()
            val index=if(end)-1 else encoder.dequeueInputBuffer(10000)
            if(index>=0) {
                val buf=requireNotNull(encoder.getInputBuffer(index))
                buf.clear()
                val pts=feed(buf)
                end=pts==null
                if(pts!=null)last=pts
                encoder.queueInputBuffer(index,0,buf.position(),pts?:last+1,if(end)MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            }
            val slot=encoder.dequeueOutputBuffer(info,10000)
            if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)result=encoder.outputFormat
            else if(slot>=0) {
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                    size+=info.size
                    require(size in 1..8_388_608)
                    val data=ByteArray(info.size)
                    val buf=requireNotNull(encoder.getOutputBuffer(slot))
                    buf.position(info.offset)
                    buf.get(data)
                    frames.add(Frame(data,info.presentationTimeUs,info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME))
                }
                encoder.releaseOutputBuffer(slot,false)
                if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
            }
        }
        require(frames.isNotEmpty())
        return Track(requireNotNull(result),frames)
    } finally {encoder.release()}
}

internal suspend fun makeSoundClip(image:Bitmap,wave:File,output:File)=withTimeout(45_000L) {
    val side=512
    val rgb=IntArray(side*side)
    val square=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888)
    try {
        val size=minOf(image.width,image.height)
        val x=(image.width-size)/2
        val y=(image.height-size)/2
        Canvas(square).drawBitmap(image,Rect(x,y,x+size,y+size),Rect(0,0,side,side),Paint(Paint.FILTER_BITMAP_FLAG))
        square.getPixels(rgb,0,side,0,0,side,side)
    } finally {square.recycle()}
    val yuv=ByteArray(side*side*3/2)
    toYuv(rgb,yuv,side,side)
    var duration=0L
    val audio=RandomAccessFile(wave,"r").use {file->
        file.seek(22)
        val channels=java.lang.Short.reverseBytes(file.readShort()).toInt()
        val rate=Integer.reverseBytes(file.readInt())
        require(channels in 1..2 && rate in 8000..48000)
        file.seek(44)
        val second=rate*2*channels
        val total=(file.length()-44).coerceAtMost(second*8L)
        duration=total*1000000/second
        require(duration>=250000)
        var copied=0L
        val chunk=ByteArray(4096)
        val fmt=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,rate,channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE,96000)
        }
        track(fmt) {buf->
            if(copied>=total)null else {
                val n=minOf(buf.remaining(),chunk.size,(total-copied).toInt())
                file.readFully(chunk,0,n)
                buf.put(chunk,0,n)
                val ts=copied*1000000/second
                copied+=n
                ts
            }
        }
    }
    val vf=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,side,side).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
        setInteger(MediaFormat.KEY_BIT_RATE,600000)
        setInteger(MediaFormat.KEY_FRAME_RATE,12)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
    }
    var i=0
    val video=track(vf){buf->
        val ts=i++*1000000L/12
        if(ts>=duration)null else {buf.put(yuv);ts}
    }
    val mux=MediaMuxer(output.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
        val tracks=listOf(video,audio).flatMap {t->
            val index=mux.addTrack(t.format)
            t.frames.map {frame->index to frame}
        }.sortedBy {it.second.ts}
        mux.start()
        for((index,frame) in tracks){
            val info=MediaCodec.BufferInfo().apply {set(0,frame.data.size,frame.ts.coerceAtLeast(0),frame.flags)}
            mux.writeSampleData(index,ByteBuffer.wrap(frame.data),info)
        }
        mux.stop()
    } finally {mux.release()}
}

@Composable
internal fun SoundClip(image:Uri) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var song by remember(image){mutableStateOf<Uri?>(null)}
    var working by remember {mutableStateOf(false)}
    val audio=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){song=it}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")){uri->
        val src=song
        if(uri!=null && src!=null && !working)scope.launch {
            working=true
            try {
                withContext(Dispatchers.IO){
                    val raw=requireNotNull(ctx.contentResolver.openInputStream(src)).use {input->
                        val out=java.io.ByteArrayOutputStream()
                        val b=ByteArray(16384)
                        while(true){
                            ensureActive()
                            val n=input.read(b)
                            if(n<0)break
                            require(out.size()+n<=12*1024*1024)
                            out.write(b,0,n)
                        }
                        out.toByteArray()
                    }
                    val wave=File.createTempFile("sound-",".wav",ctx.cacheDir)
                    val temp=File.createTempFile("clip-",".mp4",ctx.cacheDir)
                    try {
                        writeWave(raw,wave)
                        val bitmap=picture(ctx,image,1024)
                        try {makeSoundClip(bitmap,wave,temp)} finally {bitmap.recycle()}
                        temp.inputStream().use {input->requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {input.copyTo(it)}}
                    } finally {wave.delete();temp.delete()}
                }
                ctx.notice("Sound clip saved")
            } catch(_:TimeoutCancellationException){ctx.notice("The encoder timed out.")}
            catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Try a shorter audio file or a different format.")}
            finally {working=false}
        }
    }
    Section("Sound clip")
    Text("Create a square MP4 with this photo and up to eight seconds of audio. WhatsApp plays it as a video.")
    TextButton(enabled=!working,onClick={audio.launch(arrayOf("audio/*"))}){Text(if(song==null)"Choose audio" else "Change audio")}
    if(song!=null)Button(enabled=!working,onClick={save.launch("exwa-sound.mp4")}){Text(if(working)"Creating…" else "Save sound clip")}
}

internal suspend fun stillMovie(bitmap:Bitmap,file:File,w:Int,h:Int,ms:Long){
    val scaled=Bitmap.createScaledBitmap(bitmap,w,h,true)
    val pixels=IntArray(w*h)
    scaled.getPixels(pixels,0,w,0,0,w,h)
    if(scaled!==bitmap)scaled.recycle()
    val yuv=ByteArray(w*h*3/2)
    toYuv(pixels,yuv,w,h)
    val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h).apply{
        setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
        setInteger(MediaFormat.KEY_BIT_RATE,1600000)
        setInteger(MediaFormat.KEY_FRAME_RATE,5)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,3)
    }
    val mux=MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try{
        val video=PlanarMovie(w,h,format)
        for(t in 0L until ms step 200L){
            currentCoroutineContext().ensureActive()
            video.frame(mux,yuv,t*1000)
        }
        mux.stop()
    }finally{mux.release()}
}
