package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.*
import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.DigestOutputStream
import java.security.MessageDigest

internal fun canForward(m:Message) = !m.viewOnce && !m.deleted && when(m.kind) {
    "text" -> m.body.isNotBlank()
    "image","video","sticker","document","ptt","audio" -> true
    else -> false
}

private fun metadata(m:Message) = runCatching { JSONObject(m.meta) }.getOrElse { JSONObject() }
private fun JSONObject.field(key:String) = if(isNull(key)) "" else optString(key)

private fun attachmentName(meta:JSONObject,m:Message):String {
    val raw=meta.field("fileName").ifBlank{meta.field("name")}.ifBlank{
        if(m.kind=="document" && meta.field("caption").isBlank() && '\n' !in m.body)m.body else ""
    }
    val name=raw.substringAfterLast('/').substringAfterLast('\\')
        .filterNot(Char::isISOControl).trim().ifBlank{"Attachment"}
    if(name.length<=128)return name
    val extension=name.substringAfterLast('.', "").takeIf{it.length in 1..16}?.let{".$it"}.orEmpty()
    return name.take(128-extension.length).dropLastWhile(Char::isHighSurrogate)+extension
}

// Only reconstruct transport fields. Never copy a source key, sender, quote, path or recipient.
internal fun forwardPayload(m:Message):JSONObject {
    require(canForward(m))
    if(m.kind=="text")return JSONObject().put("text",m.body)
    val meta=metadata(m)
    val kind=if(m.kind=="ptt")"voice" else m.kind
    val caption=when(kind){
        "document"->meta.field("caption")
        "image","video"->m.body
        else->""
    }
    require(caption.codePointCount(0,caption.length)<=4096)
    val mime=meta.field("mimetype").ifBlank{meta.field("mime")}.trim()
        .takeIf{it.length in 1..100 && '/' in it && it.none(Char::isISOControl)}
        ?:when(kind){
            "image"->"image/jpeg"
            "video"->"video/mp4"
            "sticker"->"image/webp"
            "voice"->"audio/ogg; codecs=opus"
            "audio"->"audio/ogg"
            else->"application/octet-stream"
        }
    return JSONObject().put("kind",kind).put("mime",mime).put("name",attachmentName(meta,m))
        .put("text",caption).put("seconds",meta.optInt("seconds").coerceIn(0,86400)).apply{
            if(kind=="image" || kind=="document"){
                if(chatThumbnail(m,meta)!=null)put("thumbnail",meta.field("thumbnail"))
                if(kind=="image")for(field in listOf("width","height")){
                    meta.optInt(field).takeIf{it in 1..65535}?.let{put(field,it)}
                }
            }
        }
}

internal fun forwardSummary(m:Message):String {
    if(!canForward(m))return "Message unavailable"
    val meta=metadata(m)
    val type=when(m.kind){
        "document"->attachmentName(meta,m)
        "image"->"Photo"
        "video"->"Video"
        "ptt"->"Voice message"
        "audio"->"Audio"
        "sticker"->"Sticker"
        else->return m.body
    }
    val detail=when(m.kind){
        "document"->meta.field("caption")
        "image","video"->m.body
        "ptt","audio"->meta.optLong("seconds").takeIf{it in 1..86400}?.let{clipClock(it*1000)}.orEmpty()
        else->""
    }
    return if(detail.isBlank())type else "$type · $detail"
}

@Composable
internal fun ForwardPreview(m:Message){
    val preview=remember(m){forwardSummary(m)}
    val thumbnail=remember(m){chatThumbnail(m,metadata(m))}
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        if(thumbnail!=null)coil.compose.AsyncImage(thumbnail,null,Modifier.size(42.dp).clip(MaterialTheme.shapes.small),contentScale=ContentScale.Crop)
        else Icon(when(m.kind){
            "image"->Icons.Filled.Photo
            "video"->Icons.Filled.Videocam
            "ptt"->Icons.Filled.Mic
            "audio"->Icons.Filled.Audiotrack
            "document"->Icons.Filled.Description
            "sticker"->Icons.Filled.StickyNote2
            else->Icons.Filled.ChatBubbleOutline
        },null,Modifier.size(24.dp),tint=MaterialTheme.colorScheme.primary)
        Text(preview,Modifier.weight(1f).padding(start=9.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
            style=MaterialTheme.typography.bodyMedium)
    }
}

internal data class ForwardJob(val item:Int,val target:String)
internal fun forwardJobs(items:Int,targets:List<String>):List<ForwardJob>{
    require(items>0 && targets.isNotEmpty())
    val unique=targets.distinct()
    return (0 until items).flatMap{i->unique.map{ForwardJob(i,it)}}
}

/** Each success removes exactly one (message, recipient) pair from the retry list. */
internal suspend fun failedForwards(jobs:List<ForwardJob>,enqueue:suspend (ForwardJob)->Unit):List<ForwardJob>{
    val failed=mutableListOf<ForwardJob>()
    for(job in jobs){
        currentCoroutineContext().ensureActive()
        try{enqueue(job)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){failed.add(job)}
    }
    return failed
}

private suspend fun copyAttachment(from:File,to:File,payload:JSONObject){
    val digest=MessageDigest.getInstance("SHA-256")
    val length=from.length()
    require(length>0)
    Uploads.checkRoom(to,length)
    from.inputStream().use{input->
        DigestOutputStream(to.outputStream(),digest).use{out->
            val bytes=ByteArray(65536)
            while(true){
                currentCoroutineContext().ensureActive()
                val n=input.read(bytes)
                if(n<0)break
                out.write(bytes,0,n)
            }
        }
    }
    check(length==to.length())
    payload.put("stagedHash",java.math.BigInteger(1,digest.digest()).toString(16).padStart(64,'0'))
}

// Resolve the source and prepare incompatible videos once per message, irrespective of audience size.
// Every delivery owns a separate file so a completed outbox item cannot erase another's attachment.
private class ForwardSource(val metadata:JSONObject,val file:File?,val temporary:Boolean):Closeable {
    override fun close(){if(temporary)file?.delete()}
    suspend fun enqueue(ctx:Context,to:String,last:Boolean){
        val payload=JSONObject(metadata.toString()).put("to",to)
        if(file==null){
            withContext(NonCancellable){Outbox.enqueue(ctx,"messages.send",payload)}
            return
        }
        val staged=Uploads.fresh(ctx,payload)
        var queued=false
        try{
            if(temporary && last && file.renameTo(staged)){
                if(!payload.has("stagedHash"))payload.put("stagedHash",StickerPack.fileId(staged))
            }else copyAttachment(file,staged,payload)
            Uploads.checkRoom(staged,staged.length())
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable){
                Outbox.enqueue(ctx,"messages.media",payload)
                queued=true
            }
        }finally{if(!queued)staged.delete()}
    }
}

internal suspend fun forwardSticker(ctx:Context,file:File,to:String){
    val data=JSONObject().put("kind","sticker").put("mime","image/webp").put("text","")
    ForwardSource(data,file,false).enqueue(ctx,to,false)
}

private suspend fun prepareForward(ctx:Context,m:Message):ForwardSource {
    val payload=forwardPayload(m)
    if(m.kind=="text")return ForwardSource(payload,null,false)
    val file=StickerMedia.mediaFile(ctx,m)
    val jpeg=m.kind=="image" && file.inputStream().use{it.read()==255 && it.read()==216 && it.read()==255}
    if(jpeg)payload.put("mime","image/jpeg")
    if(m.kind!="video" && (m.kind!="image" || jpeg))return ForwardSource(payload,file,false)
    val temp=tempExport(ctx,if(m.kind=="video")".mp4" else ".jpg")
    try{
        if(m.kind=="video"){
            copyAttachment(file,temp,payload)
            VideoUpload.prepare(ctx,temp,payload,true)
        }else{
            val image=readPhoto(ctx,Uri.fromFile(file),3072)
            try{
                temp.outputStream().use{check(image.compress(Bitmap.CompressFormat.JPEG,96,it))}
                payload.put("mime","image/jpeg").put("width",image.width).put("height",image.height)
            }finally{image.recycle()}
        }
        return ForwardSource(payload,temp,true)
    }catch(failure:Throwable){temp.delete();throw failure}
}

@Composable
internal fun ForwardMessage(m:Message,close:()->Unit)=ForwardMessages(listOf(m),close)

@Composable
internal fun ForwardMessages(messages:List<Message>,close:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    var total by remember{mutableIntStateOf(0)}
    var completed by remember{mutableIntStateOf(0)}
    var remaining by remember{mutableStateOf(emptyList<ForwardJob>())}
    var status by remember{mutableStateOf<StatusSeed?>(null)}
    status?.let{seed->
        val prefs=remember{ExwaPrefs(ctx)}
        MediaWindow(close){StatusComposer(close,prefs,seed)}
        return
    }
    val item=messages.singleOrNull()
    val toStatus:(()->Unit)?=if(item==null || item.kind !in setOf("text","image","video","ptt"))null else {{
        if(!busy){
            busy=true
            scope.launch{
                try{
                    val kind=if(item.kind=="ptt")"audio" else item.kind
                    val file=if(kind=="text")null else withContext(Dispatchers.IO){StickerMedia.mediaFile(ctx,item)}
                    status=prepareReshare(ctx,item,kind,file).copy(source=null,initialText=item.body)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ctx.notice("Couldn’t prepare this message for status.")}
                finally{busy=false}
            }
        }
    }}
    if(messages.isEmpty() || !messages.all(::canForward)){
        LaunchedEffect(Unit){ctx.notice("These messages can’t be forwarded.");close()}
        return
    }
    fun submit(jobs:List<ForwardJob>){
        if(busy)return
        busy=true
        scope.launch{
            val failed=mutableListOf<ForwardJob>()
            try{
                for((index,items) in jobs.groupBy{it.item}){
                    failed+=withContext(Dispatchers.IO){
                        val source=try{prepareForward(ctx,messages[index])}
                            catch(e:CancellationException){throw e}
                            catch(_:Exception){return@withContext items}
                        source.use{
                            failedForwards(items){job->
                                source.enqueue(ctx,job.target,job==items.last())
                                withContext(Dispatchers.Main.immediate){completed++}
                            }
                        }
                    }
                }
                remaining=failed
                if(failed.isEmpty()){ctx.notice("Added to outbox");close()}
            }finally{busy=false}
        }
    }
    when{
        busy->AlertDialog(onDismissRequest={},confirmButton={},title={Text("Preparing $completed of $total")},
            text={LinearProgressIndicator(Modifier.fillMaxWidth())})
        remaining.isNotEmpty()->AlertDialog(onDismissRequest=close,title={Text("Queued $completed of $total")},
            text={Text("Couldn’t queue "+remaining.size+" for "+remaining.map{it.target}.distinct().size+
                " chat(s). Check your connection and storage. Retrying skips items already queued.")},
            confirmButton={TextButton(onClick={submit(remaining)}){Text("Retry failed")}},
            dismissButton={TextButton(onClick=close){Text("Close")}})
        else->Audience(close,messages=messages,toStatus=toStatus){ids->
            val jobs=forwardJobs(messages.size,ids)
            total=jobs.size
            submit(jobs)
        }
    }
}

@Composable
internal fun ForwardStickers(files:List<File>,cancel:()->Unit,done:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val chosen=remember{files.toList()}
    var busy by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf(emptyList<ForwardJob>())}
    fun send(jobs:List<ForwardJob>){
        if(busy)return
        busy=true
        scope.launch{
            try{
                pending=withContext(Dispatchers.IO){
                    failedForwards(jobs){job->forwardSticker(ctx,chosen[job.item],job.target)}
                }
                if(pending.isEmpty()){ctx.notice("Added to outbox");done()}
            }finally{busy=false}
        }
    }
    when{
        busy->AlertDialog(onDismissRequest={},confirmButton={},text={LinearProgressIndicator()})
        pending.isNotEmpty()->AlertDialog(onDismissRequest=done,title={Text("Some stickers weren’t queued")},
            text={Text("Retry only the "+pending.size+" items that failed?")},
            confirmButton={TextButton(onClick={send(pending)}){Text("Retry failed")}},
            dismissButton={TextButton(onClick=done){Text("Close")}})
        else->Audience(cancel,"Send "+chosen.size+" sticker(s)"){send(forwardJobs(chosen.size,it))}
    }
}

@Composable
internal fun ReviewIncomingShare(share:app.orubus.exwa.IncomingShare,prefs:ExwaPrefs,close:()->Unit){
    val context=LocalContext.current
    if(share.streams.isNotEmpty() && share.streams.all{it.authority?.substringAfterLast('@')?.startsWith("com.whatsapp.")==true}){
        var checked by remember(share){mutableStateOf(false)}
        var candidate by remember(share){mutableStateOf<Uri?>(null)}
        LaunchedEffect(share){
            candidate=withContext(Dispatchers.IO){
                share.streams.take(512).firstOrNull{uri->
                    val name=displayFile(context,uri)
                    name.startsWith("WhatsApp Chat with ",true) || name.endsWith(".zip",true) ||
                        name.endsWith(".txt",true) || runCatching{context.contentResolver.getType(uri)}.getOrNull() in setOf("text/plain","application/zip")
                }
            }
            checked=true
        }
        if(!checked)return
        val source=candidate
        if(source!=null){
            var ordinary by remember{mutableStateOf(false)}
            var local by remember{mutableStateOf(false)}
            if(!ordinary){
                if(local)LocalHistory(source,prefs,share.streams-source,close)
                else AlertDialog(onDismissRequest=close,title={Text("WhatsApp file")},
                    text={Text("Import an exported conversation with available media, or review this file as an attachment.")},
                    confirmButton={TextButton(onClick={local=true}){Text("Import locally")}},
                    dismissButton={TextButton(onClick={ordinary=true}){Text("Review file")}})
                return
            }
        }
    }
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    var failed by remember{mutableStateOf(emptyList<ForwardJob>())}
    var status by remember{mutableStateOf<StatusSeed?>(null)}
    val types by produceState<List<String>?>(null,share){
        value=withContext(Dispatchers.IO){
            share.streams.map{runCatching{ctx.contentResolver.getType(it)}.getOrNull().orEmpty()}
        }
    }
    val summary=buildList{
        add("Account "+app.orubus.exwa.Accounts.slot)
        if(share.streams.isNotEmpty())add(share.streams.size.toString()+" attachment(s)")
        if(share.text.isNotBlank())add(share.text)
    }.joinToString(" · ")
    val offerStatus:(()->Unit)?=if(types?.all{it.startsWith("image/") || it.startsWith("video/")}==true) {{
        status=StatusSeed(if(share.streams.isEmpty())"text" else "media",initialText=share.text,
            uri=share.streams.firstOrNull(),extraUris=share.streams.drop(1))
    }} else null
    fun send(jobs:List<ForwardJob>){
        if(busy)return
        busy=true
        scope.launch{
            try{
                failed=withContext(Dispatchers.IO){
                    jobs.groupBy{it.item}.flatMap{(i,targets)->
                        val source=try{
                            if(share.streams.isEmpty()) ForwardSource(JSONObject().put("text",share.text),null,false)
                            else{
                                val meta=Uploads.stage(ctx,share.streams[i],if(i==0)share.text else "",hd=true)
                                ForwardSource(meta,requireNotNull(Outbox.file(ctx,meta)),true)
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){return@flatMap targets}
                        source.use{failedForwards(targets){job->source.enqueue(ctx,job.target,job==targets.last())}}
                    }
                }
                if(failed.isEmpty()){ctx.notice("Added to outbox");close()}
            }finally{busy=false}
        }
    }
    val seed=status
    when{
        seed!=null->MediaWindow(close){StatusComposer(close,prefs,seed)}
        busy->AlertDialog(onDismissRequest={},title={Text("Preparing attachments")},text={LinearProgressIndicator()},confirmButton={})
        failed.isNotEmpty()->AlertDialog(onDismissRequest=close,title={Text("Couldn’t queue "+failed.size+" item(s)")},
            text={Text("Check file access and available storage. Only failed items will be retried.")},
            confirmButton={TextButton({send(failed)}){Text("Retry")}},dismissButton={TextButton(close){Text("Close")}})
        else->Audience(close,summary,toStatus=offerStatus){ids->send(forwardJobs(share.streams.size.coerceAtLeast(1),ids))}
    }
}
