package app.orubus.exwa

import android.os.Bundle
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.Message
import app.orubus.exwa.ui.screens.STATUS_PRELOAD_BYTES
import app.orubus.exwa.ui.screens.preloadItem
import app.orubus.exwa.ui.screens.preloadBatchSize
import app.orubus.exwa.ui.screens.preloadPowerAllowed
import org.json.JSONObject

// Pure policy checks. Never change the device's opt-in or contact a media server.
internal fun statusPreloadChecks(out:Bundle){
    val now=172800000L
    val phone="12025550155@s.whatsapp.net"
    val lid="559988@lid"
    val links=mapOf(lid to phone)
    val meta=JSONObject().put("directPath","/test").put("mediaKey","fixture")
        .put("mimetype","image/jpeg")
    val post=Message("post","status@broadcast",false,now-1,"","status",
        sender="559988:2@lid",meta=meta.toString())
    check(preloadItem(post,now,emptySet())==post.copy(kind="image"))
    val clip=post.copy(meta=meta.put("mimetype","video/mp4").put("fileLength",STATUS_PRELOAD_BYTES).toString())
    check(preloadItem(clip,now,emptySet())==clip.copy(kind="video"))
    listOf(post.copy(viewOnce=true),post.copy(deleted=true),post.copy(fromMe=true),
        post.copy(ts=now-86400000L),post.copy(ts=now+1),post.copy(chatId=phone),
        post.copy(kind="image"),post.copy(meta="{}"),post.copy(sender=""),
        post.copy(meta=meta.put("fileLength",STATUS_PRELOAD_BYTES+1).toString()),
        post.copy(meta=meta.put("fileLength",20).put("mimetype","audio/ogg").toString())
    ).forEach{check(preloadItem(it,now,emptySet())==null)}
    for(key in listOf("locked","hidden","private","mutedStatus")){
        val options=ExwaPrefs.Options(JSONObject().put("$phone|$key",true).toString())
        val excluded=requireNotNull(options.privateAuthors("[]",forPreload=true){links})
        check(preloadItem(post,now,excluded)==null)
        if(key=="mutedStatus" || key=="private")check(options.privateAuthors("[]",links).orEmpty().isEmpty())
    }
    check(ExwaPrefs.Options().privateAuthors("broken",forPreload=true){links}==null)
    check(!preloadPowerAllowed(true,true,100))
    check(!preloadPowerAllowed(false,false,20))
    check(!preloadPowerAllowed(false,false,Int.MIN_VALUE))
    check(preloadPowerAllowed(false,true,15))
    check(preloadPowerAllowed(false,false,21))
    for(mobile in listOf(false,true)){
        fun batch(wifi:Boolean=false,cellular:Boolean=!wifi,unmetered:Boolean=wifi,
                  roaming:Boolean=false,saver:Boolean=false)=
            preloadBatchSize(mobile,wifi,cellular,unmetered,!roaming,saver)
        check(batch(wifi=true)==6)
        check(batch(wifi=true,unmetered=false)==0)
        check(batch(wifi=true,saver=true)==0)
        check(batch(wifi=true,cellular=true)==0)
        check(batch(cellular=false)==0)
        check(batch(roaming=true)==0 && batch(saver=true)==0)
        check(batch()==(if(mobile)3 else 0))
        check(batch(unmetered=true)==(if(mobile)3 else 0))
    }
    val a=post.copy(id="a",ts=now-3)
    val b=post.copy(id="b",ts=now-2)
    val c=post.copy(id="c",ts=now-1)
    val d=post.copy(id="d",ts=now,sender=phone)
    val feed=listOf(c,d,b,a)
    check(app.orubus.exwa.ui.screens.preloadOrder(feed,null)==listOf(d,a,b,c))
    check(app.orubus.exwa.ui.screens.preloadOrder(feed,app.orubus.exwa.ui.screens.StickerMedia.statusPrefix(a))==listOf(b,c,d))
    out.putString("statusPreload","passed")
}
