package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.orubus.exwa.data.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class PendingDraft(val owner:String,val seed:StatusSeed,val privacy:StatusPrivacy,
    val targets:List<String>,val items:List<Uri?>,val captions:Map<Uri,String>,val hd:Boolean,
    val card:Bitmap?,val audio:OpusNote.Clip?,val content:String,val draft:String?)

// Hold only application context while Android grants are being copied. One
// reader preserves tap order across albums, camera shots and individual sends.
internal object StatusStaging{
    val preparing=MutableStateFlow(0)
    private val requests=Channel<Pair<Context,PendingDraft>>(Channel.UNLIMITED)
    init{
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch{
            for((ctx,batch) in requests){
                val prefs=ExwaPrefs(ctx)
                try{
                    for(uri in batch.items){
                        try{
                            stage(ctx,prefs,batch,uri)
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){
                            withContext(Dispatchers.Main){ctx.notice("Couldn’t prepare a status. Check file access, format and storage.")}
                        }finally{preparing.update{it-1}}
                    }
                }finally{batch.seed.file?.delete()}
            }
        }
    }
    fun submit(ctx:Context,batch:PendingDraft):Boolean{
        if(batch.items.isEmpty())return false
        preparing.update{it+batch.items.size}
        if(requests.trySend(ctx to batch).isSuccess)return true
        preparing.update{it-batch.items.size}
        return false
    }
    private suspend fun stage(ctx:Context,prefs:ExwaPrefs,b:PendingDraft,picked:Uri?){
        var file:File?=null
        var card:Uri?=null
        try{
            check(statusOwner(prefs.phone.first())==b.owner && prefs.linked.first())
            val uri=b.card?.let{writeCard(ctx,it).also{u->card=u}}?:picked
            val post=when{
                b.audio!=null->JSONObject().put("kind","voice").put("mime","audio/ogg; codecs=opus")
                    .put("seconds",b.audio.seconds).also{p->
                        val out=Uploads.fresh(ctx,p)
                        file=out
                        out.writeBytes(b.audio.data)
                    }
                uri!=null->Uploads.stage(ctx,uri,b.captions[uri].orEmpty(),hd=b.hd)
                else->JSONObject().put("kind","text").put("text",b.content)
            }
            file=Outbox.file(ctx,post)
            post.put("audience",JSONArray(b.targets)).put("_privacy",b.privacy.encode())
            b.seed.source?.let{post.put("_source",it.storyKey())}
            check(statusOwner(prefs.phone.first())==b.owner && prefs.linked.first())
            StatusQueue(ctx).use{it.enqueue(b.owner,post)}
            file=null
            b.draft?.let{runCatching{prefs.clearSubmittedDraft(it)}}
        }finally{
            file?.delete()
            card?.let{runCatching{ctx.contentResolver.delete(it,null,null)}}
        }
    }
}

@Composable
internal fun PendingStatuses(prefs:ExwaPrefs,refresh:()->Unit){
    val ctx=LocalContext.current
    val phone by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val owner=statusOwner(phone)
    val staging by StatusStaging.preparing.collectAsStateWithLifecycle()
    var rows by remember(owner){mutableStateOf(emptyList<StatusQueue.Item>())}
    val scope=rememberCoroutineScope()
    var expanded by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf<StatusQueue.Item?>(null)}
    val notify by rememberUpdatedState(refresh)
    LaunchedEffect(owner,staging){
        if(owner.isEmpty())return@LaunchedEffect
        while(isActive){
            try{
                val fresh=withContext(Dispatchers.IO){StatusQueue(ctx).use{it.list(owner)}}
                if(rows.any{old->fresh.none{it.id==old.id}})notify()
                rows=fresh
                if(fresh.isEmpty())expanded=false
            }catch(e:CancellationException){throw e}
            catch(_:Exception){delay(1000)}
            delay(if(rows.isEmpty() && staging==0)2500L else 350L)
        }
    }
    if(rows.isEmpty() && staging==0)return
    val failed=rows.count{it.state=="failed" || it.state=="unconfirmed"}
    val sending=rows.any{it.state=="sending"}
    fun act(item:StatusQueue.Item,retry:Boolean){
        scope.launch{
            val ok=withContext(Dispatchers.IO){runCatching{StatusQueue(ctx).use{db->
                if(retry)db.retry(item) else db.cancel(item)
            }}.getOrDefault(false)}
            if(!ok)ctx.notice("This post has already changed.")
        }
    }
    Row(Modifier.fillMaxWidth().clickable(enabled=rows.isNotEmpty()){expanded=true}
        .padding(horizontal=16.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        if(sending || staging>0)CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
        Text(when{
            failed>0->"Status queue · "+failed+" need attention"
            sending->"Sending status · "+(rows.size+staging)+" pending"
            staging>0->"Preparing · "+(rows.size+staging)+" pending"
            else->"Waiting to send · "+rows.size
        },Modifier.weight(1f).padding(start=8.dp),fontSize=14.sp)
        if(rows.isNotEmpty())Text("Manage",fontSize=14.sp,color=MaterialTheme.colorScheme.primary)
    }
    if(expanded)AlertDialog(onDismissRequest={expanded=false},title={Text("Status queue")},text={
        LazyColumn(Modifier.heightIn(max=400.dp)){
            itemsIndexed(rows,key={_,item->item.id}){i,item->
                val data=remember(item.id){JSONObject(item.payload)}
                val title=when(data.optString("kind")){"image"->"Photo";"video"->"Video";"voice"->"Voice";else->"Text"}
                Column(Modifier.fillMaxWidth().padding(vertical=8.dp)){
                    Text((i+1).toString()+". "+title+" · "+when(item.state){
                        "sending"->"Sending"
                        "queued"->"Waiting"
                        "failed"->"Failed"
                        else->"Check My status"
                    })
                    if(item.error.isNotBlank())Text(when(item.error){
                        "Privacy changed"->"Your audience changed. Remove this post and choose who can see it."
                        "Source unavailable","Expired"->"This status is no longer available."
                        "Review failed"->"Couldn’t check privacy. Try again."
                        "File changed","Invalid file","Missing file","File unavailable","Check file size"->"Select this file again."
                        else->statusFailure(item.error)
                    },fontSize=13.sp)
                    if(item.state!="sending")Row{
                        TextButton(onClick={act(item,false)}){Text(if(item.state=="queued")"Cancel" else "Remove")}
                        if(item.state=="unconfirmed")TextButton(onClick={confirm=item}){Text("Retry…")}
                        if(item.state=="failed" && item.error !in listOf("Expired","Source unavailable","Privacy changed"))
                            TextButton(onClick={act(item,true)}){Text("Retry")}
                    }
                    HorizontalDivider()
                }
            }
        }
    },confirmButton={TextButton(onClick={expanded=false}){Text("Done")}})
    confirm?.let{item->AlertDialog(onDismissRequest={confirm=null},title={Text("Send again?")},
        text={Text("WhatsApp didn’t confirm this post. Check My status first to avoid posting twice.")},
        confirmButton={TextButton(onClick={act(item,true);confirm=null}){Text("Send again")}},
        dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}})}
}
