package app.orubus.exwa.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.*
import android.util.Base64
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Camera2 applies the sensor turn to the preview TextureView itself. The
// encoder receives upright pixels through CameraBlit. Incoming WhatsApp
// frame rotation bits count turns in the opposite direction from Android.
internal fun incomingDegrees(bitsInDegrees:Int)=(360-bitsInDegrees)%360
internal data class VideoLayout(val width:Int,val height:Int,val degrees:Int)
internal fun videoLayout(w:Int,h:Int,rotation:Int,previewSensor:Int=0):VideoLayout {
    val sideways=previewSensor%180!=0
    return VideoLayout(if(sideways)h else w,if(sideways)w else h,(rotation-previewSensor+360)%360)
}

internal data class NativeVideoFrame(val video:String,val rotation:Int,val captureUs:Long)

/** Camera and codec objects never cross threads. The caller polls a small
 * queue of complete Annex B access units. No frame is written to disk. */
internal class NativeVideo(
    ctx:Context,
    private val failure:(String)->Unit,
    private val needKeyframe:()->Unit={},
    initialQuality:CameraQuality=CameraQuality.HD
):Closeable {
    private val context=ctx.applicationContext
    private val main=Handler(Looper.getMainLooper())
    private val worker=HandlerThread("EXWA video").apply{start()}
    private val io=Handler(worker.looper)
    private val closed=AtomicBoolean()
    private val out=ArrayBlockingQueue<NativeVideoFrame>(3)
    private val ready=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    // Wake the RPC pump on a camera frame instead of waiting for the next
    // audio tick. A conflated signal holds no picture or call identifiers.
    suspend fun awaitFrame(maxWaitMs:Long){
        if(!enabled.get()){kotlinx.coroutines.delay(maxWaitMs);return}
        if(out.isNotEmpty())return
        kotlinx.coroutines.withTimeoutOrNull(maxWaitMs){ready.receive()}
    }
    private val queued=AtomicInteger()
    private val dropped=AtomicBoolean()
    private val enabled=AtomicBoolean(true)
    private var started=false
    private var front=true
    private var sensor=0
    private var remoteAdjustment=0
    fun rotateRemote()=post{
        remoteAdjustment=(remoteAdjustment+90)%360
        remote?.let{it.layout(it.width,it.height,it.rotation,false,true)}
    }
    private var generation=0
    private var opening=0
    private var released=false
    private var camera:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var input:Surface?=null
    private var blit:CameraBlit?=null
    private var quality=VideoQuality(640*480)
    private var profile=initialQuality
    private var selected=initialQuality
    private var lastSyncMs=0L
    private var refreshes=0
    private var overflows=0
    private var oversized=0
    private var progress:CameraProgress?=null
    private var cameraAttempts=0
    fun changeQuality(value:CameraQuality)=post{
        if(selected!=value){
            selected=value
            profile=value
            cameraAttempts=0
            stopCamera()
            openCamera()
        }
    }
    private var appliedRate=0
    fun feedback(retransmits:Long,missedPicture:Boolean)=post{
        if(missedPicture)requestRemote()
        val codec=encoder?:return@post
        val rate=quality.update(retransmits)
        blit?.framePeriodNs=quality.framePeriodNs
        if(app.orubus.exwa.BuildConfig.DEBUG && (rate!=appliedRate || refreshes>0 || overflows>0)){
            android.util.Log.i("ExwaMedia","Video bps=$rate retransmits=$retransmits queueDrops=$overflows refresh=$refreshes")
        }
        refreshes=0
        overflows=0
        if(quality.reduceResolution && profile.motion &&
            projection.get()==null && enabled.get()){
            // Keep both Camera2 surfaces open while adapting the encoder.
            if(resizeMotion(rate))return@post
        }
        if(rate!=appliedRate)runCatching{
            codec.setParameters(Bundle().apply{putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,rate)})
            appliedRate=rate
        }
    }
    // Screen frames use the negotiated video stream. A projection is never
    // reused after revocation, camera changes, or closing this call.
    private val projection=java.util.concurrent.atomic.AtomicReference<MediaProjection?>()
    private var sharedDisplay:VirtualDisplay?=null
    private var stopped:((String?)->Unit)?=null
    private var callback:MediaProjection.Callback?=null
    private var encoder:MediaCodec?=null

    fun shareScreen(source:MediaProjection,ended:(String?)->Unit){
        if(closed.get() || !projection.compareAndSet(null,source)){
            runCatching{source.stop()}
            ended("Screen sharing unavailable.")
            return
        }
        enabled.set(false)
        out.clear()
        post {
            stopCamera()
            stopped=ended
            if(projection.get()!==source)return@post
            try {
                val listener=object:MediaProjection.Callback(){
                    override fun onStop(){
                        if(projection.get()===source)endSharing()
                    }
                }
                callback=listener
                source.registerCallback(listener,io)
                val dm=context.resources.displayMetrics
                val scale=minOf(1f,1280f/maxOf(dm.widthPixels,dm.heightPixels))
                val w=((dm.widthPixels*scale).toInt()/16*16).coerceAtLeast(16)
                val h=((dm.heightPixels*scale).toInt()/16*16).coerceAtLeast(16)
                startEncoder(Size(w,h),screen=true)
                sharedDisplay=checkNotNull(source.createVirtualDisplay("EXWA shared screen",w,h,
                    (dm.densityDpi*scale).toInt().coerceAtLeast(1),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,requireNotNull(input),null,io))
                enabled.set(true)
                syncFrame()
            }catch(_:Exception){
                endSharing("This device could not start screen sharing.")
            }
        }
    }
    fun stopSharing(){
        enabled.set(false)
        out.clear()
        post{endSharing()}
    }
    private fun endSharing(error:String?=null){
        val source=projection.getAndSet(null)?:return
        enabled.set(false)
        out.clear()
        callback?.let {runCatching{source.unregisterCallback(it)}}
        callback=null
        runCatching{sharedDisplay?.release()}
        sharedDisplay=null
        runCatching{source.stop()}
        stopCamera()
        stopped?.let{action->notifyMain{action(error)}}
        stopped=null
    }
    private var decoder:MediaCodec?=null
    private var encoderStream=H264Access.Stream(localEncoder=true)
    private var decoderStream=H264Access.Stream()
    private var decoderConfig:H264Access.Config?=null
    private var awaitLocalKey=true
    private var awaitRemoteKey=true
    private var lastRequest=-2000L
    private var remotePts=0L
    private var local:Target?=null
    private var remote:Target?=null
    private val info=MediaCodec.BufferInfo()

    private fun notifyMain(block:()->Unit){main.post{if(!closed.get())block()}}
    private fun fail(detail:String){notifyMain{failure(detail)}}
    private fun post(block:()->Unit){
        if(!closed.get())io.post{if(!closed.get())block()}
    }
    fun start()=post{
        if(!started){started=true;openCamera();requestRemote()}
    }
    fun setCamera(enabled:Boolean){
        this.enabled.set(enabled)
        if(!enabled)out.clear()
        post{if(enabled){cameraAttempts=0;profile=selected;openCamera()} else stopCamera()}
    }
    fun switchCamera()=post{
        if(projection.get()!=null || !enabled.get())return@post
        front=!front
        profile=selected
        cameraAttempts=0
        stopCamera()
        // Samsung may keep the prior device in use briefly after close().
        val turning=generation
        io.postDelayed({if(turning==generation)openCamera()},180L)
    }
    fun refreshPicture()=post{
        val now=SystemClock.elapsedRealtime()
        if(now-lastSyncMs>=250 && encoder!=null){
            refreshes++
            syncFrame()
        }
    }
    fun requestKeyframe(dropped:Boolean=false){
        // An accepted call must never transmit queued pre-answer images.
        out.clear()
        post{
            out.clear()
            if(dropped){overflows++;quality.congested()}
            awaitLocalKey=true
            syncFrame()
        }
    }
    fun poll():NativeVideoFrame?{
        ready.tryReceive()
        return if(enabled.get() && !closed.get())out.poll() else null
    }

    fun consume(video:String,rotation:Int=0,keyframe:Boolean=false){
        if(closed.get() || video.length !in 4..((H264Access.LIMIT+2)/3*4) || rotation !in rotations)return
        if(queued.incrementAndGet()>6){
            queued.decrementAndGet()
            dropped.set(true)
            return
        }
        post{
            try{
                if(started && remote!=null){
                    if(dropped.getAndSet(false))requestRemote()
                    val data=Base64.decode(video,Base64.NO_WRAP)
                    val au=decoderStream.read(data)
                    if(au!=null){
                        // A transport hint can flag a discontinuity. It never
                        // substitutes for a decodable IDR and parameter sets.
                        if(au.brokenChain || (keyframe && !au.key))requestRemote()
                        decode(au,incomingDegrees(rotation))
                    }else if(keyframe)requestRemote()
                }
            }catch(_:IllegalArgumentException){requestRemote()}
            catch(_:Exception){stopDecoder();requestRemote()}
            finally{queued.decrementAndGet()}
        }
    }

    private fun requestRemote(){
        awaitRemoteKey=true
        val now=SystemClock.elapsedRealtime()
        if(remote!=null && now-lastRequest>=1000){
            lastRequest=now
            notifyMain(needKeyframe)
        }
    }

    private fun syncFrame(){
        lastSyncMs=SystemClock.elapsedRealtime()
        runCatching{encoder?.setParameters(Bundle().apply{putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0)})}
    }

    private fun outputRotation():Int{
        val screen=local?.displayDegrees?:0
        return (sensor+(if(front)screen else -screen)+360)%360
    }
    private fun produce(bytes:ByteArray,captureUs:Long=0L){
        val au=try{encoderStream.read(bytes)}catch(_:Exception){awaitLocalKey=true;syncFrame();return}?:return
        if(au.brokenChain){awaitLocalKey=true;syncFrame();return}
        if(awaitLocalKey && !au.key)return
        val frame=NativeVideoFrame(Base64.encodeToString(au.bytes,Base64.NO_WRAP),0,captureUs)
        if(closed.get() || !enabled.get())return
        if(!out.offer(frame)){
            overflows++
            quality.congested()
            // Dropping a predictive frame requires a new dependency chain.
            out.clear()
            if(!au.key){awaitLocalKey=true;syncFrame();return}
            out.offer(frame)
        }
        ready.trySend(Unit)
        awaitLocalKey=false
        if(progress?.emitted(SystemClock.elapsedRealtime())==true)cameraAttempts=0
    }

    private fun encodeOutput(){
        val codec=encoder?:return
        repeat(6){
            when(val index=codec.dequeueOutputBuffer(info,0)){
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{
                    val format=codec.outputFormat
                    for(name in listOf("csd-0","csd-1")){
                        val bytes=format.getByteBuffer(name)?.duplicate()?:continue
                        if(bytes.remaining() in 4..H264Access.LIMIT)produce(ByteArray(bytes.remaining()).also{bytes.get(it)})
                    }
                }
                in 0..Int.MAX_VALUE->try{
                    if(info.size in 1..H264Access.LIMIT){
                        val buffer=codec.getOutputBuffer(index)?:return@repeat
                        buffer.position(info.offset)
                        buffer.limit(info.offset+info.size)
                        produce(ByteArray(info.size).also{buffer.get(it)},info.presentationTimeUs)
                        oversized=0
                    }else if(info.size>H264Access.LIMIT){
                        awaitLocalKey=true
                        if(++oversized>=3 && profile!=CameraQuality.SD && projection.get()==null){
                            // Finish releasing this buffer before replacing the codec.
                            post{if(codec===encoder)cameraFailed("Video exceeds the call frame size.")}
                            return
                        }
                        syncFrame()
                    }
                }finally{codec.releaseOutputBuffer(index,false)}
                else->return
            }
        }
    }

    private fun decode(au:H264Access.Access,rotation:Int){
        val target=remote?:return
        if(awaitRemoteKey && !au.key){requestRemote();return}
        if(au.key){
            val cfg=decoderStream.config()?:return
            val prior=decoderConfig
            if(prior==null || !cfg.sps.contentEquals(prior.sps) || !cfg.pps.contentEquals(prior.pps)){
                stopDecoder()
                val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,cfg.width,cfg.height)
                format.setByteBuffer("csd-0",ByteBuffer.wrap(cfg.sps))
                format.setByteBuffer("csd-1",ByteBuffer.wrap(cfg.pps))
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,H264Access.LIMIT)
                val codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                decoder=codec
                if(Build.VERSION.SDK_INT>=30 && codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)){
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY,1)
                }
                codec.configure(format,target.surface,null,0)
                codec.start()
                decoderConfig=cfg
                target.layout(cfg.width,cfg.height,rotation,false)
                pumpSoon()
            }
        }
        val codec=decoder?:return
        // Reclaim rendered buffers before giving up the entire prediction chain.
        // The first input buffer can take a few milliseconds after codec startup.
        decodeOutput()
        val index=codec.dequeueInputBuffer(if(au.key)8_000L else 3_000L)
        if(index<0){requestRemote();return}
        val buffer=requireNotNull(codec.getInputBuffer(index))
        buffer.clear()
        check(buffer.remaining()>=au.bytes.size)
        buffer.put(au.bytes)
        remotePts=maxOf(remotePts+1,System.nanoTime()/1000)
        codec.queueInputBuffer(index,0,au.bytes.size,remotePts,0)
        target.layout(target.width,target.height,rotation,false)
        awaitRemoteKey=false
    }

    private fun decodeOutput(){
        val codec=decoder?:return
        repeat(6){
            when(val index=codec.dequeueOutputBuffer(info,0)){
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{
                    val format=codec.outputFormat
                    val target=remote?:return
                    fun dimension(name:String,start:String,end:String)=
                        if(format.containsKey(start) && format.containsKey(end))format.getInteger(end)-format.getInteger(start)+1
                        else format.getInteger(name)
                    target.layout(dimension(MediaFormat.KEY_WIDTH,"crop-left","crop-right"),
                        dimension(MediaFormat.KEY_HEIGHT,"crop-top","crop-bottom"),target.rotation,false)
                }
                in 0..Int.MAX_VALUE->codec.releaseOutputBuffer(index,true)
                else->return
            }
        }
    }

    private var scheduled=false
    private fun pumpSoon(){
        if(scheduled || closed.get())return
        scheduled=true
        io.postDelayed({
            scheduled=false
            if(!closed.get()){
                try{encodeOutput()}catch(_:Exception){cameraFailed("Video encoding stopped. Try turning the camera on again.")}
                try{decodeOutput()}catch(_:Exception){stopDecoder();requestRemote()}
                if(encoder!=null || decoder!=null)pumpSoon()
            }
        },if(encoder!=null)5L else 10L)
    }

    private fun resizeMotion(rate:Int):Boolean{
        val renderer=blit ?:return false
        val size=renderer.outputSize
        val long=maxOf(size.width,size.height)
        if(long*9!=minOf(size.width,size.height)*16 || long<1280)return false
        val width=if(long>1280 && rate>=650_000)1280 else 768
        val height=width*9/16
        val reduced=if(size.width>size.height)Size(width,height) else Size(height,width)
        try{
            renderer.detachOutput()
            stopEncoder()
            startEncoder(reduced,initialRate=rate)
            renderer.replaceOutput(requireNotNull(input),reduced)
            renderer.framePeriodNs=quality.framePeriodNs
            syncFrame()
            if(app.orubus.exwa.BuildConfig.DEBUG)
                android.util.Log.i("ExwaMedia","Reduced encoder to $reduced at $rate bps")
        }catch(_:Exception){cameraFailed("Couldn’t adjust video quality.")}
        return true
    }

    private fun startEncoder(size:Size,screen:Boolean=false,initialRate:Int?=null){
        val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,size.width,size.height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        oversized=0
        quality=VideoQuality(size.width*size.height,!screen && profile.motion,initialRate)
        appliedRate=quality.rate
        format.setInteger(MediaFormat.KEY_BIT_RATE,appliedRate)

        format.setInteger(MediaFormat.KEY_FRAME_RATE,if(screen)15 else profile.fps)
        // Avoid encoder lookahead on the live camera. Retry without
        // optional settings if a vendor codec rejects this mode.
        if(!screen && profile.motion && cameraAttempts==0){
            format.setInteger(MediaFormat.KEY_LATENCY,0)
            format.setInteger(MediaFormat.KEY_PRIORITY,0)
        }
        if(screen){
            if(Build.VERSION.SDK_INT>=29)format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,15f)
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,200_000L)
        }
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        format.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        if(Build.VERSION.SDK_INT>=29)format.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
        val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder=codec
        if(codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).encoderCapabilities
            .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)){
            format.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        input=codec.createInputSurface()
        codec.start()
        pumpSoon()
    }

    private fun cameraFailed(message:String){
        if(projection.get()!=null){endSharing("Screen sharing stopped.");return}
        stopCamera()
        if(!enabled.get() || closed.get())return
        // A transient in-use error is common during a lens swap. If the camera
        // still cannot support its two surfaces, reduce resolution before failing.
        cameraAttempts++
        if(cameraAttempts>3){fail(message);return}
        if(cameraAttempts>=2 || profile==CameraQuality.SMOOTH)profile=profile.fallback
        val retry=generation
        io.postDelayed({if(generation==retry && !closed.get())openCamera()},250L*cameraAttempts)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun openCamera(){
        val preview=local?:return
        if(!started || !enabled.get() || encoder!=null || closed.get() || projection.get()!=null)return
        if(context.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            fail("Camera permission is required to send video.")
            return
        }
        try{
            val manager=requireNotNull(context.getSystemService(CameraManager::class.java))
            val facing=if(front)CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val names=manager.cameraIdList
            val id=names.firstOrNull{manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING]==facing}
                ?:return fail("The selected camera isn’t available.")
            val settings=manager.getCameraCharacteristics(id)
            sensor=settings[CameraCharacteristics.SENSOR_ORIENTATION]?:0
            val config=requireNotNull(settings[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
            val previewSizes=config.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            // Check the actual encoded orientation. Some chips support
            // landscape HD but expose only smaller portrait encodes.
            val sideways=outputRotation()%180!=0
            val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val caps=try{codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities}
                finally{codec.release()}
            // Both Camera2 targets are SurfaceTextures. The encoder only receives
            // the rendered GL texture and need not appear in Camera2's codec list.
            val sendSize=previewSizes.filter{
                profile.supports(it.width,it.height) &&
                caps?.areSizeAndRateSupported(if(sideways)it.height else it.width,
                    if(sideways)it.width else it.height,profile.fps.toDouble())==true}
                .maxByOrNull{it.width*it.height}
                ?:return cameraFailed("This camera has no compatible video size.")
            // Never send an unnegotiated 4K SPS to a standard WhatsApp decoder.
            val size=if(sendSize.width==1280 && sendSize.height==720 && cameraAttempts==0)
                previewSizes.firstOrNull { profile.oversample(it.width,it.height) &&
                    config.getOutputMinFrameDuration(SurfaceTexture::class.java,it)<=1_000_000_000L/profile.fps
                } ?:sendSize else sendSize
            val fps=settings[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
                ?.filter{it.upper in 15..30}
                ?.minWithOrNull(compareBy({kotlin.math.abs(it.upper-profile.fps)},{-it.lower}))
            // Match the preview aspect without encoding a second full-sized stream.
            val previewSize=previewSizes.filter{
                it.width<=minOf(1280,size.width) && it.width*size.height==size.width*it.height
            }.maxByOrNull{it.width} ?: size
            preview.texture.setDefaultBufferSize(previewSize.width,previewSize.height)
            preview.layout(previewSize.width,previewSize.height,outputRotation(),front)
            val encoded=if(sideways)Size(sendSize.height,sendSize.width) else sendSize
            startEncoder(encoded)
            val renderer=CameraBlit.open(io,requireNotNull(input),size,encoded,front,preview.displayDegrees){
                cameraFailed("Camera rendering stopped. Try turning video on again.")
            }
            renderer.framePeriodNs=quality.framePeriodNs
            renderer.backlogged={out.size>=2}
            blit=renderer
            if(app.orubus.exwa.BuildConfig.DEBUG)
                android.util.Log.i("ExwaMedia","Camera output ${encoded.width}x${encoded.height} target=${profile.fps} source=$size")
            val track=renderer.surface
            val current=++generation
            manager.openCamera(id,object:CameraDevice.StateCallback(){
                private var pending=true
                private fun opened(){
                    if(pending){pending=false;opening--}
                    if(released && opening==0)worker.quitSafely()
                }
                private fun valid()=current==generation && !closed.get() && enabled.get() && local===preview
                override fun onOpened(device:CameraDevice){
                    opened()
                    if(!valid()){device.close();return}
                    camera=device
                    try{
                        device.createCaptureSession(listOf(preview.surface,track),object:CameraCaptureSession.StateCallback(){
                            override fun onConfigured(value:CameraCaptureSession){
                                if(!valid()){value.close();return}
                                session=value
                                try{
                                    val request=device.createCaptureRequest(if(cameraAttempts>0)CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_RECORD).apply{
                                        addTarget(track);addTarget(preview.surface)
                                        if(fps!=null && cameraAttempts==0)set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,fps)
                                    }.build()
                                    value.setRepeatingRequest(request,null,io)
                                    syncFrame()
                                    val monitor=CameraProgress(SystemClock.elapsedRealtime())
                                    progress=monitor
                                    val watch=object:Runnable {
                                        override fun run(){
                                            if(!valid() || progress!==monitor || projection.get()!=null)return
                                            when(monitor.check(SystemClock.elapsedRealtime())){
                                                CameraProgress.Action.NONE -> Unit
                                                CameraProgress.Action.SYNC -> syncFrame()
                                                CameraProgress.Action.REOPEN -> {
                                                    if(app.orubus.exwa.BuildConfig.DEBUG)
                                                        android.util.Log.w("ExwaMedia","Restarting stalled camera")
                                                    cameraFailed("Camera paused. Tap to resume video.")
                                                    return
                                                }
                                            }
                                            io.postDelayed(this,250L)
                                        }
                                    }
                                    io.postDelayed(watch,1000L)
                                }catch(_:Exception){cameraFailed("Couldn’t start the camera stream.")}
                            }
                            override fun onConfigureFailed(value:CameraCaptureSession){
                                value.close()
                                if(valid())cameraFailed("The camera rejected this video configuration.")
                            }
                        },io)
                    }catch(_:Exception){cameraFailed("Couldn’t configure the camera.")}
                }
                private fun lost(device:CameraDevice){
                    opened()
                    device.close()
                    if(valid())cameraFailed("Camera disconnected. Check other apps and try again.")
                }
                override fun onDisconnected(device:CameraDevice)=lost(device)
                override fun onError(device:CameraDevice,error:Int)=lost(device)
            },io)
            opening++
        }catch(_:Exception){cameraFailed("Camera unavailable. Check permission and other apps.")}
    }

    private fun stopCamera(){
        progress=null
        generation++
        runCatching{session?.close()};session=null
        runCatching{camera?.close()};camera=null
        blit?.close();blit=null
        stopEncoder()
    }
    private fun stopEncoder(){
        runCatching{encoder?.stop()};runCatching{encoder?.release()};encoder=null
        runCatching{input?.release()};input=null
        encoderStream=H264Access.Stream(localEncoder=true)
        out.clear()
        awaitLocalKey=true
    }
    private fun stopDecoder(){
        runCatching{decoder?.stop()};runCatching{decoder?.release()};decoder=null
        decoderConfig=null
        awaitRemoteKey=true
    }

    private inner class Target(val view:TextureView,val texture:SurfaceTexture){
        val surface=Surface(texture)
        @Volatile var displayDegrees=0
        var rotation=0
        var width=0
        var height=0
        private var mirror=false
        fun layout(w:Int,h:Int,r:Int,flip:Boolean,force:Boolean=false){
            if(!force && w==width && h==height && r==rotation && mirror==flip)return
            width=w;height=h;rotation=r;mirror=flip
            if(w<=0 || h<=0)return
            val camera=this===local
            val layout=if(camera)videoLayout(w,h,r,sensor)
                else videoLayout(w,h,(r+remoteAdjustment)%360)
            notifyMain{
                if(view.surfaceTexture!==texture)return@notifyMain
                val vw=view.width.toFloat()
                val vh=view.height.toFloat()
                if(vw<=0 || vh<=0)return@notifyMain
                val (wide,high,turn)=layout
                val sideways=turn==90 || turn==270
                val sx=vw/(if(sideways)high else wide)
                val sy=vh/(if(sideways)wide else high)
                // Crop lightly to fill the tile, but fit a landscape call in portrait.
                val scale=if(maxOf(sx,sy)/minOf(sx,sy)<=1.48f)maxOf(sx,sy) else minOf(sx,sy)
                view.setTransform(Matrix().apply{
                    setScale(wide*scale/vw,high*scale/vh,vw/2,vh/2)
                    postRotate(turn.toFloat(),vw/2,vh/2)
                    // Camera2 mirrors the front preview before the view transform.
                })
            }
        }
    }
    internal fun view(ctx:Context,self:Boolean):TextureView=TextureView(ctx).apply{
        isOpaque=false
        contentDescription=if(self)"Your camera" else "Incoming video"
        surfaceTextureListener=object:TextureView.SurfaceTextureListener{
            override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int){
                val degrees=(display?.rotation?:0)*90
                val targetView=this@apply
                postVideo{
                    val target=Target(targetView,texture)
                    target.displayDegrees=degrees
                    if(self){
                        if(projection.get()!=null){target.surface.release();return@postVideo}
                        stopCamera();local?.surface?.release()
                        local=target
                        openCamera()
                    }else{
                        stopDecoder();remote?.surface?.release()
                        remote=target
                        requestRemote()
                    }
                }
            }
            override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int){
                val degrees=(display?.rotation?:0)*90
                postVideo{
                    val target=(if(self)local else remote)?:return@postVideo
                    if(target.texture!==texture)return@postVideo
                    val changed=target.displayDegrees!=degrees
                    target.displayDegrees=degrees
                    if(self && changed && projection.get()==null){
                        stopCamera()
                        openCamera()
                        return@postVideo
                    }
                    target.layout(target.width,target.height,if(self)outputRotation() else target.rotation,self && front,true)
                }
            }
            override fun onSurfaceTextureUpdated(texture:SurfaceTexture){}
            override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean{
                if(closed.get())return true
                return !io.post{
                    val target=if(self)local else remote
                    if(target!=null && target.texture===texture){
                        if(self){if(projection.get()==null)stopCamera();local=null}else{stopDecoder();remote=null}
                        target.surface.release()
                    }
                    texture.release()
                }
            }
        }
    }
    // Explicit receiver to avoid dispatching to View.post on the UI thread.
    private fun postVideo(block:()->Unit)=post(block)

    override fun close(){
        if(!closed.compareAndSet(false,true))return
        out.clear()
        io.post{
            endSharing();stopCamera();stopDecoder()
            local?.surface?.release();remote?.surface?.release()
            local=null;remote=null
            released=true
            if(opening==0)worker.quitSafely()
            else io.postDelayed({worker.quitSafely()},5000L)
        }
    }
    private companion object {val rotations=setOf(0,90,180,270)}
}

@Composable
internal fun NativeVideoView(video:NativeVideo,self:Boolean,modifier:Modifier=Modifier){
    key(video,self){AndroidView(factory={video.view(it,self)},modifier=modifier)}
}
