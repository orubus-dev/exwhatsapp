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
    var profile=CameraQuality.HD
        private set
    fun selectProfile(value:CameraQuality){
        if(profile==value)return
        if(capturing)cam?.changeCaptureFormat(value.width,value.height,if(value.motion)30 else 24)
        profile=value
    }
    private var helper:SurfaceTextureHelper?=null
    private var egl:EglBase?=null
    private val context get()=requireNotNull(egl).eglBaseContext
    private val sinks=mutableMapOf<CallTexture,VideoTrack>()
    @Volatile private var capturing=false

    // Dialog disposal and the peer's DisposableEffect have independent lifetimes.
    // Drain sinks before disposing JNI tracks or releasing their shared EGL context.
    fun attach(view:CallTexture,track:VideoTrack,self:Boolean):Boolean {
        if(closed.get())return false
        return try {
            view.attach(context,self)
            sinks[view]=track
            track.addSink(view.renderer)
            true
        } catch(e:RuntimeException) {
            CrashNet.recordFailure("Call video surface",e)
            if(view in sinks)detach(view) else runCatching{view.release()}
            false
        }
    }
    fun detach(view:CallTexture) {
        val track=sinks.remove(view) ?: return
        runCatching{track.removeSink(view.renderer)}.onFailure{CrashNet.recordFailure("Call video detach",it)}
        runCatching{view.release()}.onFailure{CrashNet.recordFailure("Call video release",it)}
    }
    private val closed=AtomicBoolean()
    @Volatile private var collected=CompletableDeferred<Unit>()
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

    private var data:DataChannel?=null
    private val ready=CompletableDeferred<Unit>()
    suspend fun awaitChannel()=withTimeout(17000){ready.await()}
    fun sendEvent(json:String):Boolean = data?.send(DataChannel.Buffer(
        java.nio.ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8)),false))==true

    fun open(relays:List<PeerConnection.IceServer>?=null,channelName:String?=null,receiveOnly:Boolean=false,
             event:(String)->Unit={},
             testAudio:((Context)->org.webrtc.audio.JavaAudioDeviceModule)?=null){
        if(testAudio!=null)require(labTest && relays==null &&
            (android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu")))
        require((channelName==null)==(relays==null))
        if(relays!=null)require(relays.isNotEmpty() && !video)
        check(!closed.get() && peer==null)
        init(ctx)
        val builder=PeerConnectionFactory.builder()
        // Local emulators have no validated Internet connection. Use system
        // interface enumeration there, without disabling media encryption.
        if(labTest && relays==null)builder.setOptions(PeerConnectionFactory.Options().apply{disableNetworkMonitor=true})
        if(video) {
            if(labTest) {
                builder.setVideoEncoderFactory(SoftwareVideoEncoderFactory()).setVideoDecoderFactory(SoftwareVideoDecoderFactory())
            } else {
                egl=EglBase.create()
                builder.setVideoEncoderFactory(DefaultVideoEncoderFactory(context,true,true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(context))
            }
        }
        val module=testAudio?.invoke(ctx)
        val f=try{
            if(module!=null)builder.setAudioDeviceModule(module)
            builder.createPeerConnectionFactory()
        }finally{module?.release()}
        factory=f
        val servers=relays ?: if(labTest) emptyList() else listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        val cfg=PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN
            if(relays==null)tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED
            else iceTransportsType=PeerConnection.IceTransportsType.RELAY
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
            if(testAudio==null)pc.setAudioRecording(false)
        }
        if(receiveOnly){
            check(channelName!=null)
            pc.setAudioRecording(false)
            voice.setEnabled(false)
        }
        if(channelName!=null){
            if(labTest){pc.setAudioRecording(false);voice.setEnabled(false)}
            val channel=requireNotNull(pc.createDataChannel(channelName,DataChannel.Init()))
            data=channel
            channel.registerObserver(object:DataChannel.Observer{
                override fun onBufferedAmountChange(previousAmount:Long){}
                override fun onStateChange(){
                    handler.post {
                        if(!closed.get())when(channel.state()){
                            DataChannel.State.OPEN->ready.complete(Unit)
                            DataChannel.State.CLOSED->observer.onConnectionChange(PeerConnection.PeerConnectionState.CLOSED)
                            else->Unit
                        }
                    }
                }
                override fun onMessage(buffer:DataChannel.Buffer){
                    if(closed.get() || buffer.binary || buffer.data.remaining() !in 1..262144)return
                    val message=Charsets.UTF_8.decode(buffer.data).toString()
                    handler.post {if(!closed.get())event(message)}
                }
            })
        }
        if(video){
            val source=f.createVideoSource(false)
            videoSource=source
            if(!labTest){
                val cameras:CameraEnumerator=if(Camera2Enumerator.isSupported(ctx))Camera2Enumerator(ctx) else Camera1Enumerator(true)
                val target=cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) } ?: cameras.deviceNames.first()
                val capture=requireNotNull(cameras.createCapturer(target,object:CameraVideoCapturer.CameraEventsHandler{
                    override fun onCameraError(s:String){observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraDisconnected(){if(capturing)observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraFreezed(s:String){if(capturing)observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)}
                    override fun onCameraOpening(s:String){}
                    override fun onFirstFrameAvailable(){}
                    override fun onCameraClosed(){}
                }))
                cam=capture
                helper=SurfaceTextureHelper.create("ExwaCapture",context)
                capture.initialize(requireNotNull(helper),ctx.applicationContext,source.capturerObserver)
                capture.startCapture(profile.width,profile.height,if(profile.motion)30 else 24)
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
    suspend fun describe(answer:Boolean,restart:Boolean=false):String=withTimeout(15000L) {
        val pc=requireNotNull(peer)
        if(restart){
            // A restart is negotiated on the same authenticated media session.
            // Never reuse the initial gather completion for a new ICE generation.
            check(data==null && pc.localDescription!=null && pc.remoteDescription!=null)
            collected=CompletableDeferred()
            if(!answer)pc.restartIce()
        }
        val d=Description()
        if(answer)pc.createAnswer(d,MediaConstraints()) else pc.createOffer(d,MediaConstraints())
        val sdp=d.created.await()
        ensureActive()
        check(!closed.get())
        pc.setLocalDescription(d,sdp)
        d.applied.await()
        // The voice relay accepts the initial offer. Relay candidates are
        // gathered locally after setLocalDescription and never uploaded.
        if(data!=null)return@withTimeout sdp.description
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
        // This WebRTC build returns false when the requested state already
        // matches. Verify the final state instead of treating a no-op as loss.
        runCatching {
            if(track.enabled()!= !value)track.setEnabled(!value)
            check(track.enabled()== !value)
        }.onFailure{
            CrashNet.recordFailure("Call microphone",it)
            observer.onConnectionChange(PeerConnection.PeerConnectionState.FAILED)
        }
    }
    fun camera(value:Boolean){
        if(closed.get() || value==capturing)return
        val capture=cam ?: return
        runCatching {
            if(value)capture.startCapture(profile.width,profile.height,if(profile.motion)30 else 24)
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
        ready.cancel()
        data?.let{channel->
            runCatching{channel.unregisterObserver()}
            runCatching{channel.close()}
            runCatching{channel.dispose()}
        }
        data=null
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
    internal suspend fun receivedEnergy():Double {
        val stats=CompletableDeferred<Double>()
        requireNotNull(peer).getStats(RTCStatsCollectorCallback { report->
            stats.complete(report.statsMap.values.filter{it.type=="inbound-rtp" && it.members["kind"]=="audio"}
                .sumOf{(it.members["totalAudioEnergy"] as? Number)?.toDouble() ?: 0.0})
        })
        return withTimeout(2000){stats.await()}
    }
    internal suspend fun testInbound():Set<String> = testPackets().filterValues {it>0L}.keys
    internal suspend fun testPackets():Map<String,Long> {
        check(labTest)
        val stats=CompletableDeferred<Map<String,Long>>()
        requireNotNull(peer).getStats(RTCStatsCollectorCallback { report->
            stats.complete(report.statsMap.values.filter{it.type=="inbound-rtp"}
                .groupBy{it.members["kind"].toString()}.mapValues{(_,tracks)->
                    tracks.sumOf{(it.members["packetsReceived"] as? Number)?.toLong() ?:0L}
                })
        })
        return withTimeout(2000){stats.await()}
    }
}
