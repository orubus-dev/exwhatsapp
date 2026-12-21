package app.orubus.exwa

import android.content.Context
import app.orubus.exwa.call.*
import kotlinx.coroutines.*
import org.webrtc.PeerConnection
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** On the emulator overwrite each capture buffer with PCM before handing it
 * to WebRTC. The no-permission phone fixture has no capture module enabled. */
private fun tone(ctx:Context,ticks:AtomicInteger):org.webrtc.audio.JavaAudioDeviceModule =
    org.webrtc.audio.JavaAudioDeviceModule.builder(ctx)
        .setUseHardwareAcousticEchoCanceler(false)
        .setUseHardwareNoiseSuppressor(false)
        .setAudioBufferCallback{buffer,_,channels,rate,_,stamp->
            val samples=buffer.duplicate().order(java.nio.ByteOrder.nativeOrder())
            samples.clear()
            var i=0
            val period=(rate/400).coerceAtLeast(1)
            while(samples.remaining()>=2){
                val phase=(i++/channels.coerceAtLeast(1))%period
                samples.putShort((6000*kotlin.math.sin(2*Math.PI*phase/period)).toInt().toShort())
            }
            if(samples.hasRemaining())samples.put(0.toByte())
            ticks.incrementAndGet()
            stamp
        }.createAudioDeviceModule()

/** Two local RTC peers using host ICE candidates. No contacts or external calls. */
internal suspend fun peerCheck(ctx:Context,video:Boolean,silentDevice:Boolean=false)=withContext(Dispatchers.Main) {
    val connected=mutableSetOf<Int>()
    var failed=false
    val frames=AtomicInteger()
    val peers=(1..2).map {n->
        DirectPeer(ctx,video,true,{s->
            if(s==PeerConnection.PeerConnectionState.FAILED)failed=true
            if(s==PeerConnection.PeerConnectionState.CONNECTED)connected.add(n) else connected.remove(n)
        },{track->track.addSink {frames.incrementAndGet()}})
    }
    try {
        val ticks=peers.map{AtomicInteger()}
        peers.forEachIndexed{i,p->
            if(silentDevice)p.open() else p.open(testAudio={tone(it,ticks[i])})
        }
        for(peer in peers){
            // Fresh tracks start enabled. Repeating either state must be safe.
            peer.muted(false);peer.muted(false)
            peer.muted(true);peer.muted(true);peer.muted(false)
        }
        delay(100)
        check(!failed)
        val id="a".repeat(32)
        val a=peers.first()
        val b=peers.last()
        val signal=CallWire("offer",id,video)
        val wire=signal.encode()
        check(signal.invitation && !wire.contains("EXWA1.") && !wire.contains("candidate"))
        check(CallWire.decode(wire+"x")==null)
        val cancel=CallWire("end",id,video)
        check(CallWire.decode(cancel.encode(plainEnd=true))==cancel)
        check(CallWire.decode(CallWire("accept",id,video).encode())==null)
        check(CallWire.decode(wire)==signal)
        check(CallWire.decode(wire.take(55))==null)
        val data=JSONObject().put("kind","text").put("ts",80000L).put("body",wire).put("chatId","12@lid")
        check(CallWire.message(data,80100L)==signal)
        check(CallWire.message(data,170000L)==null)
        check(CallWire.message(data.put("fromMe",true),80100L)==null)
        check(CallWire.message(data.put("fromMe",false).put("chatId","1@g.us"),80100L)==null)
        val settings=app.orubus.exwa.data.ExwaPrefs(ctx)
        val live=data.put("chatId","12@lid").put("ts",System.currentTimeMillis()).put("id","offer-"+id+video)
        val nm=ctx.getSystemService(android.app.NotificationManager::class.java)
        val engine=app.orubus.exwa.notify.NotificationEngine
        val frame=JSONObject().put("event","message.new").put("data",live)
        try {
            engine.handle(frame,ctx,settings)
            delay(350)
            check(CallInbox.load(ctx)?.optString("call")==id)
            val alert=nm.activeNotifications.first{it.tag=="rtc-"+id}.notification
            check(alert.actions.any{it.title.toString()=="Review call"})
            check(alert.timeoutAfter in 1..75000)
            val offer=CallRecord("test","12@lid","12@lid",false,80000L,"offer",id,video)
            val reply=offer.copy(kind="answer",mine=true,timestamp=90000L)
            check(callHistory(listOf(offer,offer),160000L).single().meta.contains("missed"))
            check(callHistory(listOf(offer),81000L).single().meta.contains("ringing"))
            check(callHistory(listOf(offer,reply.copy(canonical="13@lid")),160000L).single().meta.contains("missed"))
            check(callHistory(listOf(offer,reply),160000L).single().meta.contains("answered"))
            check(callHistory(listOf(offer,reply.copy(kind="accept")),160000L).single().meta.contains("answered"))
            check(callHistory(listOf(offer,reply.copy(kind="accept",timestamp=180000L)),200000L).single().meta.contains("missed"))
            check(callHistory(listOf(offer,reply.copy(kind="decline")),160000L).single().meta.contains("declined"))
            check(nm.activeNotifications.none{it.tag==app.orubus.exwa.notify.MessageAlerts.threadTag(live.getString("chatId")) &&
                it.notification.extras.getStringArray("messagesSeen")?.contains(live.getString("id"))==true})
            live.put("body",CallWire("end",id,video).encode()).put("id","end-"+id+video)
            engine.handle(frame,ctx,settings)
            delay(350)
            check(nm.activeNotifications.none{it.tag=="rtc-"+id})
            check(CallInbox.load(ctx)?.optBoolean("ring")==false)
        } finally { CallInbox.dismiss(ctx,id) }
        val accept=CallWire("accept",id,video,a.describe(false))
        val legacy=accept.copy(kind="offer")
        check(CallWire.decode(legacy.encode())==legacy && !legacy.invitation)
        b.remote(false,requireNotNull(CallWire.decode(accept.encode())).sdp)
        val answer=CallWire("answer",id,video,b.describe(true))
        check(answer.sdp.contains("m=audio ") && accept.sdp.contains("m=audio "))
        a.remote(true,requireNotNull(CallWire.decode(answer.encode())).sdp)
        withTimeout(16000L){
            val expected=buildSet {
                if(!silentDevice)add("audio")
                if(video)add("video")
            }
            while(true) {
                if(video)peers.forEach {it.testFrame()}
                delay(100)
                if(connected.size==2 && (expected.isEmpty() || peers.all {it.testInbound().containsAll(expected)}) &&
                    (!video || frames.get()>1))break
            }
        }
        if(!silentDevice)check(ticks.all{it.get()>0})
        // Exercise a fresh ICE generation on a connected transport, without
        // tearing down the media tracks or relying on the old packet counters.
        val restart=CallWire("restart",id,video,a.describe(false,restart=true))
        fun ice(sdp:String)=sdp.lineSequence().first{it.startsWith("a=ice-ufrag:")}
        check(ice(restart.sdp)!=ice(accept.sdp))
        b.remote(false,requireNotNull(CallWire.decode(restart.encode())).sdp)
        val resume=CallWire("resume",id,video,b.describe(true,restart=true))
        check(ice(resume.sdp)!=ice(answer.sdp))
        a.remote(true,requireNotNull(CallWire.decode(resume.encode())).sdp)
        val before=peers.map{it.testPackets()}
        withTimeout(15000L){
            while(true){
                if(video)peers.forEach{it.testFrame()}
                delay(150)
                if(connected.size==2 && peers.indices.all{i->
                    val current=peers[i].testPackets()
                    fun growing(kind:String)=(current[kind] ?:0L)>(before[i][kind] ?:0L)
                    (silentDevice || growing("audio")) && (!video || growing("video"))
                })break
            }
        }
        a.muted(true);a.muted(false)
        if(video){a.camera(false);a.camera(true)}
    } finally {peers.forEach{it.close();it.close()}}
}
