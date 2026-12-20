package app.orubus.exwa.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.features.FeatureStore
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.*

internal data class ResponseBlock(val language:String?,val content:String)

internal fun responseBlocks(raw:String):List<ResponseBlock>{
    if(raw.length>64000)return listOf(ResponseBlock(null,raw))
    val blocks=mutableListOf<ResponseBlock>()
    val buffer=StringBuilder()
    var language:String?=null
    fun flush(){
        if(buffer.isNotEmpty())blocks+=ResponseBlock(language,buffer.toString().removeSuffix("\n"))
        buffer.setLength(0)
    }
    for(line in raw.lineSequence()){
        if(line.trimStart().startsWith("```") && blocks.size<64){
            flush()
            language=if(language==null)line.trim().drop(3).take(32) else null
        }else buffer.append(line).append('\n')
    }
    flush()
    return blocks
}

@Composable
internal fun OrubusTurn(text:String,mine:Boolean,streaming:Boolean=false){
    val pal=LocalPal.current
    val clipboard=LocalClipboardManager.current
    if(mine){
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd){
            SelectionContainer{
                Text(text,color=pal.text,style=MaterialTheme.typography.bodyLarge,
                    modifier=Modifier.widthIn(max=310.dp).background(pal.surfaceHi,RoundedCornerShape(21.dp))
                        .padding(horizontal=16.dp,vertical=10.dp))
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
        for(block in remember(text){responseBlocks(text)}){
            if(block.language==null)SelectionContainer{
                Text(remember(block.content){orubusText(block.content)},color=pal.text,
                    style=MaterialTheme.typography.bodyLarge,lineHeight=25.sp)
            }else Column(Modifier.fillMaxWidth().background(pal.surfaceHi,RoundedCornerShape(15.dp)).padding(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(block.language.ifBlank{"Code"},Modifier.weight(1f),color=pal.textDim)
                    TextButton(onClick={clipboard.setText(AnnotatedString(block.content))}){Text("Copy code")}
                }
                SelectionContainer{
                    Text(block.content,modifier=Modifier.horizontalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace,
                        fontSize=13.sp,lineHeight=19.sp,color=pal.text)
                }
            }
        }
        if(!streaming && text.isNotBlank())IconButton(onClick={clipboard.setText(AnnotatedString(text))}){
            Icon(Icons.Default.ContentCopy,"Copy response",Modifier.size(18.dp),tint=pal.textDim)
        }
    }
}

@Composable
internal fun ThreadLibrary(storage:FeatureStore,owner:String,close:()->Unit,open:(List<Pair<Boolean,String>>)->Unit){
    val scope=rememberCoroutineScope()
    var threads by remember(owner){mutableStateOf<List<FeatureStore.Archive>?>(null)}
    var remove by remember(owner){mutableStateOf<FeatureStore.Archive?>(null)}
    var failed by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    fun run(action:suspend ()->Unit){
        if(busy)return
        failed=false
        busy=true
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){failed=true}
            finally{busy=false}
        }
    }
    fun select(id:String?){run{open(withContext(Dispatchers.IO){storage.switchThread(owner,id)})}}
    LaunchedEffect(owner){run{threads=withContext(Dispatchers.IO){storage.archivedThreads(owner)}}}
    LiquidAlertDialog(onDismissRequest={if(!busy)close()},title={Text("Conversations")},text={
        Column{
            Text("On this device · Up to 12 saved chats",style=MaterialTheme.typography.bodySmall)
            if(failed)Text("Couldn’t update saved chats. If full, remove one first.",color=MaterialTheme.colorScheme.error)
            if(threads==null && !failed)LoadingRows("Chats",2)
            if(threads?.isEmpty()==true)Text("Start a new chat to save the current conversation.",Modifier.padding(vertical=14.dp))
            LazyColumn(Modifier.heightIn(max=360.dp)){
                items(threads.orEmpty(),key={it.id}){thread->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={select(thread.id)},enabled=!busy,modifier=Modifier.weight(1f)){
                            Text(thread.title,Modifier.fillMaxWidth(),maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        IconButton(onClick={remove=thread},enabled=!busy){Icon(Icons.Default.DeleteOutline,"Delete saved chat")}
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick={select(null)},enabled=!busy){Text("New chat")}},
        dismissButton={TextButton(onClick=close,enabled=!busy){Text("Close")}})
    remove?.let{entry->
        LiquidAlertDialog(onDismissRequest={remove=null},title={Text("Delete saved chat?")},text={Text(entry.title)},
            confirmButton={TextButton(onClick={
                remove=null
                run{threads=withContext(Dispatchers.IO){storage.deleteThread(owner,entry.id);storage.archivedThreads(owner)}}
            }){Text("Delete",color=MaterialTheme.colorScheme.error)}},
            dismissButton={TextButton(onClick={remove=null}){Text("Cancel")}})
    }
}
