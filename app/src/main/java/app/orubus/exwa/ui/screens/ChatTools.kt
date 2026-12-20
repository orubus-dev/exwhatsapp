package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.data.rememberDeviceSave
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.orubus.exwa.ui.theme.LocalPal
import app.orubus.exwa.exwaActivity
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.MainActivity
import app.orubus.exwa.data.*
import app.orubus.exwa.features.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import androidx.lifecycle.lifecycleScope

internal fun Context.notice(text:String) = android.widget.Toast.makeText(this,text,android.widget.Toast.LENGTH_LONG).show()

internal fun shareText(ctx:Context,text:String) {
    if(text.isBlank()) return
    if(text.length>120000) {ctx.notice("Select fewer messages to share.");return}
    runCatching {ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
        .setType("text/plain").putExtra(Intent.EXTRA_TEXT,text),"Share selected text"))}
        .onFailure {ctx.notice("No sharing app available.")}
}

@Composable
internal fun ExportText(text:String,title:String) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val writer=rememberDeviceSave("text/plain") { uri ->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO) { runCatching {
                uri.write(ctx) { it.write(text.toByteArray()) }
            }.isSuccess }
            ctx.notice(if(ok) uri.result else "Couldn’t save text")
        }
    }
    TextButton(onClick={runCatching {writer.launch("exwa.txt")}.onFailure {ctx.notice("No document picker available.")}}){Text(title)}
}

@Composable
internal fun ChatSettingsPage(id:String,person:Chat?,title:String,subtitle:String,prefs:ExwaPrefs,
    o:ExwaPrefs.Options,close:()->Unit,pickContact:()->Unit,exit:()->Unit){
    val pal=LocalPal.current
    val scope=rememberCoroutineScope()
    var name by remember(id){mutableStateOf(title)}
    var about by remember(id){mutableStateOf(o.get("about",id))}
    var section by remember(id){mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    val ctx=LocalContext.current
    val group=id.endsWith("@g.us")
    fun save(){
        if(busy)return
        busy=true
        scope.launch{
            runCatching{
                if(name.trim()!=title)prefs.label(id,name.trim())
                if(about!=o.get("about",id))prefs.option("about",about.trim(),id)
            }.onSuccess{close()}.onFailure{busy=false;ctx.notice("Couldn’t save these details")}
        }
    }
    SettingsWindow(close){
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal=16.dp)){
            Row(Modifier.fillMaxWidth().heightIn(min=58.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick=close){Icon(Icons.Filled.ArrowBackIosNew,"Back",Modifier.size(20.dp))}
                Text("Chat settings",Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.SemiBold,maxLines=1,
                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                TextButton(onClick={save()},enabled=!busy){Text("Done",fontWeight=FontWeight.Bold)}
            }
            val tabs=if(o.on("business",default=true)&&!o.concealed(id))listOf("Details","Privacy","Alerts","Replies")
                else listOf("Details","Privacy","Alerts")
            val large=androidx.compose.ui.platform.LocalDensity.current.fontScale>1.35f ||
                androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<335
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(pal.surfaceHi)
                .then(if(large)Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(3.dp),
                verticalAlignment=Alignment.CenterVertically){
                tabs.forEachIndexed{i,label->
                    val selected=section==i
                    val fill by androidx.compose.animation.animateColorAsState(if(selected)pal.bg else pal.surfaceHi,
                        animationSpec=androidx.compose.animation.core.tween(if(LocalMotion.current)160 else 0),label="Chat settings")
                    Box(Modifier.then(if(large)Modifier.padding(horizontal=9.dp) else Modifier.weight(1f))
                        .clip(RoundedCornerShape(12.dp)).background(fill)
                        .clickable{section=i}.heightIn(min=40.dp),contentAlignment=Alignment.Center){
                        Text(label,fontSize=12.sp,maxLines=1,fontWeight=if(selected)FontWeight.Bold else FontWeight.Medium,
                            color=if(selected)pal.text else pal.textDim)
                    }
                }
            }
            val scroll=key(id,section){rememberScrollState()}
            Column(Modifier.weight(1f).fillMaxWidth().then(sectionEntrance(section)).verticalScroll(scroll).padding(top=14.dp,bottom=30.dp)){
                if(section==0){
                    Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                        if(person!=null)ExpandableAvatar(person,92.dp) else app.orubus.exwa.ui.components.Avatar(title,92.dp)
                        Text(title,Modifier.padding(top=8.dp),fontSize=19.sp,fontWeight=FontWeight.Bold,maxLines=2,
                            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        val line=person?.phone?.let{HistoryReader.formatted(it)} ?: if(group)"Group" else subtitle
                        if(line.isNotBlank() && line!=title)Text(line,color=pal.textDim,fontSize=13.sp,maxLines=1,
                            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(14.dp))
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(pal.surfaceHi)
                        .padding(horizontal=15.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Text("On this device",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=pal.textDim)
                        OutlinedTextField(name,{name=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,
                            shape=RoundedCornerShape(14.dp),label={Text(if(group)"Group name" else "Name")})
                        OutlinedTextField(about,{about=it.take(180)},Modifier.fillMaxWidth(),maxLines=3,
                            shape=RoundedCornerShape(14.dp),label={Text(if(group)"Description" else "About")})
                        Row(verticalAlignment=Alignment.CenterVertically){
                            TextButton(onClick={scope.launch{prefs.label(id,"");close()}}){Text("Use default name")}
                        }
                        if(id.endsWith("@lid") && (person?.phone==null || person.localMatch)){
                            TextButton(onClick=pickContact){Text("Match an imported contact")}
                            if(person?.localMatch==true) TextButton(onClick={scope.launch{prefs.matchNumber(id,null);close()}}){
                                Text("Remove local match")
                            }
                        }
                    }
                }else{
                    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        if(person!=null)ExpandableAvatar(person,40.dp)
                        Text(title,Modifier.padding(start=10.dp),fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                            maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                if(!group && section==1)BlockControl(id,title)
                ChatOptions(id,prefs,o,section,exit)
            }
        }
    }
}

@Composable
private fun ChatOptions(chat:String,prefs:ExwaPrefs,o:ExwaPrefs.Options,section:Int,exit:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        if(uri!=null) runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            scope.launch {prefs.option("photo",uri.toString(),chat)}
        }.onFailure {ctx.notice("Couldn’t keep permission for this photo.")}
    }
    if(section==0){
    Row(verticalAlignment=Alignment.CenterVertically){
        TextButton(onClick={pick.launch(arrayOf("image/*"))}) {
            Icon(Icons.Filled.PhotoCamera,null,Modifier.size(19.dp))
            Spacer(Modifier.width(6.dp))
            Text("Change photo")
        }
        if(o.get("photo",chat)!="") TextButton(onClick={scope.launch{prefs.option("photo","",chat)}}){Text("Reset")}
    }
    Section("Wallpaper")
    CollectionGallery(if(o.get("wallPhoto",chat).isBlank())o.get("wall",chat) else "",true){name->
        scope.launch { prefs.saveChatBackdrop(chat,name) }
    }
    val backdrop=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        if(uri?.scheme=="content") runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            scope.launch {prefs.option("wallPhoto",uri.toString(),chat)}
        }.onFailure {ctx.notice("Couldn’t open the selected wallpaper.")}
    }
    TextButton(onClick={backdrop.launch(arrayOf("image/*"))}){Text("Choose a wallpaper photo")}
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        listOf("Default","Lagoon","Dusk","Graphite").forEach { name ->
            FilterChip(selected=o.get("wallPhoto",chat).isBlank() && o.get("wall",chat).ifBlank{"Default"}==name,onClick={
                scope.launch { prefs.saveChatBackdrop(chat,if(name=="Default") "" else name) }
            },label={Text(name)})
            Spacer(Modifier.width(6.dp))
        }
    }
    }
    if(section==1){
    Section("Conversation privacy")
    for((key,title) in listOf("locked" to "Lock conversation","hidden" to "Hide conversation")) {
        GlassRow(title,"Device authentication required",o.on(key,chat)) { enabled->
            val host=ctx.exwaActivity()
            if(host==null || host.isDestroyed || host.isFinishing)ctx.notice("Reopen chat details and try again.")
            else host.authenticate {
                host.lifecycleScope.launch {
                    try {
                        prefs.saveOption(key,enabled.toString(),chat)
                        if(enabled){app.orubus.exwa.notify.MessageAlerts.cancel(ctx,chat);exit()}
                    } catch(_:java.io.IOException){ctx.notice("Couldn’t save. Try again.")}
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    var editingRule by remember { mutableStateOf(false) }
    val rules=linkedMapOf("" to "Use global setting","true" to "Show","false" to "Hide")
    Box {
        TextButton(onClick={editingRule=true}){
            Text("Edited labels · "+rules[o.get("showEdits",chat)])
        }
        DropdownMenu(expanded=editingRule,onDismissRequest={editingRule=false}){
            rules.forEach{(value,label)->
                DropdownMenuItem(text={Text(label)},onClick={
                    editingRule=false
                    scope.launch{prefs.saveOption("showEdits",value,chat)}
                })
            }
        }
    }
    OptionRow(prefs,"private","Private reads","Hide reads, plays, typing and recording.",chat=chat)
    OptionRow(prefs,"previews","Hide previews",chat=chat)
    }
    if(section==2){
    Section("Notifications")
    var muteOptions by remember{mutableStateOf(false)}
    if(muteOptions)MuteDuration(prefs,chat){muteOptions=false}
    TextButton(onClick={muteOptions=true}){Text(if(o.muteUntil(chat)>muteClock())"Muted · Change duration" else "Mute messages")}
    OptionRow(prefs,"muteCalls","Silence calls",chat=chat)
    val channel=o.get("channel",chat)
    GlassRow("Custom alert sound","Use a separate Android notification channel.",channel.isNotBlank()){v->
        scope.launch {
            val saved=o.get("channelSaved",chat).ifEmpty {"chat-"+java.util.UUID.randomUUID().toString()}
            if(v) {
                val nm=ctx.getSystemService(android.app.NotificationManager::class.java)
                val ready=runCatching {
                    nm.createNotificationChannel(android.app.NotificationChannel(saved,
                        "Chat "+saved.takeLast(5),android.app.NotificationManager.IMPORTANCE_HIGH))
                }.isSuccess
                if(!ready) {ctx.notice("Channel unavailable");return@launch}
                prefs.option("channelSaved",saved,chat)
            }
            prefs.option("channel",if(v)saved else "",chat)
        }
    }
    if(channel.isNotBlank()) TextButton(onClick={
        runCatching {ctx.startActivity(Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,ctx.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID,channel))}
            .onFailure {ctx.notice("Open your notification channels in Android settings.")}
    }) {Text("Choose Android alert sound")}
    }
    var folder by remember(chat){mutableStateOf(o.get("folder",chat))}
    if(section==0 && chat.endsWith("@g.us")) {
        OutlinedTextField(folder,{folder=it.take(28)},label={Text("Group folder")})
        TextButton(onClick={scope.launch{prefs.option("folder",folder.trim(),chat)}}){Text("Save folder")}
    }
    if(o.on("business",default=true) && !o.concealed(chat)) {
        var word by androidx.compose.runtime.saveable.rememberSaveable(chat){mutableStateOf(o.get("keyword",chat))}
        var answer by remember {mutableStateOf(o.get("response",chat))}
        var ai by remember {mutableStateOf(o.on("autoAi",chat,false))}
        var review by remember(chat){mutableStateOf(o.on("reviewReplies",chat,o.get("keyword",chat).isBlank()))}
        if(section!=3)return
        Section("Business replies")
        OutlinedTextField(word,{word=it.take(64)},Modifier.fillMaxWidth().padding(bottom=10.dp),singleLine=true,label={Text("Exact keyword")})
        OutlinedTextField(answer,{answer=it.take(500)},Modifier.fillMaxWidth().padding(bottom=12.dp),label={Text("Reply template")})
        GlassRow("Orubus rewrite","Orubus receives this template. AI can make mistakes. No incoming text is uploaded.",ai){ai=it}
        GlassRow("Review before sending","Show one suggestion in this chat for up to 24 hours. You choose whether to send it.",review){review=it}
        Text(if(review)"Exact matches produce a draft. Nothing sends automatically."
            else "Saving enables automatic replies for exact matches, at most once every ten minutes. Ghost mode and private reads pause replies.")
        val valid=word.trim().length>=2 && answer.isNotBlank() && !answer.trim().equals(word.trim(),true) && (!ai || word.none{it.isDigit()})
        TextButton(enabled=valid,onClick={scope.launch{
            if(ai && (!prefs.aiEnabled.first() || !prefs.aiReplies.first())){ctx.notice("Authorize this account in Settings → AI account access first.");return@launch}
            prefs.option("respond",false,chat)
            prefs.option("keyword",word.trim(),chat)
            prefs.option("response",answer.trim(),chat)
            prefs.saveOption("reviewDraft","",chat)
            prefs.saveOption("reviewReplies",review.toString(),chat)
            prefs.option("autoAi",ai,chat)
            prefs.option("respond",true,chat)
            ctx.notice("Reply rule enabled")
        }}){Text("Save and enable")}
        if(o.get("keyword",chat).isNotBlank()) OptionRow(prefs,"respond","Saved rule",o.get("replyResult",chat),chat=chat)
    }
}

internal fun suggestion(body:String):List<String> = when {
    body.contains("thank",true) -> listOf("You’re welcome!","Anytime")
    body.trimEnd().endsWith("?") -> listOf("Let me check.","I’ll get back to you.")
    body.contains("good morning",true) -> listOf("Good morning!","Morning, how are you?")
    else -> listOf("Got it","Thanks!","Talk soon")
}

@Composable
internal fun TextToolDialog(title:String,initial:String,close:()->Unit,save:(String)->Unit) {
    var value by remember(title){mutableStateOf(initial)}
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        if(title=="Select text") SelectionContainer { Text(initial,Modifier.verticalScroll(rememberScrollState())) }
        else OutlinedTextField(value,{value=it.take(4096)},maxLines=8)
    },confirmButton={TextButton(onClick={save(value)}) {Text(when(title) {
        "Select text" -> "Done"
        "React" -> "Send"
        "Translate into" -> "Review prompt"
        else -> "Save"
    })}},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable
internal fun AudioExport(msg:Message) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val opus=msg.kind=="ptt" || msg.meta.contains("ogg")
    val save=rememberDeviceSave(if(opus)"audio/ogg" else "audio/*") {uri->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO){ runCatching {
                val bytes=StickerMedia.mediaBytes(ctx,msg)
                uri.write(ctx) { it.write(bytes) }
            }.isSuccess }
            ctx.notice(if(ok)uri.result else "Audio unavailable")
        }
    }
    TextButton(onClick={save.launch(if(opus)"voice.ogg" else "audio."+mediaSuffix(msg))}){Text("Save audio")}
    val wav=rememberDeviceSave("audio/wav"){uri->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                val f=java.io.File.createTempFile("convert-",".wav",ctx.cacheDir)
                try {
                    writeWave(StickerMedia.mediaBytes(ctx,msg),f)
                    f.inputStream().use { input->uri.write(ctx) {input.copyTo(it)} }
                } finally { f.delete() }
            }.isSuccess}
            ctx.notice(if(ok)uri.result else "Audio conversion failed or exceeded 64 MB.")
        }
    }
    TextButton(onClick={wav.launch("voice.wav")}){Text("Convert to WAV")}
}

internal fun calendar(ctx:Context,text:String) {
    val intent=Intent(Intent.ACTION_INSERT,CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE,text.take(96))
        .putExtra(CalendarContract.Events.DESCRIPTION,text.take(2000))
    runCatching {ctx.startActivity(intent)}.onFailure {ctx.notice("Install a calendar to set reminders.")}
}

@Composable
internal fun Library(chat:String,mode:String,history:HistoryReader,o:ExwaPrefs.Options,names:ConversationAuthors,close:()->Unit) {
    if(mode=="Documents"){DocumentLibrary(chat,history,o,close);return}
    var rows by remember {mutableStateOf<List<Message>?>(null)}
    var failure by remember {mutableStateOf(false)}
    LaunchedEffect(chat,mode,o) {
        try {rows=history.library(chat,mode,o)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){failure=true}
    }
    AlertDialog(onDismissRequest=close,title={Text(mode)},text={
        LazyColumn(Modifier.heightIn(max=410.dp)) {
            if(mode=="Media" && o.on("batch",default=true) && o.on("export",default=true) && !o.concealed(chat))
                item { DownloadQueue(chat,rows.orEmpty()) }
            if(rows.isNullOrEmpty()) item {Text(when { failure -> "History unavailable"; rows==null -> "Loading…"; else -> "Nothing saved here yet." })}
            items(rows.orEmpty(),key={it.id}) { m ->
                val ctx=LocalContext.current
                if(mode=="Collections") Text(o.get("book:"+m.id,chat),color=MaterialTheme.colorScheme.primary)
                Text(TimeFmt.short(m.ts),style=MaterialTheme.typography.labelSmall)
                when(m.kind){
                    "sticker" -> StickerView(m)
                    "ptt","audio" -> {
                        VoicePlayer(MaterialTheme.colorScheme.primary,0,key=m.chatId+"/"+m.id,fileSource={StickerMedia.mediaFile(ctx,m)})
                        if(o.on("export",default=true)) AudioExport(m)
                        if(o.on("transcribe",default=true)) TranscriptButton(m)
                    }
                    else -> {
                        if(m.kind=="image" || m.kind=="video" || m.kind=="document") MediaItem(m.copy(senderName=names.label(m)),o)
                        if(m.kind!="document")SelectionContainer {Text(m.body.ifBlank {HistoryReader.preview(m.kind,"",false,false)})}
                    }
                }
                HorizontalDivider(Modifier.padding(vertical=10.dp))
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
}

@Composable
internal fun HoldDelete(delete:()->Unit) {
    val action by rememberUpdatedState(delete)
    val amount=remember{androidx.compose.animation.core.Animatable(0f)}
    var confirm by remember { mutableStateOf(false) }
    val red=Color(0xFFFF6961)
    val scope=rememberCoroutineScope()
    Box(Modifier.fillMaxWidth().height(50.dp)
        .semantics {role=Role.Button;onClick(label="Confirm deletion"){confirm=true;true}}
        .pointerInput(Unit) {
            detectTapGestures(onPress={
                val progress=scope.launch {
                    val start=android.os.SystemClock.elapsedRealtime()
                    while(isActive) {
                        val elapsed=android.os.SystemClock.elapsedRealtime()-start
                        amount.snapTo((elapsed/950f).coerceIn(0f,1f))
                        if(elapsed>=950L) break
                        delay(16)
                    }
                    action()
                }
                try { tryAwaitRelease() } finally {
                    progress.cancel()
                    scope.launch { amount.snapTo(0f) }
                }
            })
        },contentAlignment=androidx.compose.ui.Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth(amount.value).fillMaxHeight().background(red.copy(.20f)))
        Text("Hold to delete for everyone",color=red,modifier=Modifier.padding(horizontal=18.dp))
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Delete for everyone?")},
        confirmButton={TextButton(onClick={confirm=false;action()}){Text("Delete")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}
