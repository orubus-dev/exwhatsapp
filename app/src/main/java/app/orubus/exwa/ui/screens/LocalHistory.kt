package app.orubus.exwa.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LocalImportButton(prefs:ExwaPrefs){
    var uri by remember { mutableStateOf<Uri?>(null) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri=it }
    TextButton(onClick={picker.launch(arrayOf("text/plain","application/zip","application/x-zip-compressed"))}){
        Text("Import local chat")
    }
    uri?.let{LocalHistory(it,prefs){uri=null}}
}

private data class Book(val owner:String,val targets:List<ForwardTarget>)
private suspend fun importLines(owner:String,chat:String,lines:List<ExportTranscript.Line>,myName:String,files:Map<String,JSONObject>):Int {
    val counts=HashMap<Any,Int>()
    var rows=JSONArray()
    var size=0
    var added=0
    suspend fun commit(){
        if(rows.length()==0)return
        val reply=CoreBus.request("history.importText",JSONObject()
            .put("owner",owner).put("chat",chat).put("rows",rows))
        check(reply.optBoolean("ok"))
        added+=reply.getJSONObject("result").getInt("added")
        rows=JSONArray()
        size=0
    }
    for(line in lines){
        val file=line.attachment?.let{files[it]}
        if(line.attachment!=null && file==null)continue
        val kind=file?.getString("kind")
        val key:Any=if(kind==null)line else Triple(line.time,line.author,kind)
        val n=(counts[key]?:0)+1
        counts[key]=n
        val body=line.body.ifBlank{when(kind){
            "ptt"->"Voice message";"audio"->"Audio";"image"->"Photo";"video"->"Video";"sticker"->"Sticker";else->line.attachment?:"Document"
        }}
        if(rows.length()>=100 || size+line.body.length>50000)commit()
        rows.put(JSONObject().put("mine",line.author==myName).put("ts",line.time)
            .put("body",body).put("occurrence",n)
            .put("attachment",file?.let{JSONObject(it.toString()).put("caption",line.body)}))
        size+=line.body.length
    }
    commit()
    return added
}

@Composable
internal fun LocalHistory(uri:Uri,prefs:ExwaPrefs,extras:List<Uri> = emptyList(),close:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val slot=remember{Accounts.slot}
    var book by remember{mutableStateOf<Book?>(null)}
    var order by remember{mutableStateOf<Boolean?>(null)}
    var preview by remember{mutableStateOf<ExportTranscript.Preview?>(null)}
    var target by remember{mutableStateOf<ForwardTarget?>(null)}
    var query by remember{mutableStateOf("")}
    var mine by remember{mutableStateOf<String?>(null)}
    var running by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(uri,order){
        preview=null
        mine=null
        try{
            withContext(Dispatchers.IO){
                val owner=prefs.phone.first().substringBefore('@').substringBefore(':').filter(Char::isDigit)
                require(owner.isNotBlank())
                val history=HistoryReader(ctx)
                val hidden=prefs.vaultChats.first()
                val options=prefs.options.first()
                val labels=prefs.labels.first()
                val chats=history.chats(prefs.phoneAliases.first(),prefs.localMatches.first()).map{
                    ForwardTarget(it.id,labels[it.id]?:it.name,it.phone)
                }
                val contacts=history.contacts().map{ForwardTarget(it.jid,labels[it.jid]?:it.name,it.number)}
                val all=forwardTargets(chats+contacts,"$owner@s.whatsapp.net"){
                    it in hidden || options.concealed(it) || options.on("private",it)
                }.filterNot{it.group}
                val raw=requireNotNull(ctx.contentResolver.openInputStream(uri)).use{ExportTranscript.read(it)}
                val parsed=ExportTranscript.parse(raw,System.currentTimeMillis(),order)
                withContext(Dispatchers.Main){book=Book(owner,all);preview=parsed}
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){result="Couldn’t open this export. Choose a WhatsApp export from the last 30 days."}
    }
    val names=remember(preview){preview?.lines?.map{it.author}?.distinct().orEmpty()}
    val lines=preview?.lines.orEmpty()
    val attachments=remember(lines){lines.count{it.attachment!=null}}
    var onlyFiles by remember(attachments){mutableStateOf(attachments>0)}
    val current=book
    val chosen=target
    val self=mine
    val ready=current!=null && chosen!=null && self!=null && names.size in 1..2 && preview?.ambiguous==false
    AlertDialog(onDismissRequest={if(!running)close()},title={Text("Import chat history")},
        text={Column(Modifier.fillMaxWidth().heightIn(max=430.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(6.dp)){
            when{
                result!=null->Text(result.orEmpty())
                preview==null || running->LinearProgressIndicator()
                preview?.ambiguous==true->{
                    Text("Choose the export’s date format")
                    TextButton(onClick={order=true}){Text("Day / month / year")}
                    TextButton(onClick={order=false}){Text("Month / day / year")}
                }
                names.size !in 1..2->Text("Use a direct chat with text from the last 30 days. Group exports aren’t supported.")
                else->{
                    Text("Account $slot · …"+current?.owner?.takeLast(4))
                    Text("Last 30 days · "+lines.size+" entries through "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(lines.last().time)))
                    if(attachments>0){
                        Text("$attachments media references")
                        TextButton(onClick={onlyFiles=!onlyFiles}){Text(if(onlyFiles)"Media only · Change" else "Text and media · Change")}
                    }
                    Text("On this phone only. Choose your name.")
                    (names+if(names.size==1)listOf("")else emptyList()).forEach{author->
                        TextButton(onClick={mine=author}){
                            Text((if(author==mine)"✓ " else "")+author.ifBlank{"All messages are incoming"})
                        }
                    }
                    if(chosen!=null){
                        Text("Import into")
                        TextButton(onClick={target=null}){Text(chosen.name+" "+chosen.phone.orEmpty()+" · Change")}
                    }else{
                        OutlinedTextField(query,{query=it},singleLine=true,label={Text("Search destination chat")})
                        current?.targets?.filter{it.matches(query)}?.sortedByDescending{it.name in names}?.take(10)?.forEach{t->
                            TextButton(onClick={target=t}){Text(t.name+" "+t.phone.orEmpty())}
                        }
                    }
                }
            }
        }},
        confirmButton={
            if(result!=null)TextButton(onClick=close){Text("Done")}
            else TextButton(enabled=ready && !running,onClick={
                if(current!=null && chosen!=null && self!=null && !running){
                    running=true
                    scope.launch{
                        try{
                            check(Accounts.slot==slot)
                            result=withContext(Dispatchers.IO){
                                val media=ExportAttachments.recover(ctx,uri,extras,lines)
                                val records=if(onlyFiles)lines.filter{it.attachment!=null}else lines
                                val count=importLines(current.owner,chosen.id,records,self,media.files)
                                val missing=media.requested-media.files.size
                                "Added $count items to "+chosen.name+". Existing matches skipped."+
                                    if(missing>0)" $missing files unavailable in this export." else ""
                            }
                        }catch(_:Exception){result="Import interrupted. Reopen this export to resume. Saved copies will be skipped."}
                        finally{running=false}
                    }
                }
            }){Text("Import")}
        },dismissButton={if(!running && result==null)TextButton(onClick=close){Text("Cancel")}})
}
