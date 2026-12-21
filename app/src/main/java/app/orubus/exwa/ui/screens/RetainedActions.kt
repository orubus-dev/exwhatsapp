package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.data.rememberDeviceSave
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun retainedText(rows:List<Message>,now:Long):String {
    require(rows.size in 1..50 && rows.all {
        it.chatId=="status@broadcast" && it.kind=="status" && it.deleted &&
            !it.viewOnce && it.body.isNotBlank() && now-it.ts in 0 until 86400000L
    })
    return rows.sortedBy{it.ts}.joinToString("\n\n"){it.body}
}

// DeviceSave may run its callback before Compose recomposes after a tap.
// Resolve the keys against the current rows at the time of the operation.
internal fun retainedSelection(rows:List<Message>,keys:Set<String>,now:Long):String {
    val selected=rows.filter{it.storyKey() in keys}
    require(selected.size==keys.size && selected.map{it.storyKey()}.toSet()==keys)
    return retainedText(selected,now)
}

// A retained row exposes only its surviving text. No fetch of revoked media.
@Composable
internal fun retainedActions(rows:List<Message>,clear:()->Unit,remove:(Set<String>)->Unit):(String,List<Message>)->Unit {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var pending by remember {mutableStateOf(emptySet<String>())}
    var dialog by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    val batch=rows.filter{it.storyKey() in pending}
    fun content():String? {
        val text=runCatching{retainedSelection(rows,pending,System.currentTimeMillis())}.getOrNull()
        if(text==null)ctx.notice("Selection changed or expired. Select again.")
        return text
    }
    val save=rememberDeviceSave("text/plain") {uri->
        if(uri!=null)content()?.let{text->
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        uri.write(ctx){it.write(text.toByteArray())}
                    }
                    clear()
                    ctx.notice(uri.result)
                } catch(e:Exception){ensureActive();ctx.notice("Couldn’t save text.")}
                finally {busy=false}
            }
        }
    }
    var failed by remember{mutableStateOf(emptyList<ForwardJob>())}
    var sentKeys by remember{mutableStateOf(emptyList<String>())}
    fun submit(jobs:List<ForwardJob>){
        val snapshot=batch.associateBy{it.storyKey()}
        if(content()==null || sentKeys.toSet()!=snapshot.keys){dialog="";return}
        dialog=""
        busy=true
        scope.launch {
            try{
                failed=failedForwards(jobs){job->
                    val post=snapshot.getValue(sentKeys[job.item])
                    val text=retainedText(listOf(post),System.currentTimeMillis())
                    Outbox.enqueue(ctx,"messages.send",JSONObject().put("to",job.target).put("text",text))
                }
                if(failed.isEmpty()){clear();ctx.notice("Added to outbox")}
                else dialog="Retry"
            }finally{busy=false}
        }
    }
    if(dialog=="Forward") Audience({dialog=""},"Retained text · "+batch.size+" selected"){ids->
        if(batch.isEmpty()){dialog="";ctx.notice("Selection expired. Select again.")}
        else{
            sentKeys=batch.sortedBy{it.ts}.map{it.storyKey()}
            submit(forwardJobs(sentKeys.size,ids))
        }
    }
    if(dialog=="Retry")AlertDialog(onDismissRequest={dialog=""},title={Text("Some posts weren’t queued")},
        text={Text("Retry only the "+failed.size+" deliveries that failed?")},
        confirmButton={TextButton({submit(failed)}){Text("Retry failed")}},
        dismissButton={TextButton({dialog=""}){Text("Close")}})
    if(dialog=="Delete")AlertDialog(onDismissRequest={dialog=""},title={Text("Delete "+batch.size+" retained posts?")},
        text={Text("This removes your local copies only. This cannot be undone.")},
        dismissButton={TextButton({dialog=""}){Text("Cancel")}},
        confirmButton={TextButton({
            dialog=""
            val snapshot=batch
            busy=true
            scope.launch {
                val removed=mutableSetOf<String>()
                try {
                    for(m in snapshot){
                        try{
                            val result=CoreBus.request("status.discardRetained",JSONObject().put("id",m.id).put("ts",m.ts))
                            if(result.optJSONObject("result")?.optBoolean("deleted")==true)removed+=m.storyKey()
                        }catch(_:Exception){ensureActive()}
                    }
                }catch(e:Exception){ensureActive()}
                finally{
                    remove(removed)
                    busy=false
                    if(removed.size!=snapshot.size)ctx.notice("Removed "+removed.size+" of "+snapshot.size+" posts.")
                }
            }
        }){Text("Delete",color=MaterialTheme.colorScheme.error)}})
    return {action,items->
        if(!busy && items.isNotEmpty()){
            pending=items.mapTo(mutableSetOf()){it.storyKey()}
            if(action=="Save")runCatching{save.launch("EXWA retained text.txt")}.onFailure{ctx.notice("Files unavailable.")}
            else dialog=action
        }
    }
}
