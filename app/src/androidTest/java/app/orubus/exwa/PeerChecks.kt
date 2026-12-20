package app.orubus.exwa

import android.content.Context
import app.orubus.exwa.call.*
import kotlinx.coroutines.*
import org.webrtc.PeerConnection
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** Two real local RTC peers using the offline emulator's silent audio source,
 * generated video frames and host ICE candidates. No contacts or network calls. */
internal suspend fun peerCheck(ctx:Context,video:Boolean,silentDevice:Boolean=false)=withContext(Dispatchers.Main) {
    val connected=mutableSetOf<Int>()
    val frames=AtomicInteger()
    val peers=(1..2).map {n->
        DirectPeer(ctx,video,true,{s->
            if(s==PeerConnection.PeerConnectionState.CONNECTED)connected.add(n)
        },{track->track.addSink {frames.incrementAndGet()}})
    }
    try {
        peers.forEach {it.open()}
        val id="a".repeat(32)
        val a=peers.first()
        val b=peers.last()
        val signal=CallWire("offer",id,video,a.describe(false))
        val wire=signal.encode()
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
            check(nm.activeNotifications.any{it.tag=="rtc-"+id})
            check(nm.activeNotifications.none{it.tag=="msg-"+live.getString("id")})
            live.put("body",CallWire("end",id,video).encode()).put("id","end-"+id+video)
            engine.handle(frame,ctx,settings)
            delay(350)
            check(nm.activeNotifications.none{it.tag=="rtc-"+id})
            check(CallInbox.load(ctx)?.optBoolean("ring")==false)
        } finally { CallInbox.dismiss(ctx,id) }
        b.remote(false,signal.sdp)
        val answer=CallWire("answer",id,video,b.describe(true))
        check(answer.sdp.contains("m=audio ") && signal.sdp.contains("m=audio "))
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
        a.muted(true);a.muted(false)
        if(video){a.camera(false);a.camera(true)}
    } finally {peers.forEach{it.close();it.close()}}
}
