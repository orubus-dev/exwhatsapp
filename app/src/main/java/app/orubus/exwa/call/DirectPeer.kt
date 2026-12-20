package app.orubus.exwa.call

import android.content.Context
import app.orubus.exwa.engine.CrashNet
import kotlinx.coroutines.*
import org.webrtc.*
import java.util.concurrent.atomic.AtomicBoolean

/** All JNI lifetimes are owned by the main dispatcher. RTC callbacks only
 * publish events, never dispose the peer on a WebRTC thread. */
internal class DirectPeer(
    private val ctx:Context,
    val video:Boolean,
    private val labTest:Boolean=false,
    private val state:(PeerConnection.PeerConnectionState)->Unit,
    private val onRemote:(VideoTrack)->Unit
) {
    companion object {
        private var initialized=false
        @Synchronized private fun init(ctx:Context) {
            if(!initialized) {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                    .setEnableInternalTracer(false).createInitializationOptions())
                initialized=true
            }
        }
    }
    private var factory:PeerConnectionFactory?=null
    private var peer:PeerConnection?=null
    private var videoSource:VideoSource?=null
    private var audioSource:AudioSource?=null
    private var mic:AudioTrack?=null
    var local:VideoTrack?=null
        private set
    private var cam:CameraVideoCapturer?=null
    private var helper:SurfaceTextureHelper?=null
    private var egl:EglBase?=null
    private val context get()=requireNotNull(egl).eglBaseContext
    private val sinks=mutableMapOf<SurfaceViewRenderer,VideoTrack>()
    private var capturing=false

    // Dialog disposal and the peer's DisposableEffect have independent lifetimes.
    // Drain sinks before disposing JNI tracks or releasing their shared EGL context.
    fun attach(view:SurfaceViewRenderer,track:VideoTrack,self:Boolean):Boolean {
        if(closed.get())return false
        return try {
            view.init(context,null)
            view.setMirror(self)
            view.setZOrderMediaOverlay(self)
            sinks[view]=track
            track.addSink(view)
            true
        } catch(e:RuntimeException) {
            CrashNet.recordFailure("Call video surface",e)
            if(view in sinks)detach(view) else runCatching{view.release()}
            false
        }
    }
    fun detach(view:SurfaceViewRenderer) {
        val track=sinks.remove(view) ?: return
        runCatching{track.removeSink(view)}.onFailure{CrashNet.recordFailure("Call video detach",it)}
        runCatching{view.release()}.onFailure{CrashNet.recordFailure("Call video release",it)}
    }
    private val closed=AtomicBoolean()
    private val collected=CompletableDeferred<Unit>()
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private val observer=object:PeerConnection.Observer {
        override fun onSignalingChange(s:PeerConnection.SignalingState){}
        override fun onIceConnectionChange(s:PeerConnection.IceConnectionState){}
        override fun onIceConnectionReceivingChange(b:Boolean){}
        override fun onIceGatheringChange(s:PeerConnection.IceGatheringState){
            if(s==PeerConnection.IceGatheringState.COMPLETE)collected.complete(Unit)
        }
        override fun onIceCandidate(c:IceCandidate){}
        override fun onIceCandidatesRemoved(c:Array<IceCandidate>){}
        override fun onAddStream(s:MediaStream){}
        override fun onRemoveStream(s:MediaStream){}
        override fun onDataChannel(d:DataChannel){}
        override fun onRenegotiationNeeded(){}
        override fun onConnectionChange(s:PeerConnection.PeerConnectionState){
            handler.post {if(!closed.get()) state(s)}
        }
        override fun onAddTrack(r:RtpReceiver,streams:Array<MediaStream>){
            if(closed.get())return
            val track=r.track() as? VideoTrack ?:return
            handler.post {if(!closed.get())onRemote(track)}
        }
    }

    fun open(){
        check(!closed.get() && peer==null)
        init(ctx)
        val builder=PeerConnectionFactory.builder()
        // Local emulators have no validated Internet connection. Use system
        // interface enumeration there, without disabling media encryption.
        if(labTest)builder.setOptions(PeerConnectionFactory.Options().apply{disableNetworkMonitor=true})
        if(video) {
            if(labTest) {
                builder.setVideoEncoderFactory(SoftwareVideoEncoderFactory()).setVideoDecoderFactory(SoftwareVideoDecoderFactory())
            } else {
                egl=EglBase.create()
                builder.setVideoEncoderFactory(DefaultVideoEncoderFactory(context,true,true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(context))
            }
        }
        val f=builder.createPeerConnectionFactory()
        factory=f
        val servers=if(labTest) emptyList() else listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        val cfg=PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN
            tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED
        }
        val pc=requireNotNull(f.createPeerConnection(cfg,observer))
        peer=pc
        val audio=f.createAudioSource(MediaConstraints())
        audioSource=audio
        val voice=f.createAudioTrack("mic",audio)
        mic=voice
        pc.addTrack(voice,listOf("stream"))
        if(labTest){
            pc.setAudioPlayout(false)
            if(!android.os.Build.FINGERPRINT.contains("generic") && !android.os.Build.HARDWARE.startsWith("ranchu")){
                pc.setAudioRecording(false)
            }
        }
        if(video){
            val source=f.createVideoSource(false)
            videoSource=source
            if(!labTest){
                val cameras:CameraEnumerator=if(Camera2Enumerator.isSupported(ctx))Camera2Enumerator(ctx) else Camera1Enumerator(true)
                val target=cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) } ?: cameras.deviceNames.first()
                val capture=requireNotNull(cameras.createCapturer(target,object:CameraVideoCapturer.CameraEventsHandler{
                    override fun onCameraError(s:String){observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraDisconnected(){observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraFreezed(s:String){observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraOpening(s:String){}
                    override fun onFirstFrameAvailable(){}
                    override fun onCameraClosed(){}
                }))
                cam=capture
                helper=SurfaceTextureHelper.create("ExwaCapture",context)
                capture.initialize(requireNotNull(helper),ctx.applicationContext,source.capturerObserver)
                capture.startCapture(640,480,24)
                capturing=true
            } else source.capturerObserver.onCapturerStarted(true)
            val track=f.createVideoTrack("camera",source)
            local=track
            pc.addTrack(track,listOf("stream"))
        }
    }

    private class Description: SdpObserver {
        val created=CompletableDeferred<SessionDescription>()
        val applied=CompletableDeferred<Unit>()
        override fun onCreateSuccess(s:SessionDescription){created.complete(s)}
        override fun onCreateFailure(error:String){created.completeExceptionally(IllegalStateException("Offer unavailable"))}
        override fun onSetSuccess(){applied.complete(Unit)}
        override fun onSetFailure(error:String){applied.completeExceptionally(IllegalStateException("Invalid call description"))}
    }

    suspend fun remote(answer:Boolean,sdp:String)=withTimeout(10000L) {
        val d=Description()
        requireNotNull(peer).setRemoteDescription(d,SessionDescription(
            if(answer)SessionDescription.Type.ANSWER else SessionDescription.Type.OFFER,sdp))
        d.applied.await()
    }
    suspend fun describe(answer:Boolean):String=withTimeout(15000L) {
        val pc=requireNotNull(peer)
        val d=Description()
        if(answer)pc.createAnswer(d,MediaConstraints()) else pc.createOffer(d,MediaConstraints())
        val sdp=d.created.await()
        ensureActive()
        check(!closed.get())
        pc.setLocalDescription(d,sdp)
        d.applied.await()
        withTimeoutOrNull(7000L){collected.await()}
        ensureActive()
        check(!closed.get())
        // Some Android network callbacks arrive just after COMPLETE.
        // Never send an empty offer or rely on the first network snapshot.
        var full=pc.localDescription.description
        for(attempt in 1..25) {
            if(full.contains("a=candidate:"))break
            delay(100)
            check(!closed.get())
            full=pc.localDescription.description
        }
        require(full.contains("a=candidate:"))
        full
    }

    fun muted(value:Boolean){
        if(closed.get())return
        val track=mic ?:return
        runCatching {check(track.setEnabled(!value))}.onFailure{
            CrashNet.recordFailure("Call microphone",it)
            observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)
        }
    }
    fun camera(value:Boolean){
        if(closed.get() || value==capturing)return
        val capture=cam ?: return
        runCatching {
            if(value)capture.startCapture(640,480,24)
            capturing=value
            local?.setEnabled(value)
            if(!value)capture.stopCapture()
        }.onFailure {
            CrashNet.recordFailure("Call camera",it)
            observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)
        }
    }
    fun flip(){
        if(closed.get())return
        runCatching{cam?.switchCamera(null)}.onFailure{
            app.orubus.exwa.engine.CrashNet.recordFailure("Camera switch",it)
            observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)
        }
    }
    fun close(){
        if(!closed.compareAndSet(false,true))return
        collected.cancel()
        // A delayed button callback must never touch a disposed JNI track.
        val videoTrack=local
        val audioTrack=mic
        local=null
        mic=null
        runCatching {audioTrack?.setEnabled(false)}
        runCatching {videoTrack?.setEnabled(false)}
        sinks.keys.toList().forEach(::detach)
        if(capturing)runCatching {cam?.stopCapture()}
        capturing=false
        runCatching {cam?.dispose()}
        runCatching {helper?.dispose()}
        runCatching {peer?.dispose()}
        runCatching {audioTrack?.dispose()}
        runCatching {videoTrack?.dispose()}
        runCatching {videoSource?.dispose()}
        runCatching {audioSource?.dispose()}
        runCatching {factory?.dispose()}
        runCatching {egl?.release()}
        peer=null
        helper=null
        cam=null
        videoSource=null
        audioSource=null
        factory=null
        egl=null
    }

    internal fun testFrame() {
        check(labTest)
        val b=JavaI420Buffer.allocate(320,240)
        val frame=VideoFrame(b,0,System.nanoTime())
        try {videoSource!!.capturerObserver.onFrameCaptured(frame)} finally {frame.release()}
    }
    internal suspend fun testInbound():Set<String> {
        check(labTest)
        val stats=CompletableDeferred<Set<String>>()
        requireNotNull(peer).getStats(RTCStatsCollectorCallback { report->
            stats.complete(report.statsMap.values.filter {it.type=="inbound-rtp" &&
                ((it.members["packetsReceived"] as? Number)?.toLong()?:0)>0}.map { it.members["kind"].toString() }.toSet())
        })
        return withTimeout(2000){stats.await()}
    }
}
