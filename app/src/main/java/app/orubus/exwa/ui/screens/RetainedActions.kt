package app.orubus.exwa.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
        val text=runCatching{require(batch.size==pending.size);retainedText(batch,System.currentTimeMillis())}.getOrNull()
        if(text==null)ctx.notice("Selection changed or expired. Select again.")
        return text
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {uri->
        if(uri!=null)content()?.let{text->
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(text)}
                    }
                    clear()
                    ctx.notice("Saved retained text")
                } catch(e:Exception){ensureActive();ctx.notice("Couldn’t save text.")}
                finally {busy=false}
            }
        }
    }
    if(dialog=="Forward") Audience({dialog=""},"Retained text · "+batch.size+" selected"){ids->
        dialog=""
        content()?.let{text->
            busy=true
            scope.launch {
                var count=0
                try {
                    require(text.toByteArray().size<=65536)
                    for(id in ids){
                        Outbox.enqueue(ctx,"messages.send",JSONObject().put("to",id).put("text",text))
                        count++
                    }
                    clear()
                    ctx.notice("Added to outbox")
                }catch(e:Exception){ensureActive();ctx.notice("Queued for "+count+" of "+ids.size+" chats. Check the outbox.")}
                finally{busy=false}
            }
        }
    }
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
                        val result=CoreBus.request("status.discardRetained",JSONObject().put("id",m.id).put("ts",m.ts))
                        if(result.optJSONObject("result")?.optBoolean("deleted")==true)removed+=m.storyKey()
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
