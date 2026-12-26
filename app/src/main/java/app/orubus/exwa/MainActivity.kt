package app.orubus.exwa

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntOffset
import app.orubus.exwa.ui.screens.pageEntrance
import app.orubus.exwa.ui.screens.sectionEntrance
import androidx.compose.foundation.border
import app.orubus.exwa.ui.theme.CollectionStyle
import app.orubus.exwa.ui.theme.LocalCollection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import app.orubus.exwa.ui.screens.MascotOverlay
import app.orubus.exwa.ui.screens.MascotButton
import app.orubus.exwa.ui.screens.MascotDrag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt
import androidx.compose.ui.text.style.TextOverflow
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Brush
import app.orubus.exwa.ui.screens.OrubusScreen
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.CrashNet
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.glass.glassForeground
import app.orubus.exwa.glass.LocalLiquidMode
import app.orubus.exwa.notify.NotificationEngine
import app.orubus.exwa.ui.screens.BrandScreen
import app.orubus.exwa.ui.screens.ChatScreen
import app.orubus.exwa.ui.screens.ChatsScreen
import app.orubus.exwa.ui.screens.CommunitiesScreen
import app.orubus.exwa.ui.screens.CallsScreen
import app.orubus.exwa.ui.screens.PairScreen
import app.orubus.exwa.ui.screens.SetupWizardScreen
import app.orubus.exwa.ui.screens.UpdatesScreen
import app.orubus.exwa.ui.screens.YouScreen
import app.orubus.exwa.glass.ExwaGlassRoot
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.ExwaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flowOn
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.HistoryReader
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject

// A Compose Dialog supplies a themed ContextWrapper, including on the second account.
internal fun android.content.Context.exwaActivity():MainActivity?{
    var current:android.content.Context=this
    while(current is android.content.ContextWrapper){
        if(current is MainActivity)return current
        val next=current.baseContext?:break
        if(next===current)break
        current=next
    }
    return null
}

open class MainActivity : ComponentActivity() {

    internal var incomingShare by mutableStateOf<IncomingShare?>(null)
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        intent.reviewShare(this)?.let{incomingShare=it}
    }
    private var unlocked by mutableStateOf(false)
    private var checking = false
    internal var immersiveEnabled=false
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && immersiveEnabled)app.orubus.exwa.ui.screens.edgeWindow(window,true)
    }
    private var secureApp=true
    private var secureChat=false
    fun securePrivateChat(value:Boolean) {
        secureChat=value
        val flag=android.view.WindowManager.LayoutParams.FLAG_SECURE
        if(secureApp || secureChat) window.addFlags(flag) else window.clearFlags(flag)
    }
    private var afterUnlock:(()->Unit)?=null
    fun authenticate(action:()->Unit) {
        if(checking) return
        val intent=runCatching{deviceCredentialsIntent()}.getOrNull()
        if(intent==null) {
            android.widget.Toast.makeText(this,"Set a device screen lock first.",android.widget.Toast.LENGTH_LONG).show()
            return
        }
        afterUnlock=action
        checking=true
        try{if(android.os.Build.VERSION.SDK_INT>=30) {
            val auth=android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val prompt=android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle("Unlock exwa").setAllowedAuthenticators(auth).build()
            prompt.authenticate(android.os.CancellationSignal(),mainExecutor,
                object:android.hardware.biometrics.BiometricPrompt.AuthenticationCallback(){
                    override fun onAuthenticationSucceeded(result:android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                        completeAuth(true)
                    }
                    override fun onAuthenticationError(code:Int,message:CharSequence){completeAuth(false)}
                })
        } else lockLauncher.launch(intent)
        }catch(_:RuntimeException){
            android.widget.Toast.makeText(this,"Couldn’t open screen lock. Try again.",android.widget.Toast.LENGTH_SHORT).show()
            completeAuth(false)
        }
    }
    private fun completeAuth(success:Boolean) {
        checking=false
        val action=afterUnlock
        afterUnlock=null
        if(isDestroyed || isFinishing) return
        if(success) { unlocked=true; action?.invoke() } else if(!unlocked) finish()
    }
    private var lockOnExit = true
    private lateinit var prefs: ExwaPrefs

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) {
            app.orubus.exwa.data.MediaDirs.ensure(applicationContext)
        }
        Accounts.activate(this)
        if (checking || unlocked || CrashNet.safeMode) return
        lifecycleScope.launch {
            if (prefs.appLock.first()) requestUnlock() else unlocked = true
        }
    }

    override fun onStop() {
        if (lockOnExit && !checking && !isChangingConfigurations) unlocked = false
        super.onStop()
    }

    private val lockLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        completeAuth(result.resultCode == android.app.Activity.RESULT_OK)
    }

    private fun deviceCredentialsIntent(): android.content.Intent? {
        val km = getSystemService(android.app.KeyguardManager::class.java) ?: return null
        if (!km.isDeviceSecure) return null
        return km.createConfirmDeviceCredentialIntent("Unlock exwa", "Your screen lock protects this app")
    }

    /** App lock + vault unlock — launches the system credential screen. */
    fun requestUnlock() {
        if (checking) return
        if(deviceCredentialsIntent()==null) { finish(); return }
        authenticate { unlocked=true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // the system navigation strip must never render as a black bar —
        // edge-to-edge plus no enforced contrast means the app draws behind
        // the gesture area and the strip takes the content's color
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            window.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
        }
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }

        check(javaClass==Accounts.activity())
        if(savedInstanceState==null)incomingShare=intent.reviewShare(this)
        prefs = ExwaPrefs(this)
        lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.flow.combine(prefs.phone,prefs.linked) {phone,linked->phone to linked}
                .collect {(phone,linked)->runCatching {Accounts.publish(this@MainActivity,phone,linked)}}
        }
        lifecycleScope.launch { prefs.appLock.collect { lockOnExit = it } }
        lifecycleScope.launch {
            prefs.screenshotProtection.collect { protect ->
                secureApp=protect
                securePrivateChat(secureChat)
            }
        }
        setContent {
            if (CrashNet.safeMode) {
                // two launches in a row died before the main thread even
                // answered — skip every engine, every theme, every flow and
                // open the plain recovery screen instead. From here the user
                // can copy the diagnostics report, switch to the no-glass
                // Material look, or retry without touching stored data.
                app.orubus.exwa.ui.screens.RecoveryScreen()
                return@setContent
            }
            if (!unlocked) return@setContent
            val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "whatsapp")
            val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
            val linked by prefs.linked.collectAsStateWithLifecycle(initialValue = false)
            val wizardDone by prefs.wizardDone.collectAsStateWithLifecycle(initialValue = true)
            val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

            val light = darkMode == "light" || (darkMode == "system" && !androidx.compose.foundation.isSystemInDarkTheme())
            androidx.compose.runtime.SideEffect {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = light && linked
                bars.isAppearanceLightNavigationBars = light || !linked
            }
            val themeOptions by prefs.options.collectAsStateWithLifecycle(initialValue=null)
            val style=CollectionStyle.find(themeOptions?.get("interface"))
            val chosen=style?.let{ themeOptions?.get("accent-"+it.key).orEmpty().ifBlank{it.accent.id} } ?: accentId
            ExwaTheme(typeName=themeOptions?.get("typeName").orEmpty(),accent = Accent.byId(chosen), darkMode = darkMode, style=style, ios = themeOptions?.get("interface")=="ios") {
                Root(
                    linked = linked,
                    wizardDone = wizardDone,
                    uiMode = uiMode,
                    prefs = prefs
                )
            }
        }
    }
}

@Composable
private fun Root(linked: Boolean, wizardDone: Boolean, uiMode: String, prefs: ExwaPrefs) {
    var showBrand by remember { mutableStateOf(true) }
    val ctx = LocalContext.current

    LaunchedEffect(Unit) {
        // Opening the local store does not depend on another account or a socket.
        ExEngineService.start(ctx)
        withContext(Dispatchers.IO) {
            Accounts.profiles(ctx).filter {it.linked && it.number!=Accounts.slot}.forEach { ExEngineService.start(ctx,it.number) }
        }
        showBrand = false
    }

    // the glass engine of the whole app — every glassPanel below refracts
    // the real backdrop through the Orubus UI library. ONLY in glass mode:
    // Material mode runs with zero graphics-engine code, so a device whose
    // GPU/shader stack went sick always has a fully working escape hatch.
    if (uiMode == "glass") {
        ExwaGlassRoot(modifier = Modifier.fillMaxSize()) {
            RootContent(linked, wizardDone, showBrand, uiMode, prefs)
        }
    } else {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            RootContent(linked, wizardDone, showBrand, uiMode, prefs)
        }
    }


}

@Composable
private fun RootContent(linked: Boolean, wizardDone: Boolean, showBrand: Boolean, uiMode: String, prefs: ExwaPrefs) {
    var repair by remember {mutableStateOf(false)}
    var account by remember {mutableStateOf("")}
    var checked by remember {mutableStateOf(false)}
    LaunchedEffect(linked,wizardDone) {
        if(!linked || !wizardDone) {repair=false;checked=false;return@LaunchedEffect}
        while(true) {
            val state=runCatching {CoreBus.request("pair.status").getJSONObject("result")}.getOrNull()
            if(state!=null && state.optBoolean("registered")) {
                if(state.optBoolean("needsRepair")) {
                    account=state.optString("phone").substringBefore('@').substringBefore(':').substringBefore('.')
                    repair=true
                }
                checked=true
                break
            }
            delay(2000)
        }
    }
    when {
        showBrand && !linked -> BrandScreen()
        !wizardDone -> SetupWizardScreen(prefs = prefs, onDone = { /* recomposed via prefs */ })
        !linked -> PairScreen(prefs = prefs)
        checked && repair -> {
            BackHandler { repair=false }
            PairScreen(prefs,account) { repair=false }
        }
        else -> MainNav(prefs = prefs, uiMode = uiMode)
    }
    // Show the actual import result once after linking.
    val celebrated by prefs.celebrated.collectAsStateWithLifecycle(initialValue = true)
    if (linked && !celebrated) {
        val summary by prefs.syncSummary.collectAsStateWithLifecycle(initialValue = "")
        LinkCelebration(summary, onDone = { rememberCelebrated(prefs) })
    }
}

private fun rememberCelebrated(prefs: ExwaPrefs) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        prefs.markCelebrated()
    }
}

@Composable
private fun LinkCelebration(summary: String, onDone: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxSize().glassForeground()
            .background(Color(0xFF0A0D12).copy(alpha = if(LocalLiquidMode.current).28f else .62f))
            .clickable(enabled = false, onClick = {}),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(26.dp)
                .fillMaxWidth()
                .glassPanel(RoundedCornerShape(26.dp), dark = true, intensity = 1.2f)
                .background(if(LocalLiquidMode.current)Color.Transparent else Color(0xEB171A20), RoundedCornerShape(26.dp))
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "You're linked",
                fontSize = 19.sp,
                fontWeight = FontWeight.Black,
                color = Color.White
            )
            Spacer(Modifier.height(8.dp))
            Text(
                summary.ifBlank { "Your device is linked. Check your chats for new messages." },
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                color = Color.White.copy(alpha = 0.74f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent)
                    .clickable(onClick = onDone)
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Got it",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun MainNav(prefs: ExwaPrefs, uiMode: String) {
    val portraits = remember { app.orubus.exwa.ui.components.Portraits() }
    androidx.compose.runtime.CompositionLocalProvider(app.orubus.exwa.ui.components.LocalPortraits provides portraits) {
        val active=LocalContext.current.exwaActivity()
        val share=active?.incomingShare
        LinkedScreens(prefs, uiMode)
        if(share!=null)key(share){
            app.orubus.exwa.ui.screens.ReviewIncomingShare(share,prefs){active.incomingShare=null}
        }
    }
}

@Composable
private fun LinkedScreens(prefs: ExwaPrefs, uiMode: String) {
    // the app resumes on the tab the user left — part of the exit snapshot
    var current by remember { mutableIntStateOf(0) }
    var restoredTab by remember { mutableStateOf(false) }
    var messageTarget by remember { mutableStateOf<String?>(null) }
    var openChatId by remember { mutableStateOf<String?>(null) }
    var localReply by remember(prefs) { mutableStateOf<Pair<String,Pair<String,String>>?>(null) }
    LaunchedEffect(openChatId) {
        if(localReply?.first!=openChatId)localReply=null
    }
    var focusPage by remember { mutableStateOf(false) }
    val selectedPost=androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf<String?>(null)}
    var accountPhoto by remember { mutableStateOf("") }
    val stash = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var aiDraft by remember { mutableStateOf<String?>(null) }
    val openSettings = { current = 4 }
    val ctx = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Reading the database no longer implicitly starts a socket request. Keep
    // the live event stream attached across cold starts and service restarts.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            var attempts = 0
            while (true) {
                if (!CoreBus.connected) {
                    if (attempts++ % 24 == 0) ExEngineService.start(ctx)
                    CoreBus.ensureEngineSocket()
                } else attempts = 0
                delay(if (CoreBus.connected) 3000L else 500L)
            }
        }
    }
    val history = remember(ctx) { HistoryReader(ctx.applicationContext) }
    val inboxStart=remember{android.os.SystemClock.elapsedRealtime()}
    var chats by remember { mutableStateOf<List<Chat>?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    var loadedFull by remember{mutableStateOf(false)}
    LaunchedEffect(prefs) {
        current = prefs.uiTab.first().takeIf { it in 0..4 } ?: 0
        restoredTab = true
    }
    var cacheChecked by remember(history){mutableStateOf(false)}
    // A dedicated job survives preference emissions, tab changes and sync storms.
    LaunchedEffect(history){
        try{
            val first=history.chats(firstScreen=true)
            if(!loadedFull && first.isNotEmpty())chats=first
        }catch(_:android.database.sqlite.SQLiteException){
            // The full refresh below retries while the engine initializes a new store.
        }finally{cacheChecked=true}
    }
    // Wait for both account maps before resolving the whole address book.
    // Placeholder maps used to start and discard multiple large SQLite scans.
    val naming by remember(prefs){
        kotlinx.coroutines.flow.combine(prefs.phoneAliases,prefs.localMatches){a,m->a to m}
            .flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue=null)
    val aliases=naming?.first.orEmpty()
    val matches=naming?.second.orEmpty()
    val chatListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var chatFilter by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var chatQuery by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { history.refreshNames();refreshTick++ }
    // One read serves the dock, list, group browser and chat titles. Collapse
    // bursts of history events and run the reads outside the render thread.
    LaunchedEffect(cacheChecked, naming, refreshTick) {
        if(!cacheChecked || naming==null)return@LaunchedEffect
        val refreshEvents = setOf("socket.opened", "connection.state", "message.new", "message.update", "message.status",
            "chats.updated", "history.progress")
        CoreBus.events.filter { it.optString("event") in refreshEvents }
            .onStart { emit(JSONObject()) }.conflate().collect {
                var retries=0
                while(true){
                    try {
                        val snapshot=history.chats(aliases, matches)
                        loadedFull=true
                        chats=snapshot
                        unavailable=false
                        break
                    }catch(_:android.database.sqlite.SQLiteException){
                        if(retries>=5){unavailable=true;break}
                        delay(120L shl retries)
                        retries++
                    }
                }
                delay(160)
            }
    }
    val labels by prefs.labels.collectAsStateWithLifecycle(initialValue = emptyMap())
    val vault by prefs.vaultChats.collectAsStateWithLifecycle(initialValue = null)
    val globalWallpaper by prefs.wallpaper.collectAsStateWithLifecycle(initialValue="Default")
    val options by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    if(options==null || vault==null || naming==null || !restoredTab){
        Box(Modifier.fillMaxSize().statusBarsPadding()){
            val destination=when(current){1->"Status";2->"Groups";3->"Calls";4->"Settings";else->"Chats"}
            app.orubus.exwa.ui.screens.LoadingRows(destination,9)
        }
        return
    }
    val opts=options ?: return
    val host=ctx.exwaActivity()?:return
    var privateList by remember { mutableStateOf(false) }
    fun openResult(id:String,message:String) {
        if(opts.concealed(id) || id.isBlank())return
        messageTarget=message
        openChatId=id
    }
    fun navigateTo(id:String) {
        val open:()->Unit={ privateList=false;messageTarget=null; openChatId=id }
        if(opts.concealed(id)) host.authenticate(open) else open()
    }
    var statusMode by remember{mutableStateOf<app.orubus.exwa.ui.screens.StatusSeed?>(null)}
    val requested by app.orubus.exwa.notify.MessageAlerts.pendingChat.collectAsStateWithLifecycle()
    LaunchedEffect(requested,vault){
        val id=requested ?: return@LaunchedEffect
        val hidden=vault ?: return@LaunchedEffect
        app.orubus.exwa.notify.MessageAlerts.pendingChat.value=null
        if(!opts.concealed(id) && !hidden.contains(id)){aiDraft=null;statusMode=null;navigateTo(id)}
    }
    val privatePage=privateList || openChatId?.let {opts.concealed(it)}==true
    androidx.compose.runtime.DisposableEffect(privatePage) {
        host.securePrivateChat(privatePage)
        onDispose { host.securePrivateChat(false) }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        if(privatePage) { privateList=false; openChatId=null; aiDraft=null }
    }
    val authorLinks=remember(matches,aliases){matches+aliases}
    val privateAuthors=remember(vault,opts,authorLinks){opts.privateAuthors(vault,authorLinks)}
    val allRows = remember(chats, labels, vault,opts,privateAuthors) {
        val array = runCatching { JSONArray(vault ?: return@remember emptyList<Chat>()) }.getOrNull()
            ?: return@remember emptyList<Chat>()
        val hidden = (0 until array.length()).mapTo(hashSetOf()) { array.optString(it) }
        chats.orEmpty().filterNot { it.id in hidden }.map { chat ->
            val photo=opts.get("photo",chat.id).ifBlank {null}
            val author=privateAuthors?.let{chat.previewAuthor?.label(chat.id,opts,it,labels)}
            chat.copy(name=labels[chat.id] ?: chat.name,photoUri=photo ?: chat.photoUri,customPhoto=photo!=null,
                lastMessage=if(author==null)chat.lastMessage else "$author: "+chat.lastMessage,previewAuthor=null)
        }
    }
    val rows=remember(allRows,opts) { allRows.filterNot { opts.on("hidden",it.id) }.map {
        if(opts.on("locked",it.id)) it.copy(lastMessage="Locked conversation",unread=0) else it
    } }
    var measured by remember{mutableStateOf(false)}
    if(!measured && current==0 && openChatId==null && rows.any{it.hasContent && !it.archived}){
        LaunchedEffect(Unit){
            androidx.compose.runtime.withFrameNanos{}
            measured=true
            if(BuildConfig.DEBUG)android.util.Log.i("ExwaStartup","inboxFrameMs="+
                (android.os.SystemClock.elapsedRealtime()-inboxStart)+" full="+loadedFull)
        }
    }
    val memberNames = remember(rows) { rows.associate { it.id to it.name } }
    val unread = remember(rows) { rows.filter { !it.archived && it.hasContent }.sumOf { it.unread } }

    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val glass = uiMode == "glass" && LocalLiquidMode.current

    // ---- the ONLY honest auto-unbind --------------------------------------
    // the core emits pair.failed (reason=unlinked) when WhatsApp itself
    // rejects the device — the user removed it from their primary phone or
    // the edge expired the registration. That is the one event allowed to
    // return the app to the login screen. Lost connectivity, an engine
    // restart, a dead socket — none of those ever mean "logged out".
    LaunchedEffect(Unit) {
        CoreBus.events.collect { ev ->
            if (ev.optString("event") == "pair.failed") {
                val reason = ev.optJSONObject("data")?.optString("reason").orEmpty()
                if (reason == "unlinked") {
                    prefs.setLinked(false)
                    prefs.clearPairing()
                }
            }
        }
    }

    // snapshot: remember the tab for the next launch
    LaunchedEffect(current, restoredTab) {
        if (restoredTab) prefs.setUiTab(current)
    }

    // These stable IDs double as legacy preference values. Visual order is independent.
    val tabs = listOf(
        TabSpec("Chats", Icons.Filled.Forum, Icons.Outlined.Forum),
        TabSpec("Updates", Icons.Filled.DataUsage, Icons.Outlined.DataUsage),
        TabSpec("Groups", Icons.Filled.Groups, Icons.Outlined.Groups),
        TabSpec("Calls", Icons.Filled.Phone, Icons.Outlined.Phone),
        TabSpec("You", Icons.Filled.AccountCircle, Icons.Outlined.AccountCircle)
    )
    val ios=opts.get("interface")=="ios"
    val visibleTabs = destinations(opts.on("updatesTab",default=true),opts.on("groupsTab",default=true),opts.on("callsTab",default=true)).sorted()
    val drag=remember(current){MascotDrag()}
    LaunchedEffect(current,openChatId,aiDraft!=null,privateList) { focusPage=false }
    LaunchedEffect(Unit) {
        accountPhoto=runCatching { CoreBus.request("profile.get",JSONObject()).optJSONObject("result")?.optString("picture").orEmpty() }.getOrDefault("")
    }
    LaunchedEffect(visibleTabs,current) { if(current !in visibleTabs) current=0 }
    val immersive=opts.on("hideStatusBar",default=true)
    androidx.compose.runtime.DisposableEffect(immersive,host){
        (host as? MainActivity)?.immersiveEnabled=immersive
        app.orubus.exwa.ui.screens.edgeWindow(host.window,immersive)
        onDispose{
            (host as? MainActivity)?.immersiveEnabled=false
            app.orubus.exwa.ui.screens.edgeWindow(host.window,false)
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME){
        app.orubus.exwa.ui.screens.edgeWindow(host.window,immersive)
    }
    val inChat = openChatId != null
    var chatLeaving by remember(openChatId){mutableStateOf(false)}
    var chatSettled by remember(openChatId){mutableStateOf(false)}
    var chatReady by remember(openChatId){mutableStateOf(false)}
    // Only keep the inbox mounted for the duration of the slide. Other
    // destinations may run video, mark a status viewed or require a lock.
    val inboxBehind=current==0 && inChat && !privatePage && opts.on("motion",default=true) &&
        (!chatSettled || chatLeaving)
    fun closeConversation(){
        messageTarget=null
        openChatId=null
    }
    fun returnToList(){
        if(current==0 && !privatePage && opts.on("motion",default=true))chatLeaving=true
        else closeConversation()
    }
    BackHandler(enabled = privateList || aiDraft != null || inChat || current != 0) {
        when {
            privateList -> privateList=false
            aiDraft != null -> aiDraft = null
            inChat -> returnToList()
            else -> current = 0
        }
    }

    if(opts.on("callBanner",default=true))app.orubus.exwa.ui.screens.IncomingCallCard()
    androidx.compose.runtime.CompositionLocalProvider(app.orubus.exwa.features.LocalMotion provides opts.on("motion",default=true),app.orubus.exwa.ui.screens.LocalIos provides ios,app.orubus.exwa.ui.screens.LocalImmersive provides immersive) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val dark = darkMode == "dark" || darkMode == "amoled" || (darkMode == "system" && androidx.compose.foundation.isSystemInDarkTheme())
        // Only top-level pages with two separate control groups can share the camera row.
        val acrossLens = !privateList && !focusPage && app.orubus.exwa.ui.screens.chatNotchGap()>0.dp
        Box(Modifier.fillMaxSize().padding(top=if(app.orubus.exwa.ui.screens.CallLaunch.minimizedId!=null)64.dp else 0.dp)
            .then(if((inChat && !inboxBehind) || focusPage || acrossLens)Modifier else Modifier.displayCutoutPadding())){
        when {
            aiDraft != null -> {
                val publicChats=remember(rows,privateAuthors,opts) {
                    rows.filter { c -> !opts.concealed(c.id) &&
                        privateAuthors?.contains(app.orubus.exwa.data.HistoryReader.base(c.id))==false }
                }
                OrubusScreen(prefs,aiDraft.orEmpty(),publicChats,accountPhoto,{ id,reply ->
                    if(publicChats.any { it.id==id }) {
                        localReply=reply?.let { id to it }
                        aiDraft=null
                        navigateTo(id)
                    }
                }) { aiDraft=null }
            }
            privateList -> app.orubus.exwa.features.FeatureScreen("Hidden chats",{privateList=false}) {
                val hidden=allRows.filter {opts.on("hidden",it.id)}
                if(hidden.isEmpty()) Text("Tap a chat name to hide a conversation.")
                hidden.forEach { c -> app.orubus.exwa.features.FeatureRow(c.name,"Open private conversation",onClick={
                    privateList=false; messageTarget=null; openChatId=c.id
                }) }
            }
            inChat && !inboxBehind -> Unit
            else -> {
                val sectionMotion=sectionEntrance(current)
                stash.SaveableStateProvider(current) {
                Box(Modifier.fillMaxSize().then(sectionMotion).then(if(current==4 || current==1 && focusPage) Modifier else Modifier.navigationBarsPadding())
                    .then(if(current in 1..3 && !(current==1 && focusPage)) Modifier.statusBarsPadding().padding(bottom=if(glass)0.dp else 88.dp) else Modifier)) {
                    when (current) {
                        0 -> ChatsScreen(opts,rows, !loadedFull && !unavailable, unavailable, chatListState,
                            chatFilter, { chatFilter = it }, chatQuery, { chatQuery = it },
                            { refreshTick++ }, ::navigateTo, openSettings, drag, ::openResult)
                        1 -> UpdatesScreen(prefs, openSettings, ::navigateTo,rows.filterNot {opts.concealed(it.id)},accountPhoto,privateAuthors,{focusPage=it},selectedPost){seed->
                            statusMode=seed
                        }
                        2 -> CommunitiesScreen(rows, ::navigateTo, openSettings,!loadedFull && !unavailable && rows.none{it.isGroup})
                        3 -> CallsScreen(rows.filterNot {opts.concealed(it.id)},opts,openSettings,vault)
                        4 -> YouScreen(prefs,rows.filterNot {opts.concealed(it.id)},::navigateTo,
                            {host.authenticate {privateList=true}}, {focusPage=it},{accountPhoto=it},::openResult) { current=0 }
                    }
                }
                }
                val typingInInbox=current==0 && app.orubus.exwa.ui.screens.inboxKeyboardOpen()
                if (!glass && ((current == 0 && !typingInInbox) || current == 4 && !focusPage)) {
                    val bg = MaterialTheme.colorScheme.background
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                        .height(106.dp).background(Brush.verticalGradient(
                            if(LocalCollection.current!=null)listOf(Color.Transparent,bg.copy(.92f),bg,bg) else listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.42f), bg))))
                }
                if(!focusPage && !typingInInbox){
                    val buttons=visibleTabs.map{tabs[it]}
                    val position=visibleTabs.indexOf(current).coerceAtLeast(0)
                    val showAI=opts.on("nav",default=true)
                    val collection=LocalCollection.current
                    Row(Modifier.align(Alignment.BottomCenter).glassForeground().navigationBarsPadding().widthIn(max=520.dp)
                        .fillMaxWidth().then(if(collection!=null)Modifier.padding(horizontal=9.dp,vertical=8.dp)
                            else if(ios)Modifier.padding(horizontal=16.dp,vertical=10.dp)
                            else if(glass)Modifier.padding(horizontal=8.dp,vertical=6.dp)
                            else Modifier.background(app.orubus.exwa.ui.theme.LocalPal.current.bg).padding(start=2.dp,end=8.dp)),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(ios)10.dp else 2.dp)){
                        if(collection!=null)CollectionTabs(collection,buttons,position,unread,Modifier.weight(1f)){current=visibleTabs[it]}
                        else if(ios)FloatingTabBar(buttons,position,MaterialTheme.colorScheme.primary,
                            unread,glass,dark,Modifier.weight(1f),opts.on("labels"),accountPhoto){current=visibleTabs[it]}
                        else ClassicTabs(buttons,position,unread,opts.on("labels",default=true),Modifier.weight(1f)){current=visibleTabs[it]}
                        if(showAI){
                            Box(Modifier.size(if(ios)60.dp else 48.dp),
                                contentAlignment=Alignment.Center){
                                MascotButton(drag,{aiDraft=it},if(ios)60.dp else 48.dp)
                            }
                        }
                    }
                }
            }
        }
        }
        if(inChat && aiDraft==null && !privateList)key(openChatId){
            val id=requireNotNull(openChatId)
            BackHandler {returnToList()}
            CompositionLocalProvider(
                app.orubus.exwa.ui.screens.LocalPosters provides remember{app.orubus.exwa.ui.screens.ConversationPosters()},
                app.orubus.exwa.ui.screens.LocalOwnPortrait provides accountPhoto
            ){
                Box(Modifier.fillMaxSize().padding(top=if(app.orubus.exwa.ui.screens.CallLaunch.minimizedId!=null)64.dp else 0.dp)){
                    val thread:@Composable ()->Unit={
                        ChatScreen(id,allRows.firstOrNull{it.id==id},memberNames,authorLinks,privateAuthors,prefs,
                            opts,globalWallpaper,::returnToList,{aiDraft=it},messageTarget,{messageTarget=null},::navigateTo,
                            localReply?.takeIf{it.first==id}?.second,{localReply=null},
                            pageReady={chatReady=true},obscured=inboxBehind)
                    }
                    if(current==0 && !privatePage)app.orubus.exwa.ui.screens.SlidingPage(
                        leaving=chatLeaving,ready=chatReady,settled={chatSettled=true},
                        closed={if(openChatId==id)closeConversation()},content=thread)
                    else thread()
                }
            }
        }
        if(!inChat && !focusPage && statusMode==null)app.orubus.exwa.ui.screens.PlaybackStrip(Modifier.align(Alignment.TopCenter).displayCutoutPadding().statusBarsPadding())
        if(!inChat && !privateList && aiDraft==null && !focusPage)MascotOverlay(drag,rows,opts){aiDraft=it}
        statusMode?.let { mode->
            BackHandler {statusMode=null}
            androidx.compose.runtime.DisposableEffect(host){
                val controller=androidx.core.view.WindowCompat.getInsetsController(host.window,host.window.decorView)
                val previous=controller.isAppearanceLightStatusBars
                val nav=controller.isAppearanceLightNavigationBars
                controller.isAppearanceLightStatusBars=false
                controller.isAppearanceLightNavigationBars=false
                onDispose{controller.isAppearanceLightStatusBars=previous;controller.isAppearanceLightNavigationBars=nav}
            }
            Box(Modifier.fillMaxSize().background(Color.Black).then(pageEntrance(.065f,220,true))){
                app.orubus.exwa.ui.screens.StatusComposer({statusMode=null},prefs,mode)
            }
        }
        if(opts.on("calls",default=true))app.orubus.exwa.ui.screens.DirectCallHost(opts,rows,history)
    }
}
}

internal fun destinations(updates:Boolean,groups:Boolean,calls:Boolean)=buildList {
    if(updates) add(1)
    if(calls) add(3)
    if(groups) add(2)
    add(0)
    add(4)
}

@Composable
private fun FloatingTabBar(
    tabs: List<TabSpec>,
    selected: Int,
    accent: Color,
    unreadTotal: Int,
    glass: Boolean,
    darkTheme: Boolean = true,
    modifier: Modifier = Modifier,
    showLabels:Boolean=true,
    photo:String="",
    onSelect: (Int) -> Unit
) {
    Box(
        modifier
    ) {
        val shape = RoundedCornerShape(32.dp)
        val base = if (glass) {
            // The lens supplies its own luminance correction for icon contrast.
            Modifier.glassPanel(
                shape,
                dark = darkTheme,
                intensity = if(darkTheme)1.12f else .92f,
                blur = 6.dp,
                edgeWidth = 16.dp,
                distort = 11.dp
            )
        } else {
            Modifier.background(
                if (darkTheme) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.surface,
                shape
            )
        }
        BoxWithConstraints(base.fillMaxWidth().clip(shape)
            .padding(4.dp)) {
            // ---- the liquid blob — the selected tab's pill glides with
            // spring physics under the icons; one element, no static fills
            val slots=tabs.size.coerceAtMost(if(maxWidth>=192.dp)4 else 3)
            val itemW = maxWidth / slots
            val scroll=rememberScrollState()
            val density=androidx.compose.ui.platform.LocalDensity.current
            val motion=app.orubus.exwa.features.LocalMotion.current
            LaunchedEffect(selected,slots,itemW,tabs.size){
                androidx.compose.runtime.withFrameNanos{}
                val window=density.run{maxWidth.roundToPx()}
                val left=density.run{itemW.roundToPx()}*selected
                val right=left+density.run{itemW.roundToPx()}
                val to=when{
                    selected==0 -> 0
                    selected==tabs.lastIndex -> scroll.maxValue
                    left<scroll.value -> left
                    right>scroll.value+window -> right-window
                    else -> scroll.value
                }.coerceIn(0,scroll.maxValue)
                if(motion)scroll.animateScrollTo(to) else scroll.scrollTo(to)
            }
            val labels = showLabels && labelsFit(tabs, itemW, if(itemW<62.dp)10.sp else 11.sp)
            val tabH = if(labels) 58.dp else 52.dp
            var dragPx by remember(itemW,selected,tabs.size){mutableStateOf<Float?>(null)}
            val slotPx=with(density){itemW.toPx()}.coerceAtLeast(1f)
            val direction=if(androidx.compose.ui.platform.LocalLayoutDirection.current==androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f
            val choose by rememberUpdatedState(onSelect)
            val blobX = animateDpAsState(
                targetValue = itemW * ((dragPx ?: (slotPx*selected))/slotPx),
                animationSpec = if(app.orubus.exwa.features.LocalMotion.current) spring(dampingRatio = 0.72f, stiffness = 380f) else androidx.compose.animation.core.snap(),
                label = "tab-blob"
            )
            val selectionShape = RoundedCornerShape(28.dp)
            Box(Modifier.fillMaxWidth().height(tabH).clip(shape).horizontalScroll(scroll)){
            Box(
                Modifier
                    .offset { IntOffset(dragPx?.roundToInt() ?: blobX.value.roundToPx(),0) }
                    .width(itemW).height(tabH)
                    .clip(selectionShape)
                    .background(if(glass)MaterialTheme.colorScheme.primary.copy(alpha=if(darkTheme).24f else .15f)
                        else if(darkTheme)Color(0xff070a0e) else Color.White)
                    .then(if(glass)Modifier.border(.8.dp,Color.White.copy(.24f),selectionShape) else Modifier)
            )
            Row(
                Modifier.height(tabH),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { i, tab ->
                    val isSel = selected == i
                    Box(
                        Modifier
                            .width(itemW)
                            .height(tabH)
                            .clip(RoundedCornerShape(18.dp))
                            .then(if(isSel)Modifier.pointerInput(selected,slotPx,direction,tabs.size){
                                detectHorizontalDragGestures(
                                    onDragStart={dragPx=slotPx*selected},
                                    onDragCancel={dragPx=null},
                                    onDragEnd={
                                        val destination=((dragPx ?: slotPx*selected)/slotPx).roundToInt().coerceIn(tabs.indices)
                                        dragPx=null
                                        if(destination!=selected)choose(destination)
                                    }
                                ){change,delta->
                                    change.consume()
                                    dragPx=((dragPx ?: slotPx*selected)+direction*delta).coerceIn(0f,slotPx*tabs.lastIndex)
                                }
                            }else Modifier)
                            .semantics {if(!labels && tab.label=="You" && photo.isNotBlank()) contentDescription=tab.label}
                            .selectable(selected = isSel, role = Role.Tab, onClick = { onSelect(i) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment=Alignment.CenterHorizontally, verticalArrangement=Arrangement.Center) {
                            if(tab.label=="You" && photo.isNotBlank())
                                app.orubus.exwa.ui.components.Avatar("You",24.dp,imageUrl=photo)
                            else app.orubus.exwa.ui.screens.LineSymbol(tab.label,
                                if(isSel)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                if(labels)null else tab.label,isSel)
                            Spacer(Modifier.height(2.dp))
                            if(labels) Text(tab.label,fontSize=if(itemW<62.dp)10.sp else 11.sp,
                                lineHeight=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                                fontWeight=if(isSel)FontWeight.SemiBold else FontWeight.Medium,
                                color=if(isSel)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // badges — only when there is something real to show
                        when (tab.label) {
                            "Chats" -> if (unreadTotal > 0) Badge(
                                (if (unreadTotal > 99) "99+" else unreadTotal.toString()), accent,
                                Modifier.align(Alignment.TopEnd).padding(end=4.dp)
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun Badge(text: String, accent: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accent)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text,
            fontSize = (11f/androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)).sp,
            lineHeight = (15f/androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)).sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary
        )
    }
}

private data class TabSpec(
    val label: String,
    val filled: ImageVector,
    val outlined: ImageVector
)

internal fun showDockLabels(scale:Float, availablePx:Int, requiredPx:Int):Boolean =
    scale <= 1.45f && availablePx >= requiredPx && requiredPx > 0

// A mix of readable and ellipsized labels looks broken. Measure the selected
// weight once per configuration so changing tabs won't resize the dock.
@Composable
private fun labelsFit(tabs:List<TabSpec>, width:androidx.compose.ui.unit.Dp,
                      size:androidx.compose.ui.unit.TextUnit):Boolean {
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (density.fontScale > 1.45f) return false
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val style = androidx.compose.material3.LocalTextStyle.current.copy(fontSize=size,fontWeight=FontWeight.SemiBold)
    val required = remember(measurer,tabs,style,density) {
        tabs.maxOfOrNull { measurer.measure(it.label, style, softWrap=false,maxLines=1).size.width } ?: 0
    }
    return showDockLabels(density.fontScale, with(density) { (width - 4.dp).roundToPx() }, required)
}

@Composable
private fun ClassicTabs(tabs:List<TabSpec>,current:Int,count:Int,showLabels:Boolean,modifier:Modifier,choose:(Int)->Unit){
    val p=app.orubus.exwa.ui.theme.LocalPal.current
    val backing=if(LocalLiquidMode.current)
        Modifier.glassPanel(RoundedCornerShape(32.dp),dark=p.dark,blur=6.dp,edgeWidth=16.dp,distort=11.dp)
    else Modifier.background(p.bg)
    BoxWithConstraints(modifier.then(backing).padding(vertical=8.dp)){
    val labels=showLabels && labelsFit(tabs,maxWidth/tabs.size.coerceAtLeast(1),11.sp)
    Row(Modifier.fillMaxWidth().selectableGroup()){
        tabs.forEachIndexed{i,t->
            val active=i==current
            Column(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(18.dp))
                .selectable(selected=active,role=Role.Tab,onClick={choose(i)}).padding(vertical=3.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Box(contentAlignment=Alignment.Center){
                    Box(Modifier.width(58.dp).height(32.dp).background(if(active)MaterialTheme.colorScheme.primary.copy(alpha=.19f)
                        else Color.Transparent,RoundedCornerShape(20.dp)),contentAlignment=Alignment.Center){
                        Icon(if(active)t.filled else t.outlined,if(labels)null else t.label,tint=if(active)MaterialTheme.colorScheme.primary else p.textDim)
                    }
                    if(t.label=="Chats" && count>0)Badge(if(count>99)"99+" else count.toString(),MaterialTheme.colorScheme.primary,Modifier.align(Alignment.TopEnd))
                }
                if(labels)Text(t.label,color=if(active)p.text else p.textDim,fontSize=11.sp,lineHeight=17.sp,
                    fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
    }
}


@Composable
private fun CollectionTabs(style:CollectionStyle,tabs:List<TabSpec>,current:Int,count:Int,modifier:Modifier,choose:(Int)->Unit){
    val p=app.orubus.exwa.ui.theme.LocalPal.current
    val accent=MaterialTheme.colorScheme.primary
    val sun=style==CollectionStyle.SUN
    val iris=style==CollectionStyle.IRIS
    val frame=RoundedCornerShape(if(sun)12.dp else 32.dp)
    val animate=app.orubus.exwa.features.LocalMotion.current
    val liquid=LocalLiquidMode.current
    val backing=if(liquid) Modifier.glassPanel(frame,dark=p.dark,blur=6.dp,edgeWidth=16.dp,distort=11.dp)
        else Modifier.background(Brush.horizontalGradient(listOf(p.surface,p.surfaceHi,p.surface)),frame)
    BoxWithConstraints(modifier.then(backing).clip(frame)
        .then(Modifier.border(1.dp,p.divider,frame)).padding(horizontal=3.dp,vertical=4.dp)){
        val expanded=maxWidth >= (tabs.size*46+74).dp && androidx.compose.ui.platform.LocalDensity.current.fontScale<=1.25f
        val unit=maxWidth/(tabs.size+if(expanded)1.3f else 0f)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            tabs.forEachIndexed { i,t ->
                val on=i==current
                val span = androidx.compose.animation.core.animateFloatAsState(
                    if(on && expanded)2.3f else 1f,
                    animationSpec=androidx.compose.animation.core.tween(if(animate)220 else 0),label="Navigation width")
                val showCount=i==0 && count>0
                // Sample animation state during measurement. Icons, text and click
                // handlers no longer recompose on every frame of the dock expansion.
                Box(Modifier.layout { measurable, constraints ->
                    val width=(unit*span.value).roundToPx().coerceIn(constraints.minWidth,constraints.maxWidth)
                    val child=measurable.measure(constraints.copy(minWidth=width,maxWidth=width))
                    layout(width,child.height){child.placeRelative(0,0)}
                }.height(50.dp)){
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(if(sun)9.dp else 25.dp))
                    .background(if(on && !sun)if(iris || liquid)accent.copy(.19f) else accent else Color.Transparent)
                    .selectable(selected=on,role=Role.Tab,onClick={choose(i)}),contentAlignment=Alignment.Center){
                    val color=if(!on)p.textDim else if(liquid)p.text else if(iris || sun)accent else MaterialTheme.colorScheme.onPrimary
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
                        Icon(if(on)t.filled else t.outlined,t.label,Modifier.size(22.dp),tint=color)
                        if(on && expanded)Text(t.label,Modifier.padding(start=5.dp,end=if(showCount)12.dp else 0.dp),color=color,maxLines=1,
                            fontFamily=if(sun)FontFamily.Serif else FontFamily.Default,
                            fontSize=13.sp,fontWeight=FontWeight.SemiBold,overflow=TextOverflow.Ellipsis)
                    }
                    if(on && sun)Box(Modifier.align(Alignment.BottomCenter).width(26.dp).height(3.dp).background(accent,CircleShape))
                }
                if(showCount){
                    val badgeInk=if(on && !sun && !iris && !liquid)MaterialTheme.colorScheme.onPrimary else accent
                    Box(Modifier.align(Alignment.TopEnd).padding(end=4.dp,top=1.dp)
                        .background(badgeInk,CircleShape).defaultMinSize(minWidth=17.dp,minHeight=17.dp)
                        .padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                        val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                        Text(if(count>99)"99+" else count.toString(),fontSize=(10f/scale).sp,lineHeight=(13f/scale).sp,
                            fontWeight=FontWeight.Bold,color=if(on && !sun && !iris && !liquid)accent else MaterialTheme.colorScheme.onPrimary)
                    }
                }
                }
            }
        }
    }
}
