package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.*
import app.orubus.exwa.glass.LocalLiquidMode
import app.orubus.exwa.glass.glassForeground
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.CircleShape as Round
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.luminance
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import app.orubus.exwa.features.LocalMotion
import kotlinx.coroutines.flow.first
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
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
internal data class Turn(val mine: Boolean, val text: String, val art:ByteArray?=null,val created:Long=System.currentTimeMillis())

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
fun OrubusScreen(prefs: ExwaPrefs, initial: String, chats: List<app.orubus.exwa.data.Chat> = emptyList(),
                 accountPhoto: String = "", openLocal: ((String,Pair<String,String>?) -> Unit)? = null, back: () -> Unit) {
    val enabled by prefs.aiEnabled.collectAsStateWithLifecycle(initialValue = false)
    var settings by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(initial.take(4000)) }
    val opts by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val owner by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val storage=remember(context){app.orubus.exwa.features.FeatureStore(context)}
    val keep=enabled && owner.isNotBlank() && opts?.on("guestHistory")==true
    val history = remember(owner,enabled,keep) { mutableStateListOf<Turn>() }
    var ready by remember(owner,enabled,keep){mutableStateOf(!keep)}
    var readReply by remember(owner){mutableStateOf<String?>(null)}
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
                val turns=withContext(Dispatchers.IO){storage.loadOrubusTurns(owner)}
                history.addAll(turns)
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
    // Retire the web route without changing a user's explicit guest-text preference.
    LaunchedEffect(opts?.on("guestRoute",default=true)){
        if(opts?.on("guestRoute",default=true)==false){
            prefs.option("deviceAI",true)
            prefs.option("guestRoute",true)
        }
    }
    val focus=remember { FocusRequester() }
    val focusManager=LocalFocusManager.current
    val activity=androidx.compose.ui.platform.LocalContext.current.exwaActivity()
    val plugin=opts?.let{!it.on("guestRoute",default=true) || it.on("deviceAI",default=true)}==true
    var task by remember(plugin,owner){mutableStateOf(AiTask.Chat)}
    var model by remember(owner){mutableStateOf(DuckModels.defaults.first())}
    var menu by remember{mutableStateOf(false)}
    var inspectedPhoto by remember(owner){mutableStateOf<ByteArray?>(null)}
    inspectedPhoto?.let{OrubusPhotoViewer(it){inspectedPhoto=null}}
    var photo by remember(owner,plugin){mutableStateOf<ByteArray?>(null)}
    var streaming by remember{mutableStateOf("")}
    var preview by remember(owner){mutableStateOf<ByteArray?>(null)}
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
        history.addAll(turns)
        session++
        task=AiTask.Chat
        photo=null
        error=null
        draft=""
        showThreads=false
    }
    suspend fun persist(){
        if(!keep)return
        val turns=history.takeLast(60).map{it.mine to it.text}
        val times=history.takeLast(60).map{it.created}
        val account=owner
        try { withContext(Dispatchers.IO){
            if(prefs.phone.first()==account && prefs.options.first().on("guestHistory"))
                storage.saveGuestHistory(account,turns,times)
        } }
        catch(e:CancellationException){throw e}
        catch(_:Exception){error="Reply received. Couldn’t save this conversation locally."}
    }
    fun openVoice(read:String?=null){
        if(busy || !enabled || !ready || !plugin)return
        focusManager.clearFocus()
        readReply=read
        voice=true
    }
    fun chooseTool(option:AiTask){
        if(busy || !enabled || !plugin)return
        menu=false
        if(option==AiTask.See){
            picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } else {
            photo=null
            task=option
            focus.requestFocus()
        }
    }
    var local by remember(owner,enabled){mutableStateOf<LocalCommand?>(null)}
    fun send(retry:String?=null){
        if(busy || !ready || !enabled || opts==null)return
        val pending = retry ?: draft.trim().ifBlank{"Describe this photo."}
        if(retry==null && task==AiTask.Chat && photo==null && openLocal!=null) {
            LocalCommand.parse(pending)?.let {
                focusManager.clearFocus()
                error=null
                local=it
                return
            }
        }
        busy = true
        error = null
        val request=if(plugin && retry==null)promptTask(task,pending) else task
        task=request
        preview=null
        pendingTurn=if(retry==null)pending else null
        focusManager.clearFocus()
        sendingJob=scope.launch {
            try {
                val prompt=guestPrompt(pending,if(retry==null)history else history.dropLast(2),opts?.on("guestContext")==true)
                val response=if(plugin)OrubusPlugin.ask(requireNotNull(activity),request,
                    if(request==AiTask.Chat || request==AiTask.See)prompt else pending,model.id,photo,owner,
                    preview={frame->launch(Dispatchers.Main.immediate){if(pendingTurn!=null)preview=frame}}){chunk->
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
                persist()
            } catch (e: CancellationException) {
                throw e
            } catch (_: GuestLimit) {
                error = "Daily guest limit reached. Your draft is still here."
            } catch (e: Exception) {
                error = if(plugin)orubusFailure(request,e) else "Couldn’t send the guest message. Your draft is still here."
            } finally {
                preview=null
                pendingTurn=null
                streaming=""
                busy = false
            }
        }
    }
    if(opts==null){
        LoadingRows("Messages",3)
        return
    }
    val acknowledged=opts?.on("nativeAiNotice")==true
    if(enabled && plugin && !acknowledged){
        AlertDialog(onDismissRequest=back,title={Text("Orubus AI on this device")},
            text={Text("AI can make mistakes. Online services process your prompts and selected photos. Starting a voice call streams microphone audio to an external voice provider. Include recent text only if you choose to. Save generated images to keep them.")},
            confirmButton={TextButton(onClick={scope.launch{prefs.option("deviceNotice",true);prefs.option("aiNoticeSeen",true);prefs.option("nativeAiNotice",true)}}){Text("Continue")}},
            dismissButton={TextButton(onClick=back){Text("Cancel")}})
        return
    }
    when(val action=local) {
        LocalCommand.Schedules,LocalCommand.Access -> {
            androidx.activity.compose.BackHandler { local=null }
            if(action==LocalCommand.Schedules)app.orubus.exwa.features.AutomationScreen(storage,prefs){local=null}
            else AiAccountAccess(prefs,"",accountPhoto){local=null}
            return
        }
        is LocalCommand.Conversation -> if(openLocal!=null) {
            ReviewConversation(action,chats,prefs,{ local=null },openLocal)
        }
        null -> Unit
    }
    if(voice && enabled && ready && plugin){
        OrubusVoice(exit={voice=false;readReply=null},readReply=readReply,
            allowMicrosoft=opts?.on("export",default=true)==true,history=if(readReply==null)voiceHistory(history,model.id) else null,exchange={words,reply->
            history.add(Turn(true,words))
            history.add(Turn(false,reply))
            canRegenerate=false
            scope.launch { persist() }
        })
        return
    }
    if (settings) {
        AiSettings(prefs) { settings = false }
        return
    }
    // Anchor the submitted prompt once. Do not drag someone away from a
    // previous answer as tokens arrive or re-scroll when streaming finishes.
    val motion=LocalMotion.current
    val waiting=pendingTurn!=null
    LaunchedEffect(session,waiting,ready){
        if(ready && (history.isNotEmpty() || waiting)){
            val index=history.size+if(waiting)1 else 0
            if(waiting && motion)list.animateScrollToItem(index) else list.scrollToItem(index)
        }
    }
    LaunchedEffect(error){
        if(error!=null)list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1)-1)
    }
    var shareHint by remember(session){mutableIntStateOf(0)}
    var confirmNew by remember{mutableStateOf(false)}
    var navigation by remember{mutableStateOf(false)}
    fun newChat(){
        if(busy)return
        scope.launch{
            busy=true
            try{
                if(keep)withContext(Dispatchers.IO){storage.switchThread(owner,null)}
                history.clear()
                error=null;draft="";photo=null;session++
                task=AiTask.Chat
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error="Couldn’t archive this chat. Check saved conversations."}
            finally{busy=false}
        }
    }
    if(confirmNew)AlertDialog(onDismissRequest={confirmNew=false},title={Text("Start a new chat?")},
        text={Text(if(keep)"The current chat will be archived. Unsent drafts and unsaved artwork will be lost."
            else "This temporary chat, drafts and unsaved images will be cleared.")},
        confirmButton={TextButton({confirmNew=false;newChat()}){Text("New chat")}},
        dismissButton={TextButton({confirmNew=false}){Text("Cancel")}})
    val canvas=orubusCanvas()
    val controls=orubusSurface()
    val ink=palette.text
    val liquid=LocalLiquidMode.current
    val compact=LocalConfiguration.current.screenWidthDp<360 || LocalDensity.current.fontScale>1.2f
    val density=LocalDensity.current
    var composerHeight by remember(density){mutableIntStateOf(with(density){64.dp.roundToPx()})}
    var headerHeight by remember(density){mutableIntStateOf(with(density){58.dp.roundToPx()})}
    val lens=chatNotchGap()
    Column(Modifier.fillMaxSize().orubusBackdrop(canvas)
        .then(if(lens>0.dp)Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Bottom))
            else Modifier.safeDrawingPadding()).imePadding(),
        horizontalAlignment=Alignment.CenterHorizontally) {
        if(enabled && !plugin && opts?.on("aiNoticeSeen")==false){
            fun accept(){scope.launch{prefs.option("aiNoticeSeen",true)}}
            AlertDialog(onDismissRequest={accept()},title={Text("Before you chat")},text={Text(warning+" Only share details you want the selected service to receive.")},
                confirmButton={TextButton(onClick={accept()}){Text("Got it")}})
        }
        LaunchedEffect(shareHint){if(shareHint>0){kotlinx.coroutines.delay(5000);shareHint=0}}
        val empty=history.isEmpty() && !busy
        Box(Modifier.widthIn(max=740.dp).fillMaxWidth().zIndex(1f).glassForeground()
            .onSizeChanged{headerHeight=it.height}){
        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=if(lens>0.dp)2.dp else 6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Box{
                IconButton({navigation=true},Modifier.size(48.dp).orubusPanel(Round)){
                    Icon(Icons.Outlined.ShortText,"Conversation menu",Modifier.size(26.dp),tint=ink)
                }
                DropdownMenu(navigation,{navigation=false},shape=RoundedCornerShape(22.dp),containerColor=controls){
                    DropdownMenuItem(text={Text("Back to EXWA")},leadingIcon={Icon(Icons.Outlined.ArrowBack,null)},
                        onClick={navigation=false;back()})
                    if(keep)DropdownMenuItem(text={Text("Conversations")},enabled=!busy,leadingIcon={Icon(Icons.Outlined.History,null)},
                        onClick={navigation=false;if(draft.isNotBlank() || photo!=null)discardDraft=true else showThreads=true})
                    if(plugin && enabled)DropdownMenuItem(text={Text(model.label)},enabled=!busy,
                        leadingIcon={Icon(Icons.Outlined.AutoAwesome,null)},onClick={navigation=false;modelsOpen=true})
                    DropdownMenuItem(text={Text("AI settings")},enabled=!busy,
                        leadingIcon={Icon(Icons.Outlined.Settings,null)},onClick={navigation=false;settings=true})
                }
                DropdownMenu(modelsOpen,{modelsOpen=false},shape=RoundedCornerShape(22.dp),containerColor=controls){
                    DuckModels.defaults.forEach{item->
                        DropdownMenuItem(text={Text(item.label)},
                            trailingIcon={if(model.id==item.id)Icon(Icons.Filled.Check,"Selected")},
                            onClick={model=item;modelsOpen=false})
                    }
                }
            }
            Row(Modifier.orubusPanel(Round),verticalAlignment=Alignment.CenterVertically){
                if(!empty)IconButton(enabled=!busy,onClick={
                    if(!keep || draft.isNotBlank() || photo!=null || history.any{it.art!=null})confirmNew=true else newChat()
                },modifier=Modifier.size(46.dp)){Icon(Icons.Outlined.EditNote,"New chat",Modifier.size(25.dp),tint=ink)}
                Box{
                    IconButton(enabled=!busy,onClick={overflow=true},modifier=Modifier.size(46.dp)){
                        Icon(if(empty)Icons.Outlined.ChatBubbleOutline else Icons.Outlined.MoreVert,"Conversation options",tint=ink)
                    }
                    DropdownMenu(overflow,{overflow=false},shape=RoundedCornerShape(22.dp),containerColor=controls){
                        if(history.isNotEmpty()){
                            DropdownMenuItem(text={Text("Share chat text")},leadingIcon={Icon(Icons.Outlined.Share,null)},onClick={
                                overflow=false
                                activity?.shareOrubus(history.joinToString("\n\n"){(if(it.mine)"You · " else "Orubus · ")+it.text})
                            })
                            DropdownMenuItem(text={Text("Clear current chat")},leadingIcon={Icon(Icons.Outlined.DeleteOutline,null)},onClick={overflow=false;erase=true})
                        }
                        DropdownMenuItem(text={Text("AI settings")},onClick={overflow=false;settings=true})
                    }
                }
            }
        }
        }
        if(shareHint>0 && history.isNotEmpty())androidx.compose.ui.window.Popup(
            alignment=Alignment.TopCenter,onDismissRequest={shareHint=0},
            properties=androidx.compose.ui.window.PopupProperties(focusable=false)){
            Row(Modifier.statusBarsPadding().widthIn(max=700.dp).fillMaxWidth().padding(16.dp).orubusPanel(app.orubus.exwa.glass.Squircle(24.dp))
                .clickable{shareHint=0;activity?.shareOrubus(history.joinToString("\n\n"){(if(it.mine)"You · " else "Orubus · ")+it.text})}
                .padding(horizontal=20.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Share a copy of this chat?",color=ink,fontWeight=FontWeight.SemiBold)
                    Text("Only the text will be shared",color=ink.copy(.68f))
                }
                Icon(Icons.Outlined.Share,"Share chat text",Modifier.size(44.dp).background(ink,Round).padding(11.dp),tint=canvas)
            }
        }
        // Extend only the scrolling layer. Real messages move under the
        // controls, while their final resting positions remain readable.
        val topBand=if(liquid)with(density){headerHeight.toDp()} else 0.dp
        val bottomBand=if(liquid && enabled && (task==AiTask.Chat || waiting))
            with(density){composerHeight.toDp()} else 0.dp
        LazyColumn(Modifier.weight(1f).widthIn(max=720.dp).fillMaxWidth()
            .then(if(liquid)Modifier.behindControls(topBand,bottomBand) else Modifier),state=list,
            contentPadding=PaddingValues(start=16.dp,end=16.dp,top=14.dp+topBand,bottom=14.dp+bottomBand),
            verticalArrangement=Arrangement.spacedBy(20.dp)){
            item("welcome"){
                if(history.isEmpty() && !busy && ready && (initial.isNotBlank() || !enabled))
                    OrubusWelcome(initial.isNotBlank(),enabled,plugin,
                        draw={chooseTool(AiTask.Create)},see={chooseTool(AiTask.See)},
                        search={chooseTool(AiTask.Web)},voice={openVoice()})
            }
            itemsIndexed(history){index,turn->
                Column(Modifier.fillMaxWidth()){
                    turn.art?.let{art->
                        val reveal=remember(art){Animatable(if(motion)0f else 1f)}
                        LaunchedEffect(art){reveal.animateTo(1f,tween(430))}
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).graphicsLayer{
                            alpha=reveal.value
                            scaleX=.975f+.025f*reveal.value
                            scaleY=scaleX
                        }) { GeneratedArt(art) }
                    }
                    if(turn.art==null || turn.text!="Generated image"){
                        val repeatLast=canRegenerate && !busy && draft.isEmpty() && plugin &&
                            task==AiTask.Chat && index==history.lastIndex && index>0 && turn.art==null
                        OrubusTurn(turn.text,turn.mine,time=turn.created,onHold={shareHint++},
                            voice=if(plugin && enabled && !busy)({openVoice(turn.text)})else null,
                            ask=if(busy)null else ({selection->
                                val joined=listOf(draft,selection).filter{it.isNotBlank()}.joinToString("\n")
                                if(joined.length>4000)context.notice("Select less text to fit this draft.")
                                else {draft=joined;focus.requestFocus()}
                            }),retry=if(!repeatLast)null else ({
                            if(!busy && index==history.lastIndex)send(history[index-1].text)
                        }))
                    }
                }
            }
            pendingTurn?.let{message->item("submitted"){OrubusTurn(message,true)}}
            if(streaming.isNotBlank())item("stream"){OrubusTurn(streaming,false,true)}
            if(waiting && streaming.isBlank())item("processing"){OrubusWaiting(task,preview)}
            else if(busy && pendingTurn==null && streaming.isBlank())item("busy"){OrubusWaiting(AiTask.Chat)}
            if(!ready && error==null)item{LoadingRows("Messages",3)}
            error?.let { message -> item("error") { Text(message,
                modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite}, color=MaterialTheme.colorScheme.error) } }
        }
        if (!enabled) {
            Text("Orubus receives and may save what you send. Remove private details first.",
                modifier = Modifier.padding(horizontal = 18.dp), color = palette.textDim, fontSize = 13.sp)
            Button(onClick = { settings = true }, modifier = Modifier.padding(horizontal = 18.dp)) {
                Text("Review AI settings")
            }
        }
        if(plugin && enabled && task!=AiTask.Chat && !waiting){
            Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                photo?.let{coil.compose.AsyncImage(it,"Selected photo",Modifier.size(76.dp).clip(RoundedCornerShape(14.dp)).clickable{inspectedPhoto=it},contentScale=ContentScale.Crop)}
                Text(task.label,Modifier.weight(1f).padding(start=10.dp),color=palette.text)
                IconButton(enabled=!busy,onClick={photo=null;task=AiTask.Chat}){Icon(Icons.Filled.Close,"Remove tool")}
            }
        }
        val shape=RoundedCornerShape(26.dp)
        Row(Modifier.widthIn(max=660.dp).fillMaxWidth(if(compact).96f else .84f)
            .glassForeground().onSizeChanged{composerHeight=it.height}.padding(vertical=8.dp)
            .orubusPanel(shape).then(if(liquid)Modifier else Modifier.border(1.dp,ink.copy(alpha=.1f),shape))
            .padding(start=2.dp,end=8.dp,top=3.dp,bottom=3.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if(plugin && enabled)Box{
                IconButton(enabled=!busy && ready,onClick={menu=true},modifier=Modifier.size(42.dp)){Icon(Icons.Filled.Add,"AI tools",Modifier.size(28.dp),tint=ink)}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    listOf(AiTask.Create,AiTask.See,AiTask.Web,AiTask.Chat).forEach{option->
                        DropdownMenuItem(text={Text(option.label)},leadingIcon={Icon(when(option){
                            AiTask.Create->Icons.Filled.Palette
                            AiTask.See->Icons.Filled.Image
                            AiTask.Web->Icons.Filled.Language
                            AiTask.Chat->Icons.Filled.ChatBubbleOutline
                        },null)},onClick={chooseTool(option)})
                    }
                    DropdownMenuItem(text={Text("Import text")},leadingIcon={Icon(Icons.Filled.Description,null)},onClick={
                        menu=false
                        importFile.launch(arrayOf("text/*","application/json"))
                    })
                    DropdownMenuItem(text={Text("Voice chat")},leadingIcon={Icon(Icons.Filled.GraphicEq,null)},
                        onClick={menu=false;openVoice()})
                }
            }
            BasicTextField(value=if(pendingTurn!=null)"" else draft,onValueChange={draft=it.take(4000)},
                enabled=enabled && !busy && ready,maxLines=5,modifier=Modifier.weight(1f).focusRequester(focus)
                    .semantics{contentDescription="Message Orubus"}.padding(horizontal=6.dp,vertical=8.dp),
                textStyle=MaterialTheme.typography.bodyLarge.copy(color=ink,fontSize=19.sp,lineHeight=25.sp),
                cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox={input->Box{
                    if(draft.isEmpty() || pendingTurn!=null)Text(when(task){
                        AiTask.Create->"Describe an image"
                        AiTask.Web->"Search the web"
                        AiTask.See->"Ask about this photo"
                        else->"Ask Orubus"
                    },color=ink.copy(if(liquid).76f else .58f),fontSize=if(compact)17.sp else 19.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    input()
                }})
            val canTalk=plugin && draft.isBlank() && task==AiTask.Chat
            if(!busy && enabled)DictatePrompt(ready){words->
                draft=listOf(draft,words).filter{it.isNotBlank()}.joinToString(" ").take(4000)
                focus.requestFocus()
            }
            FilledIconButton(modifier=Modifier.size(36.dp),
                colors=IconButtonDefaults.filledIconButtonColors(containerColor=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary),
                enabled=enabled && ready && (busy && sendingJob?.isActive==true ||
                !busy && (canTalk || draft.isNotBlank() || task==AiTask.See && photo!=null)),
                onClick={when{busy->sendingJob?.cancel();canTalk->openVoice();else->send()}}){
                when{
                    busy->Icon(Icons.Filled.Stop,"Stop response")
                    canTalk->Icon(Icons.Filled.GraphicEq,"Start voice chat")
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
                LaunchedEffect(o.on("guestRoute",default=true)){
                    if(!o.on("guestRoute",default=true)){
                        prefs.option("deviceAI",true)
                        prefs.option("guestRoute",true)
                    }
                }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("Use full Orubus features",Modifier.weight(1f),color=palette.text)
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
            Text("Voice and privacy",style=MaterialTheme.typography.titleMedium,color=palette.text)
            Text("Online services process prompts and selected photos. During live calls, microphone audio is sent to a remote voice provider. Voice context is off by default. Completed transcripts follow your chat history setting. Only send content you have permission to share.",color=palette.textDim)
            Text("The optional guest service receives your prompts and may retain a copy. Automatic rewriting shares saved templates for chats you authorize. Turning off AI prevents new requests.",color=palette.textDim)
            TextButton(onClick = { uri.openUri("https://orubus-ai.pages.dev/legal") }) { Text("Read Orubus service policies") }
            Spacer(Modifier.height(12.dp))
        }
    }
}
