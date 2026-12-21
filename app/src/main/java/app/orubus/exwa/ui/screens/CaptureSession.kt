package app.orubus.exwa.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** One session per preview. Camera, encoder and GL operations stay on the same queue. */
internal class CaptureSession(
    private val ctx:Context, private val front:Boolean, private val degrees:Int,
    private val output:SurfaceTexture, private val ready:(Boolean,Size)->Unit,
    private val recording:(Boolean)->Unit, private val result:(File)->Unit,
    private val error:(String)->Unit, private val attempt:Int=0
): Closeable {
    private val thread=HandlerThread("ExwaCapture").apply{start()}
    private val worker=Handler(thread.looper)
    private val main=Handler(Looper.getMainLooper())
    private val closed=AtomicBoolean()
    private var preview:Surface?=null
    private var device:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var request:CaptureRequest.Builder?=null
    private var lens:CaptureLens?=null
    private var recorder:MediaRecorder?=null
    private var destination:File?=null
    private var first=true
    private var size=Size(0,0)
    private var opening=false
    private var released=false
    private var flash=false
    private var faceMode=CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
    private var activeArray:android.graphics.Rect?=null
    private val faceListener=object:CameraCaptureSession.CaptureCallback(){
        override fun onCaptureCompleted(session:CameraCaptureSession,request:CaptureRequest,result:TotalCaptureResult){
            if(closed.get() || filter!=Lens.Charm)return
            val bounds=result[CaptureResult.STATISTICS_FACES]?.maxByOrNull {it.bounds.width()*it.bounds.height()}?.bounds
            val area=result[CaptureResult.SCALER_CROP_REGION]?:activeArray?:return
            lens?.track(bounds,area)
        }
    }
    private fun repeatPreview(){
        val builder=request?:return
        val live=session?:return
        if(faceMode!=CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF){
            val detect=filter==Lens.Charm
            try {
                builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                    if(detect)faceMode else CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
                live.setRepeatingRequest(builder.build(),if(detect)faceListener else null,worker)
                return
            }catch(_:Exception){
                faceMode=CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
                builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE,null)
            }
        }
        live.setRepeatingRequest(builder.build(),null,worker)
    }
    @Volatile var filter=Lens.Plain
        set(value){
            val update=(field==Lens.Charm)!=(value==Lens.Charm)
            field=value
            if(update && !closed.get())worker.post {if(!closed.get())runCatching{repeatPreview()}}
        }
    @Volatile var note=false

    private fun report(block:()->Unit){main.post{if(!closed.get())block()}}
    private fun fail(reason:String){
        if(!closed.get())report{error(reason)}
    }

    fun open(){
        // The previous device closes asynchronously. Back off on contention,
        // then retry with a preview template and smaller supported stream.
        worker.postDelayed({
            if(closed.get())return@postDelayed
            try{
                check(ctx.checkSelfPermission(Manifest.permission.CAMERA)==PERMISSION_GRANTED)
                val manager=requireNotNull(ctx.getSystemService(CameraManager::class.java))
                val facing=if(front)CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
                val ids=manager.cameraIdList.filter{runCatching {
                    manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING]==facing
                }.getOrDefault(false)}
                val id=ids.getOrNull((attempt-2).coerceAtLeast(0))?:ids.firstOrNull()
                    ?:return@postDelayed fail("Camera unavailable. Switch cameras or open the gallery.")
                val config=manager.getCameraCharacteristics(id)
                val rotation=((config[CameraCharacteristics.SENSOR_ORIENTATION]?:0)+(if(front)degrees else -degrees)+360)%360
                val map=requireNotNull(config[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
                val sizes=map.getOutputSizes(SurfaceTexture::class.java)
                val compatible=sizes.filter{it.width in 320..1920 && it.height in 240..1080 && it.width%2==0 && it.height%2==0}
                val source=(if(attempt>=2)compatible.filter{it.width<=1280 && it.height<=720}.ifEmpty{compatible} else compatible)
                    .maxByOrNull{it.width*it.height}?:kotlin.error("Camera size unavailable")
                activeArray=config[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]
                val modes=config[CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES]
                if(attempt==0 && modes!=null && activeArray!=null){
                    faceMode=when{
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE in modes -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL in modes -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
                        else -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
                    }
                }
                size=if(rotation%180==0)source else Size(source.height,source.width)
                flash=config[CameraCharacteristics.FLASH_INFO_AVAILABLE]==true
                val engine=CaptureLens()
                lens=engine
                engine.faceRotation=rotation
                val out=Surface(output)
                preview=out
                val input=engine.open(out,source,size,degrees,front,worker){
                    if(!closed.get()){
                        try{
                            engine.render(filter,note)
                            if(first){first=false;report{ready(flash,size)}}
                        }catch(_:Exception){fail("Camera stream interrupted. Try again.")}
                    }
                }
                manager.openCamera(id,object:CameraDevice.StateCallback(){
                    private fun complete(){
                        opening=false
                        if(released)thread.quitSafely()
                    }
                    override fun onOpened(camera:CameraDevice){
                        complete()
                        if(closed.get()){camera.close();return}
                        device=camera
                        try{
                            camera.createCaptureSession(listOf(input),object:CameraCaptureSession.StateCallback(){
                                override fun onConfigured(value:CameraCaptureSession){
                                    if(closed.get()){value.close();return}
                                    try{
                                        session=value
                                        request=camera.createCaptureRequest(if(attempt==0)CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW).apply{addTarget(input)}
                                        repeatPreview()
                                    }catch(_:Exception){fail("Camera preview failed to start.")}
                                }
                                override fun onConfigureFailed(value:CameraCaptureSession){value.close();fail("Camera configuration unavailable.")}
                            },worker)
                        }catch(_:Exception){fail("Camera is busy. Try again.")}
                    }
                    override fun onDisconnected(camera:CameraDevice){complete();camera.close();fail("Camera disconnected.")}
                    override fun onError(camera:CameraDevice,code:Int){complete();camera.close();fail("Camera unavailable. Close other camera apps and retry.")}
                },worker)
                opening=true
            }catch(_:Exception){fail("Couldn’t open the camera. Check access or select from the gallery.")}
        },when(attempt){0->if(front)150L else 0L;1->280L;2->550L;else->850L})
    }

    fun light(enabled:Boolean){
        worker.post{
            if(closed.get() || !flash)return@post
            runCatching{
                val builder=requireNotNull(request)
                builder.set(CaptureRequest.FLASH_MODE,if(enabled)CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                repeatPreview()
            }.onFailure{fail("Flash unavailable. Try again with flash off.")}
        }
    }

    private fun temporary(ext:String):File{
        val dir=File(ctx.cacheDir,"captures").apply{mkdirs()}
        dir.listFiles()?.filter{it.name.startsWith("lens-") && System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}
        return File.createTempFile("lens-",ext,dir)
    }
    private fun deliver(file:File){main.post{if(closed.get())file.delete() else result(file)}}

    fun photo(){
        worker.post{
            if(closed.get())return@post
            var target:File?=null
            try{
                val dest=temporary(".jpg")
                target=dest
                val photo=requireNotNull(lens).photo(filter)
                try{dest.outputStream().use{check(photo.compress(Bitmap.CompressFormat.JPEG,98,it))}}
                finally{photo.recycle()}
                deliver(dest)
            }catch(_:Exception){target?.delete();fail("Couldn’t save the photo. Check available space.")}
        }
    }

    @Suppress("DEPRECATION")
    fun record(){
        worker.post{
            if(closed.get() || recorder!=null)return@post
            try{
                check(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PERMISSION_GRANTED)
                val dest=temporary(".mp4")
                destination=dest
                val mux=if(android.os.Build.VERSION.SDK_INT>=31)MediaRecorder(ctx) else MediaRecorder()
                recorder=mux
                mux.apply{
                    setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                    setVideoSource(MediaRecorder.VideoSource.SURFACE)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setOutputFile(dest.absolutePath)
                    setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(48000)
                    setAudioEncodingBitRate(128000)
                    setVideoFrameRate(30)
                    if(note)setVideoSize(720,720) else setVideoSize(size.width,size.height)
                    setVideoEncodingBitRate(if(note)3_500_000 else (size.width*size.height*5).coerceIn(2_000_000,10_000_000))
                    setOnErrorListener{_,_,_->if(recorder===mux)fail("Recording stopped. Check microphone access and storage.")}
                    prepare()
                    requireNotNull(lens).attach(surface)
                    start()
                }
                report{recording(true)}
            }catch(_:Exception){discard();fail("Couldn’t record. Check microphone access and available space.")}
        }
    }

    fun finish(){
        worker.post{
            if(closed.get())return@post
            val mux=recorder?:return@post
            val file=destination?:return@post
            try{
                lens?.detach()
                mux.stop()
                check(file.length()>0)
                destination=null
                deliver(file)
            }catch(_:Exception){fail("The clip was too short or the camera stopped. Try again.")}
            finally{discard()}
        }
    }

    private fun discard(){
        lens?.detach()
        runCatching{recorder?.release()}
        recorder=null
        destination?.delete()
        destination=null
    }

    override fun close(){
        if(closed.getAndSet(true))return
        worker.post{
            runCatching{session?.close()}
            runCatching{device?.close()}
            discard()
            runCatching{lens?.close()}
            preview?.release()
            released=true
            if(!opening)thread.quitSafely()
        }
    }
}
