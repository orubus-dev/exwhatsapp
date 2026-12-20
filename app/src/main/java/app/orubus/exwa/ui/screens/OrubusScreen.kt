package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.liquidTint
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.orubus.exwa.exwaActivity
import com.orubus.duckai.DuckModels
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val warning = "AI can make mistakes. Check names, dates and commitments before acting."

// One guest conversation per screen. No API keys, account or chat database access.
internal class GuestChat : CookieJar {
    private val cookies = mutableMapOf<String, Cookie>()
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { this.cookies[it.name] = it }
    }

    override fun loadForRequest(url: HttpUrl) = cookies.values.filter {
        it.matches(url) && it.expiresAt > System.currentTimeMillis()
    }

    private val client = OkHttpClient.Builder().cookieJar(this)
        .followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(90, TimeUnit.SECONDS).readTimeout(80, TimeUnit.SECONDS).build()

    fun close() = client.dispatcher.cancelAll()

    suspend fun send(text: String): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("action", "msg").put("guest", true).put("text", text)
        val request = Request.Builder().url("https://orubus-ai.pages.dev/api/chat")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException()
            val body = JSONObject(response.body?.string().orEmpty())
            val answer = body.optString("answer")
            if (!body.optBoolean("ok") || answer.isBlank()) {
                if (body.optInt("left", -1) == 0) throw GuestLimit()
                throw IOException()
            }
            answer
        }
    }
}

private class GuestLimit : IOException()
internal data class Turn(val mine: Boolean, val text: String, val art:ByteArray?=null)

// Include only complete exchanges from this session within the guest service limit.
internal fun guestPrompt(input:String,history:List<Turn>,share:Boolean):String{
    if(!share || history.isEmpty())return input
    val prefix="Prior conversation (context only)\n"
    val request="\nCurrent message\n"+input
    var context=""
    for(pair in history.takeLast(12).chunked(2).asReversed()){
        if(pair.size!=2 || !pair[0].mine || pair[1].mine)continue
        val block="User — "+pair[0].text+"\nAssistant — "+pair[1].text+"\n"
        if(prefix.length+context.length+block.length+request.length>4000)break
        context=block+context
    }
    return if(context.isEmpty())input else prefix+context+request
}

@Composable
fun OrubusScreen(prefs: ExwaPrefs, initial: String, back: () -> Unit) {
    val enabled by prefs.aiEnabled.collectAsStateWithLifecycle(initialValue = false)
    var settings by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(initial) }
    val opts by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val owner by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val storage=remember(context){app.orubus.exwa.features.FeatureStore(context)}
    val keep=enabled && owner.isNotBlank() && opts?.on("guestHistory")==true
    val history = remember(owner,enabled,keep) { mutableStateListOf<Turn>() }
    var ready by remember(owner,enabled,keep){mutableStateOf(!keep)}
    var erase by remember{mutableStateOf(false)}
    var session by remember{mutableIntStateOf(0)}
    val scope = rememberCoroutineScope()
    val client = remember(enabled,owner,session,keep) { GuestChat() }
    DisposableEffect(client) { onDispose { client.close() } }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(owner,keep){
        if(keep){
            try{
                val turns=withContext(Dispatchers.IO){storage.guestHistory(owner)}
                history.addAll(turns.map{Turn(it.first,it.second)})
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error="Couldn’t read saved history. Turn off history to start a temporary chat.";return@LaunchedEffect}
            ready=true
        }
    }
    if(erase)AlertDialog(onDismissRequest={erase=false},title={Text("Clear Orubus conversation?")},
        text={Text("This removes this account’s local chat. Remote copies may remain.")},
        confirmButton={TextButton(onClick={
            erase=false
            scope.launch{
                try{
                    busy=true
                    withContext(Dispatchers.IO){storage.clearCurrentThread()}
                    history.clear();session++;ready=true;error=null
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Couldn’t erase local history."}
                finally{busy=false}
            }
        }){Text("Clear")}},dismissButton={TextButton(onClick={erase=false}){Text("Cancel")}})
    val list = rememberLazyListState()
    val palette = LocalPal.current
    var voice by remember(owner,enabled,keep){mutableStateOf(false)}
    val guest=opts?.on("guestRoute",default=true)==true
    val activity=androidx.compose.ui.platform.LocalContext.current.exwaActivity()
    val plugin=guest && opts?.on("deviceAI",default=true)==true
    var task by remember(plugin,owner){mutableStateOf(AiTask.Chat)}
    var model by remember(owner){mutableStateOf(DuckModels.defaults.first())}
    var menu by remember{mutableStateOf(false)}
    var photo by remember(owner,plugin){mutableStateOf<ByteArray?>(null)}
    var streaming by remember{mutableStateOf("")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null)scope.launch{
            busy=true
            error=null
            try{photo=aiPhoto(context,uri);task=AiTask.See}
            catch(e:CancellationException){throw e}
            catch(_:Exception){error="Couldn’t open that photo. Choose another one."}
            finally{busy=false}
        }
    }
    val importFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            busy=true
            error=null
            val prefix=draft
            try{
                draft=withContext(Dispatchers.IO){
                    require(uri.scheme=="content")
                    requireNotNull(context.contentResolver.openInputStream(uri)).use{importedPrompt(it,prefix)}
                }
                task=AiTask.Chat
                photo=null
            } catch(e:CancellationException){throw e}
            catch(_:Exception){error="Choose a UTF-8 text file that fits in the 4,000-character draft."}
            finally{busy=false}
        }
    }
    var canRegenerate by remember(owner,enabled,keep,session){mutableStateOf(false)}
    var sendingJob by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var pendingTurn by remember{mutableStateOf<String?>(null)}
    var showThreads by remember{mutableStateOf(false)}
    var overflow by remember{mutableStateOf(false)}
    var modelsOpen by remember{mutableStateOf(false)}
    var discardDraft by remember(owner){mutableStateOf(false)}
    if(discardDraft)AlertDialog(onDismissRequest={discardDraft=false},
        title={Text("Leave this draft?")},text={Text("Switching conversations clears the unsent draft and selected attachment.")},
        confirmButton={TextButton(onClick={discardDraft=false;showThreads=true}){Text("Continue")}},
        dismissButton={TextButton(onClick={discardDraft=false}){Text("Keep writing")}})
    if(showThreads && keep)ThreadLibrary(storage,owner,{showThreads=false}){turns->
        history.clear()
        history.addAll(turns.map{Turn(it.first,it.second)})
        session++
        task=AiTask.Chat
        photo=null
        error=null
        draft=""
        showThreads=false
    }
    fun send(retry:String?=null){
        if(busy || !ready)return
        val pending = retry ?: draft.trim().ifBlank{"Describe this photo."}
        busy = true
        error = null
        pendingTurn=if(retry==null)pending else null
        sendingJob=scope.launch {
            try {
                val prompt=guestPrompt(pending,if(retry==null)history else history.dropLast(2),opts?.on("guestContext")==true)
                val response=if(plugin)OrubusPlugin.ask(requireNotNull(activity),task,
                    if(task==AiTask.Chat || task==AiTask.See)prompt else pending,model.id,photo,owner){chunk->
                    launch(Dispatchers.Main.immediate){streaming=chunk}
                }else AiAnswer(client.send(prompt))
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                pendingTurn=null
                streaming=""
                if(retry==null)history.add(Turn(true,pending)) else history.removeAt(history.lastIndex)
                history.add(Turn(false,response.text,response.image))
                // Bound decoded artwork references. Saving an image is always explicit.
                history.indices.filter{history[it].art!=null}.dropLast(4).forEach{i->
                    history[i]=history[i].copy(art=null,text="Image no longer in memory")
                }
                canRegenerate=plugin && task==AiTask.Chat
                photo=null
                task=AiTask.Chat
                draft = ""
                if(keep){
                    val turns=history.takeLast(60).map{it.mine to it.text}
                    val account=owner
                    try{withContext(Dispatchers.IO){storage.saveGuestHistory(account,turns)}}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){error="Reply received. Couldn’t save this conversation locally."}
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: com.orubus.duckai.DuckEngine.BusyException) {
                error = "Orubus is busy. Try again in a moment. Your draft is still here."
            } catch (_: com.orubus.duckai.DuckEngine.NetworkDeadException) {
                error = "You’re offline. Try again when connected. Your draft is still here."
            } catch (_: GuestLimit) {
                error = "Daily guest limit reached. Your draft is still here."
            } catch (_: Exception) {
                error = if(plugin)"${task.label} unavailable. Check the network or choose another model. Your draft is still here."
                    else "No reply received. Check your connection and try again."
            } finally {
                pendingTurn=null
                streaming=""
                busy = false
            }
        }
    }
    val acknowledged=opts?.on("deviceNotice")==true
    if(enabled && plugin && !acknowledged){
        AlertDialog(onDismissRequest=back,title={Text("Orubus AI on this device")},
            text={Text("AI can make mistakes. The Duck AI plugin sends your prompts and selected photos to its service. Voice chat shares microphone audio with Duck.ai after you allow it. Generated images stay in this session unless you save them.")},
            confirmButton={TextButton(onClick={scope.launch{prefs.option("deviceNotice",true);prefs.option("aiNoticeSeen",true)}}){Text("Continue")}},
            dismissButton={TextButton(onClick=back){Text("Cancel")}})
        return
    }
    if(voice && enabled && ready){
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()){
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Orubus voice",style=MaterialTheme.typography.titleMedium)
                    Text("Voice powered by Duck.ai",style=MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick={voice=false}){Text("End",color=MaterialTheme.colorScheme.error)}
            }
            DuckPage("",voiceCall=true,endCall={voice=false}){}
        }
        return
    }
    if (settings) {
        AiSettings(prefs) { settings = false }
        return
    }
    LaunchedEffect(history.size,pendingTurn) {
        if(history.isNotEmpty() || pendingTurn!=null)list.animateScrollToItem(history.size+if(pendingTurn!=null)1 else 0)
    }
    Column(Modifier.fillMaxSize().background(palette.bg).systemBarsPadding().imePadding()) {
        if(!plugin && opts?.on("aiNoticeSeen")==false){
            fun accept(){scope.launch{prefs.option("aiNoticeSeen",true)}}
            AlertDialog(onDismissRequest={accept()},title={Text("Before you chat")},text={Text(warning+" Only share details you want the selected service to receive.")},
                confirmButton={TextButton(onClick={accept()}){Text("Got it")}})
        }
        var speaking by remember{mutableStateOf(false)}
        LaunchedEffect(history.size){if(history.isNotEmpty()){speaking=true;kotlinx.coroutines.delay(2200);speaking=false}}
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=back){Icon(Icons.Filled.ArrowBackIosNew,"Back",Modifier.size(21.dp))}
            Box(Modifier.weight(1f)){
                TextButton(enabled=plugin && enabled && !busy,onClick={modelsOpen=true}){
                    Text(if(plugin && enabled)model.label+"  ⌄" else "Orubus",color=palette.text,
                        style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded=modelsOpen,onDismissRequest={modelsOpen=false}){
                    DuckModels.defaults.forEach{item->
                        DropdownMenuItem(text={Text(item.label)},onClick={model=item;modelsOpen=false})
                    }
                }
            }
            Box{
                IconButton(enabled=!busy,onClick={overflow=true}){Icon(Icons.Filled.MoreHoriz,"Conversation options")}
                DropdownMenu(overflow,{overflow=false}){
                    if(keep && guest)DropdownMenuItem(text={Text("Conversations")},onClick={overflow=false;if(draft.isNotBlank() || photo!=null)discardDraft=true else showThreads=true})
                    if(history.isNotEmpty() && guest)DropdownMenuItem(text={Text("Clear current chat")},onClick={overflow=false;erase=true})
                    DropdownMenuItem(text={Text("AI settings")},onClick={overflow=false;settings=true})
                }
            }
            FlyingFace(busy,speaking)
        }
        if(enabled && opts?.on("guestRoute",default=true)==false){
            DuckPage(draft){draft=it}
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                if(history.isEmpty() && !busy && ready)Column(Modifier.fillParentMaxHeight(.76f),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Text(if(initial.isBlank())"What’s on your mind?" else "Review before sharing",
                        modifier=Modifier.fillMaxWidth(),textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                        fontSize=25.sp,lineHeight=31.sp,fontWeight=FontWeight.SemiBold,color=palette.text)
                    if(initial.isNotBlank())Text("Edit your excerpt before sending.",color=palette.textDim)
                }
            }
            items(history){turn->
                turn.art?.let{GeneratedArt(it)}
                OrubusTurn(turn.text,turn.mine)
            }
            pendingTurn?.let{message->item{OrubusTurn(message,true)}}
            if(canRegenerate && !busy && draft.isEmpty() && plugin && task==AiTask.Chat && history.size>=2 && history.last().art==null) item{
                TextButton(onClick={if(!busy && history.size>=2)send(history[history.lastIndex-1].text)}){Text("Regenerate response")}
            }
            if(streaming.isNotBlank())item{OrubusTurn(streaming,false,true)}
            if(busy && streaming.isBlank())item{Text("Thinking…",color=palette.textDim)}
            if(!ready && error==null)item{LoadingRows("Messages",3)}
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        }
        if (!enabled) {
            Text("Orubus receives and may save what you send. Remove private details first.",
                modifier = Modifier.padding(horizontal = 18.dp), color = palette.textDim, fontSize = 13.sp)
            Button(onClick = { settings = true }, modifier = Modifier.padding(horizontal = 18.dp)) {
                Text("Review AI settings")
            }
        }
        if(plugin && enabled && task!=AiTask.Chat){
            Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                photo?.let{coil.compose.AsyncImage(it,"Selected photo",Modifier.size(52.dp))}
                Text(task.label,Modifier.weight(1f).padding(start=10.dp),color=palette.text)
                IconButton(enabled=!busy,onClick={photo=null;task=AiTask.Chat}){Icon(Icons.Filled.Close,"Remove tool")}
            }
        }
        val shape=RoundedCornerShape(28.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp)
            .liquidLens(shape,palette.surfaceHi).background(liquidTint(palette.surfaceHi),shape).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if(plugin && enabled)Box{
                IconButton(enabled=!busy,onClick={menu=true}){Icon(Icons.Filled.Add,"AI tools")}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    DropdownMenuItem(text={Text("Import text into draft")},onClick={
                        menu=false
                        importFile.launch(arrayOf("text/*","application/json"))
                    })
                    AiTask.entries.forEach{option->
                        DropdownMenuItem(text={Text(option.label)},onClick={
                            menu=false
                            if(option==AiTask.See)picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            else {photo=null;task=option}
                        })
                    }
                }
            }
            BasicTextField(value=if(pendingTurn!=null)"" else draft,onValueChange={draft=it.take(4000)},
                enabled=!busy,maxLines=5,modifier=Modifier.weight(1f).padding(horizontal=6.dp,vertical=8.dp),
                textStyle=MaterialTheme.typography.bodyLarge.copy(color=palette.text),
                cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox={input->Box{
                    if(draft.isEmpty() || pendingTurn!=null)Text(when(task){
                        AiTask.Create->"Describe an image"
                        AiTask.Web->"Search the web"
                        AiTask.See->"Ask about this photo"
                        else->"Ask Orubus"
                    },color=palette.textDim,maxLines=1,overflow=TextOverflow.Ellipsis)
                    input()
                }})
            val canTalk=draft.isBlank() && task==AiTask.Chat
            FilledIconButton(enabled=enabled && ready && (busy && sendingJob?.isActive==true ||
                !busy && (canTalk || draft.isNotBlank() || task==AiTask.See && photo!=null)),
                onClick={when{busy->sendingJob?.cancel();canTalk->voice=true;else->send()}}){
                when{
                    busy->Icon(Icons.Filled.Stop,"Stop response")
                    canTalk->Icon(Icons.Filled.GraphicEq,"Start Orubus voice with Duck.ai")
                    else->Icon(Icons.Filled.ArrowUpward,"Send")
                }
            }
        }

    }
}

@Composable
fun AiSettings(prefs: ExwaPrefs, back: () -> Unit) {
    BackHandler(onBack = back)
    val enabled by prefs.aiEnabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val options by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val owner by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    var saveError by remember{mutableStateOf(false)}
    val uri = LocalUriHandler.current
    val palette = LocalPal.current
    Column(Modifier.fillMaxSize().background(palette.bg).systemBarsPadding().verticalScroll(rememberScrollState())) {
        ExwaTopBar("AI settings", onBack = back)
        Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(warning, fontWeight = FontWeight.SemiBold, color = palette.text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Allow AI chat", Modifier.weight(1f), color = palette.text)
                app.orubus.exwa.features.GlassSwitch(checked = enabled, onCheckedChange = { scope.launch { prefs.setAiEnabled(it) } })
            }
            options?.let{o->
                val guest=o.on("guestRoute",default=true)
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Use Duck.ai web tools",Modifier.weight(1f),color=palette.text)
                    app.orubus.exwa.features.GlassSwitch(checked=!guest,onCheckedChange={web->scope.launch{prefs.option("guestRoute",!web)}})
                }
                if(guest){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("Use Duck AI plugin",Modifier.weight(1f),color=palette.text)
                        app.orubus.exwa.features.GlassSwitch(checked=o.on("deviceAI",default=true),onCheckedChange={v->scope.launch{prefs.option("deviceAI",v)}})
                    }
                    if(o.on("deviceAI",default=true))AssistantInstructions(owner)
                    Text("Turn off for the Orubus guest text service. Switching services never resends a failed prompt.",color=palette.textDim)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("Save history on this device",Modifier.weight(1f),color=palette.text)
                        app.orubus.exwa.features.GlassSwitch(checked=o.on("guestHistory"),onCheckedChange={keep->
                            scope.launch{
                                saveError=false
                                if(!keep){
                                    try{withContext(Dispatchers.IO){app.orubus.exwa.features.FeatureStore(context).forgetGuestHistory()}}
                                    catch(e:CancellationException){throw e}
                                    catch(_:Exception){saveError=true;return@launch}
                                }
                                prefs.option("guestHistory",keep)
                            }
                        })
                    }
                    Text("Keeps the latest 30 exchanges per chat. Save or switch chats from the conversation menu. Turning this off deletes current and saved chats.",color=palette.textDim)
                    if(saveError)Text("Couldn’t delete saved history. Try again.",color=MaterialTheme.colorScheme.error)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("Include recent context with prompts",Modifier.weight(1f),color=palette.text)
                        app.orubus.exwa.features.GlassSwitch(checked=o.on("guestContext"),onCheckedChange={v->scope.launch{prefs.option("guestContext",v)}})
                    }
                    Text("Sends up to six recent exchanges from this conversation with each new question.",color=palette.textDim)
                }
            }
            Text("Privacy policy", style = MaterialTheme.typography.titleMedium, color = palette.text)
            Text("Duck.ai opens on this phone. It receives details you enter on its page and may store site data in this account’s browser profile. No chat is forwarded automatically to Duck.ai. The guest service receives prompts you send and saved reply templates for chats where you turn on automatic rewriting. It may save prompts and answers, use a guest cookie and network identifiers, and use other providers for research. History is temporary unless you choose to save it. Remote copies may remain. Turning access off prevents new sends.", color = palette.text)
            Text("Terms of service", style = MaterialTheme.typography.titleMedium, color = palette.text)
            Text("Use guest chat only for material you have permission to share. Usage limits apply. You decide whether to act on a suggestion. A configured rule can send rewritten replies automatically. Turn off Business replies to stop all rules.", color = palette.text)
            Text("Community guidelines", style = MaterialTheme.typography.titleMedium, color = palette.text)
            Text("Respect consent. Keep one-time codes, passwords and sensitive information private. Avoid harassment, spam, impersonation and sharing other people’s messages without permission.", color = palette.text)
            TextButton(onClick = { uri.openUri("https://orubus-ai.pages.dev/legal") }) { Text("Read Orubus service policies") }
            Spacer(Modifier.height(12.dp))
        }
    }
}
