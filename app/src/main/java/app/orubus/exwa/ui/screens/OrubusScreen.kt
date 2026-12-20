package app.orubus.exwa.ui.screens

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
internal data class Turn(val mine: Boolean, val text: String)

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
                    withContext(Dispatchers.IO){storage.forgetGuestHistory()}
                    history.clear();session++;ready=true;error=null
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Couldn’t erase local history."}
                finally{busy=false}
            }
        }){Text("Clear")}},dismissButton={TextButton(onClick={erase=false}){Text("Cancel")}})
    val list = rememberLazyListState()
    val palette = LocalPal.current
    if (settings) {
        AiSettings(prefs) { settings = false }
        return
    }
    LaunchedEffect(history.size) {
        if (history.isNotEmpty()) list.animateScrollToItem(history.size)
    }
    Column(Modifier.fillMaxSize().background(palette.bg).systemBarsPadding().imePadding()) {
        if(opts?.on("aiNoticeSeen")==false){
            fun accept(){scope.launch{prefs.option("aiNoticeSeen",true)}}
            AlertDialog(onDismissRequest={accept()},title={Text("Before you chat")},text={Text(warning+" Only share details you want the selected service to receive.")},
                confirmButton={TextButton(onClick={accept()}){Text("Got it")}})
        }
        var speaking by remember{mutableStateOf(false)}
        LaunchedEffect(history.size){if(history.isNotEmpty()){speaking=true;kotlinx.coroutines.delay(2200);speaking=false}}
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=back){Icon(Icons.Filled.ArrowBackIosNew,"Back")}
            Text(if(busy)"Thinking…" else "Orubus AI",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            if(history.isNotEmpty() && opts?.on("guestRoute",default=true)==true)
                TextButton(enabled=!busy,onClick={erase=true}){Text("Clear")}
            IconButton(enabled=!busy,onClick={settings=true}){Icon(Icons.Filled.Settings,"AI settings")}
            FlyingFace(busy,speaking)
        }
        if(enabled && opts?.on("guestRoute",default=true)==false){
            DuckPage(draft){draft=it}
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                if (history.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (initial.isBlank()) "How can I help?" else "Review before sharing",
                            fontSize = 25.sp, fontWeight = FontWeight.Bold, color = palette.text)
                        if(initial.isNotBlank())Text("Edit your excerpt before sending.",color=palette.textDim)
                        if (draft.isBlank()) {
                            SuggestionChip(onClick = { draft = "Turn these notes into an action list with owners and deadlines.\n\n" },
                                label = { Text("Plan my follow-ups") })
                        }
                    }
                }
            }
            items(history) { turn ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (turn.mine) Arrangement.End else Arrangement.Start) {
                    SelectionContainer {
                        Text(turn.text, color = palette.text, modifier = Modifier.fillMaxWidth(0.9f)
                            .background(if (turn.mine) palette.bubbleOut else palette.surfaceHi, RoundedCornerShape(20.dp))
                            .padding(14.dp))
                    }
                }
            }
            if (busy || !ready && error==null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        }
        if (!enabled) {
            Text("Orubus receives and may save what you send. Remove private details first.",
                modifier = Modifier.padding(horizontal = 18.dp), color = palette.textDim, fontSize = 13.sp)
            Button(onClick = { settings = true }, modifier = Modifier.padding(horizontal = 18.dp)) {
                Text("Review AI settings")
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = draft, onValueChange = { draft = it.take(4000) },
                enabled = !busy, placeholder = { Text("Ask Orubus AI") }, maxLines = 5,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp))
            FilledIconButton(enabled = enabled && ready && opts!=null && draft.length<=4000 && draft.isNotBlank() && !busy, onClick = {
                val pending = draft.trim()
                busy = true
                error = null
                scope.launch {
                    try {
                        val prompt=guestPrompt(pending,history,opts?.on("guestContext")==true)
                        val answer = client.send(prompt)
                        history.add(Turn(true, pending))
                        history.add(Turn(false, answer))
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
                    } catch (_: GuestLimit) {
                        error = "Daily guest limit reached. Your draft is still here."
                    } catch (_: Exception) {
                        error = "No reply received. Check your connection and try again."
                    } finally {
                        busy = false
                    }
                }
            }) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send text to Orubus AI")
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
                    Text("Keeps up to 30 exchanges encrypted for this account. Changing this starts a new session. Turning it off deletes the saved history.",color=palette.textDim)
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
