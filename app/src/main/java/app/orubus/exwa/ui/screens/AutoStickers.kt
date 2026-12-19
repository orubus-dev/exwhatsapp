package app.orubus.exwa.ui.screens

import android.content.Context
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal fun maySaveSticker(m:Message,o:ExwaPrefs.Options,vault:String):Boolean =
    !m.fromMe && !m.viewOnce && !m.deleted && m.kind=="sticker" &&
        (m.chatId.endsWith("@lid") || m.chatId.endsWith("@s.whatsapp.net") || m.chatId.endsWith("@g.us")) &&
        o.on("autoStickers",default=true) && !o.concealed(m.chatId) && !o.on("private",m.chatId) &&
        !vault.contains(m.chatId) && runCatching{JSONObject(m.meta).optLong("expiration",0L)==0L}.getOrDefault(false)

internal suspend fun collectStickers(ctx:Context)=withContext(Dispatchers.IO){
    val prefs=ExwaPrefs(ctx)
    val db=HistoryReader(ctx)
    suspend fun ingest(id:String?){
        val options=prefs.options.first()
        if(!options.on("autoStickers",default=true))return
        val hidden=prefs.vaultChats.first()
        for(m in db.incomingStickers(id)){
            ensureActive()
            if(!maySaveSticker(m,options,hidden))continue
            try{
                val meta=JSONObject(m.meta)
                val cached=localMedia(ctx,meta.optString("localPath"))
                val source=cached ?: if(id!=null) StickerMedia.mediaFile(ctx,m) else continue
                val fresh=if(id==null)m else db.incomingStickers(m.id).firstOrNull()?:continue
                if(!maySaveSticker(fresh,prefs.options.first(),prefs.vaultChats.first()))continue
                StickerPack.importFile(folder(ctx),source,meta.optString("digest"))
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ /* A later media.ready or restart can retry the file. */ }
        }
    }
    var lastScan=0L
    CoreBus.events.mapNotNull{event->
        val data=event.optJSONObject("data")
        when(event.optString("event")){
            "message.new"-> data?.takeIf{it.optString("kind")=="sticker" && !it.optBoolean("fromMe")}?.optString("id")
            "media.ready"->data?.optString("id")
            "history.progress"->""
            else->null
        }
    }.buffer(128).onStart{emit("")}.collect{key->
        try{
            if(key.isBlank()){
                val now=android.os.SystemClock.elapsedRealtime()
                if(lastScan>0L && now-lastScan<30000)return@collect
                lastScan=now
            }
            ingest(key.ifEmpty{null})
        }catch(e:CancellationException){throw e}
        catch(_:Exception){ /* The database may still be opening during startup. */ }
    }
}
