package app.orubus.exwa

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Base64
import app.orubus.exwa.call.H264Access
import app.orubus.exwa.call.CameraProgress
import app.orubus.exwa.call.videoLayout
import app.orubus.exwa.call.VideoLayout
import app.orubus.exwa.call.incomingDegrees
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** No camera, microphone, files or network. Encode a synthetic gray YUV frame,
 * round-trip through the production Annex B parser and decode the pixels. */
internal suspend fun verifyNativeVideoCodec()=withContext(Dispatchers.IO){
    check(videoLayout(640,480,270,270)==VideoLayout(480,640,0))
    check(videoLayout(640,480,90,90)==VideoLayout(480,640,0))
    check(videoLayout(640,480,0,270)==VideoLayout(480,640,90))
    check(videoLayout(640,480,90)==VideoLayout(640,480,90))
    check(listOf(0,90,180,270).map(::incomingDegrees)==listOf(0,270,180,90))
    with(app.orubus.exwa.call.CameraQuality) {
        check(selected("")==app.orubus.exwa.call.CameraQuality.HD)
        check(selected("FULL").supports(1920,1080))
        check(!selected("HD").supports(1920,1080))
        check(!selected("SD").supports(1280,720))
        check(selected("SD").supports(640,480))
    }
    val full=app.orubus.exwa.call.VideoQuality(1920*1080)
    repeat(48){full.update(0)}
    check(full.rate==3_000_000 && full.framePeriodNs==50_000_000L)
    val fast=app.orubus.exwa.call.VideoQuality(1920*1080,true)
    check(app.orubus.exwa.call.CameraQuality.FULL.fps==30 && fast.framePeriodNs==33_333_333L)
    check(fast.rate==2_000_000)
    repeat(6){
        fast.congested()
        fast.congested()
        fast.update(0)
    }
    check(!fast.reduceResolution && fast.rate==2_000_000)
    check(app.orubus.exwa.ui.screens.callElapsed(3599)=="59:59")
    check(app.orubus.exwa.ui.screens.callElapsed(3600)=="1:00:00")
    check(app.orubus.exwa.ui.screens.callElapsed(90061)=="25:01:01")
    repeat(5){fast.update(it*8L)}
    check(fast.reduceResolution && fast.framePeriodNs<=50_000_000L)
    val smooth=app.orubus.exwa.call.VideoQuality(1280*720,true)
    check(smooth.framePeriodNs==33_333_333L)
    check(app.orubus.exwa.call.CameraQuality.selected("UHD")==app.orubus.exwa.call.CameraQuality.FULL)
    repeat(4){smooth.update(it*10L)}
    check(smooth.framePeriodNs==50_000_000L)
    smooth.update(40L)
    check(smooth.reduceResolution)
    val reduced=app.orubus.exwa.call.VideoQuality(432*768,true,smooth.rate)
    check(!reduced.reduceResolution && reduced.rate==smooth.rate)
    val source=app.orubus.exwa.call.CameraQuality.CAPTURE4K
    check(source.oversample(3840,2160) && !source.supports(3840,2160) && source.supports(1280,720))
    val quality=app.orubus.exwa.call.VideoQuality(1280*720)
    repeat(30){quality.update(0)}
    check(quality.rate==1_800_000)
    repeat(10){quality.update((it+1)*10L)}
    check(quality.rate==320_000 && quality.framePeriodNs>80_000_000)
    repeat(3){quality.update(100)}
    check(quality.rate==480_000)
    quality.congested();quality.congested()
    check(quality.update(100)==336_000)
    val progress=CameraProgress(100)
    check(progress.check(899)==CameraProgress.Action.NONE)
    check(progress.check(900)==CameraProgress.Action.SYNC)
    check(progress.check(1600)==CameraProgress.Action.NONE)
    check(!progress.emitted(1800))
    check(progress.check(2300)==CameraProgress.Action.NONE)
    repeat(29){check(!progress.emitted(1900+it*100L))}
    check(progress.emitted(4800))
    check(progress.check(5800)==CameraProgress.Action.SYNC)
    check(progress.check(6800)==CameraProgress.Action.REOPEN)
    val chain=H264Access.Continuity()
    check(!chain.gap(14,4,true) && !chain.gap(15,4,false) && !chain.gap(0,4,false))
    check(chain.gap(2,4,false) && !chain.gap(0,4,true) && !chain.gap(1,4,false))
    val w=320
    val h=240
    val mime=MediaFormat.MIMETYPE_VIDEO_AVC
    val raw=ByteArray(w*h*3/2){if(it<w*h)92.toByte() else 128.toByte()}
    val stream=H264Access.Stream()
    check(runCatching{stream.read(ByteArray(H264Access.LIMIT+1))}.isFailure)
    check(runCatching{stream.read(byteArrayOf(0,0,0,100,5))}.isFailure)
    check(stream.read(byteArrayOf(0,0,1,0x65,1,2))==null)
    val delta=checkNotNull(stream.read(byteArrayOf(0,0,0,3,0x41,3,4)))
    check(!delta.key && delta.bytes.contentEquals(byteArrayOf(0,0,0,1,0x41,3,4)))
    val info=MediaCodec.BufferInfo()
    val encoder=MediaCodec.createEncoderByType(mime)
    var key:ByteArray?=null
    try{
        val format=MediaFormat.createVideoFormat(mime,w,h).apply{
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE,300000)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            setInteger(MediaFormat.KEY_FRAME_RATE,15)
        }
        encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val end=SystemClock.elapsedRealtime()+5000
        var n=0
        while(key==null && SystemClock.elapsedRealtime()<end){
            if(n<=8){
                val index=encoder.dequeueInputBuffer(10000)
                if(index>=0){
                    if(n<8){
                        requireNotNull(encoder.getInputBuffer(index)).apply{clear();put(raw)}
                        encoder.queueInputBuffer(index,0,raw.size,1000L+n*66667,0)
                    }else encoder.queueInputBuffer(index,0,0,1000L+n*66667,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    n++
                }
            }
            when(val i=encoder.dequeueOutputBuffer(info,10000)){
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{
                    val output=encoder.outputFormat
                    for(name in listOf("csd-0","csd-1")){
                        val buffer=output.getByteBuffer(name)?.duplicate()?:continue
                        if(buffer.hasRemaining())stream.read(ByteArray(buffer.remaining()).also{buffer.get(it)})
                    }
                }
                in 0..Int.MAX_VALUE->try{
                    if(info.size>0){
                        val buf=requireNotNull(encoder.getOutputBuffer(i))
                        buf.position(info.offset);buf.limit(info.offset+info.size)
                        val au=stream.read(ByteArray(info.size).also{buf.get(it)})
                        if(au?.key==true)key=au.bytes
                    }
                }finally{encoder.releaseOutputBuffer(i,false)}
            }
        }
    }finally{runCatching{encoder.stop()};encoder.release()}
    val bytes=Base64.decode(Base64.encodeToString(requireNotNull(key){"Encoder returned no IDR"},Base64.NO_WRAP),Base64.NO_WRAP)
    val remote=H264Access.Stream()
    val packet=checkNotNull(remote.read(bytes))
    check(packet.key && packet.bytes.contentEquals(bytes))
    val config=checkNotNull(remote.config())
    check(config.width==w && config.height==h)
    val decoder=MediaCodec.createDecoderByType(mime)
    try{
        val format=MediaFormat.createVideoFormat(mime,w,h).apply{
            setByteBuffer("csd-0",ByteBuffer.wrap(config.sps))
            setByteBuffer("csd-1",ByteBuffer.wrap(config.pps))
        }
        decoder.configure(format,null,null,0)
        decoder.start()
        val index=decoder.dequeueInputBuffer(1500000)
        check(index>=0)
        requireNotNull(decoder.getInputBuffer(index)).apply{clear();put(packet.bytes)}
        decoder.queueInputBuffer(index,0,packet.bytes.size,1000L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val end=SystemClock.elapsedRealtime()+4000
        var decoded=false
        while(!decoded && SystemClock.elapsedRealtime()<end){
            val i=decoder.dequeueOutputBuffer(info,30000)
            if(i>=0)try{
                if(info.size>0){
                    val luma=requireNotNull(decoder.getOutputBuffer(i)).get(info.offset).toInt() and 255
                    check(luma in 76..108)
                    decoded=true
                }
            }finally{decoder.releaseOutputBuffer(i,false)}
        }
        check(decoded){"No decoded synthetic frame"}
    }finally{runCatching{decoder.stop()};decoder.release()}
}

// Synthetic asymmetric picture, no camera or microphone. Run the production
// surface pipeline through the hardware encoder and verify decoded pixels.
internal suspend fun verifyCameraBlit(hd:Boolean=false,uhd:Boolean=false,oversample:Boolean=false,resize:Boolean=false)=withContext(Dispatchers.IO){
    val mime=MediaFormat.MIMETYPE_VIDEO_AVC
    val size=if(resize)android.util.Size(432,768) else if(uhd)android.util.Size(2160,3840) else if(hd)android.util.Size(720,1280) else android.util.Size(480,640)
    val worker=android.os.HandlerThread("Synthetic projection").apply{start()}
    val handler=android.os.Handler(worker.looper)
    val encoder=MediaCodec.createEncoderByType(mime)
    var projection:app.orubus.exwa.call.CameraBlit?=null
    var input:android.view.Surface?=null
    val failed=java.util.concurrent.atomic.AtomicBoolean()
    val stream=H264Access.Stream(localEncoder=true)
    var key:ByteArray?=null
    try{
        encoder.configure(MediaFormat.createVideoFormat(mime,size.width,size.height).apply{
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_FRAME_RATE,if(hd||uhd)30 else 20)
            setInteger(MediaFormat.KEY_BIT_RATE,if(uhd)5_000_000 else 1_200_000)
            if(uhd){
                setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LATENCY,0)
                setInteger(MediaFormat.KEY_PRIORITY,0)
            }
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        },null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface=encoder.createInputSurface()
        input=surface
        encoder.start()
        val ready=java.util.concurrent.CompletableFuture<android.view.Surface>()
        handler.post{
            try{
                val sourceSize=if(oversample)android.util.Size(2160,3840) else if(resize)android.util.Size(1080,1920) else size
                val pipe=app.orubus.exwa.call.CameraBlit.open(handler,surface,sourceSize,size,true,0){failed.set(true)}
                projection=pipe
                if(resize){
                    pipe.detachOutput()
                    pipe.replaceOutput(surface,size)
                }
                ready.complete(pipe.surface)
            }catch(e:Exception){ready.completeExceptionally(e)}
        }
        val source=ready.get(5,java.util.concurrent.TimeUnit.SECONDS)
        val info=MediaCodec.BufferInfo()
        val end=SystemClock.elapsedRealtime()+5000L
        while(key==null && SystemClock.elapsedRealtime()<end){
            check(!failed.get())
            val canvas=source.lockCanvas(null)
            try{
                canvas.drawColor(android.graphics.Color.BLACK)
                canvas.drawRect(0f,0f,canvas.width/2f,canvas.height/2f,android.graphics.Paint().apply{color=android.graphics.Color.WHITE})
            }finally{source.unlockCanvasAndPost(canvas)}
            when(val i=encoder.dequeueOutputBuffer(info,80000)){
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{
                    for(name in listOf("csd-0","csd-1")){
                        val buffer=encoder.outputFormat.getByteBuffer(name)?.duplicate()?:continue
                        if(buffer.hasRemaining())stream.read(ByteArray(buffer.remaining()).also{buffer.get(it)})
                    }
                }
                in 0..Int.MAX_VALUE->try{
                    if(info.size>0){
                        val buf=checkNotNull(encoder.getOutputBuffer(i))
                        buf.position(info.offset);buf.limit(info.offset+info.size)
                        val au=stream.read(ByteArray(info.size).also{buf.get(it)})
                        if(au?.key==true)key=au.bytes
                    }
                }finally{encoder.releaseOutputBuffer(i,false)}
            }
        }
    }finally{
        val done=java.util.concurrent.CountDownLatch(1)
        handler.post{projection?.close();done.countDown()}
        done.await(3,java.util.concurrent.TimeUnit.SECONDS)
        worker.quitSafely()
        runCatching{encoder.stop()};encoder.release();input?.release()
    }
    val config=checkNotNull(stream.config())
    check(config.width==size.width && config.height==size.height)
    if(uhd)check(runCatching{H264Access.Stream().read(checkNotNull(key))}.isFailure)
    val decoder=MediaCodec.createDecoderByType(mime)
    try{
        val format=MediaFormat.createVideoFormat(mime,size.width,size.height).apply{
            setByteBuffer("csd-0",ByteBuffer.wrap(config.sps))
            setByteBuffer("csd-1",ByteBuffer.wrap(config.pps))
        }
        decoder.configure(format,null,null,0)
        decoder.start()
        val index=decoder.dequeueInputBuffer(1500000)
        check(index>=0)
        val bytes=checkNotNull(key)
        checkNotNull(decoder.getInputBuffer(index)).apply{clear();put(bytes)}
        decoder.queueInputBuffer(index,0,bytes.size,1000L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val info=MediaCodec.BufferInfo()
        val end=SystemClock.elapsedRealtime()+4000
        while(SystemClock.elapsedRealtime()<end){
            val i=decoder.dequeueOutputBuffer(info,30000)
            if(i>=0)try{
                if(info.size>0){
                    val buf=checkNotNull(decoder.getOutputBuffer(i))
                    val stride=decoder.outputFormat.getInteger(MediaFormat.KEY_STRIDE)
                    fun at(x:Int,y:Int)=buf.get(info.offset+y*stride+x).toInt() and 255
                    val x=size.width/4
                    val y=size.height/4
                    check(at(3*x,y)>170 && at(x,y)<80 && at(3*x,3*y)<80 && at(x,3*y)<80)
                    return@withContext
                }
            }finally{decoder.releaseOutputBuffer(i,false)}
        }
        error("Projection did not decode")
    }finally{runCatching{decoder.stop()};decoder.release()}
}
