package app.orubus.exwa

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
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.HistoryReader
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject

open class MainActivity : ComponentActivity() {

    private var unlocked by mutableStateOf(false)
    private var checking = false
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
        val intent=deviceCredentialsIntent()
        if(intent==null) {
            android.widget.Toast.makeText(this,"Set a device screen lock first.",android.widget.Toast.LENGTH_LONG).show()
            return
        }
        afterUnlock=action
        checking=true
        if(android.os.Build.VERSION.SDK_INT>=30) {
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
                // Material look, or reset exwa completely.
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
            ExwaTheme(accent = Accent.byId(accentId), darkMode = darkMode) {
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
        // always-on engine: start as early as possible
        ExEngineService.start(ctx)
        withContext(Dispatchers.IO) {
            Accounts.profiles(ctx).filter {it.linked && it.number!=Accounts.slot}.forEach { ExEngineService.start(ctx,it.number) }
        }
        delay(320)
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

    // Show the actual import result once after linking.
    val celebrated by prefs.celebrated.collectAsStateWithLifecycle(initialValue = true)
    if (linked && !celebrated) {
        val summary by prefs.syncSummary.collectAsStateWithLifecycle(initialValue = "")
        LinkCelebration(summary, onDone = { rememberCelebrated(prefs) })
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
        showBrand -> BrandScreen()
        !wizardDone -> SetupWizardScreen(prefs = prefs, onDone = { /* recomposed via prefs */ })
        !linked -> PairScreen(prefs = prefs)
        checked && repair -> {
            BackHandler { repair=false }
            PairScreen(prefs,account) { repair=false }
        }
        else -> MainNav(prefs = prefs, uiMode = uiMode)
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
            .fillMaxSize()
            .background(Color(0xFF0A0D12).copy(alpha = 0.62f))
            .clickable(enabled = false, onClick = {}),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(26.dp)
                .fillMaxWidth()
                .glassPanel(RoundedCornerShape(26.dp), dark = true, intensity = 1.2f)
                .background(Color(0xEB171A20), RoundedCornerShape(26.dp))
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
        LinkedScreens(prefs, uiMode)
    }
}

@Composable
private fun LinkedScreens(prefs: ExwaPrefs, uiMode: String) {
    // the app resumes on the tab the user left — part of the exit snapshot
    var current by remember { mutableIntStateOf(0) }
    var restoredTab by remember { mutableStateOf(false) }
    var openChatId by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(false) }
    var aiDraft by remember { mutableStateOf<String?>(null) }
    val openSettings = { settings = true }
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
    val history = remember(ctx) { HistoryReader(ctx) }
    var chats by remember { mutableStateOf<List<Chat>?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    val matches by prefs.localMatches.collectAsStateWithLifecycle(initialValue = emptyMap())
    val aliases by prefs.phoneAliases.collectAsStateWithLifecycle(initialValue = emptyMap())
    val chatListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var chatFilter by remember { mutableIntStateOf(0) }
    var chatQuery by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { refreshTick++ }
    // One read serves the dock, list, group browser and chat titles. Collapse
    // bursts of history events and run the reads outside the render thread.
    LaunchedEffect(aliases, matches, refreshTick, settings, openChatId) {
        val refreshEvents = setOf("socket.opened", "message.new", "message.update",
            "chats.updated", "history.progress")
        CoreBus.events.filter { it.optString("event") in refreshEvents }
            .onStart { emit(JSONObject()) }.conflate().collect {
                try {
                    chats = history.chats(aliases, matches)
                    unavailable = false
                } catch (e: android.database.sqlite.SQLiteException) {
                    unavailable = true
                }
                delay(160)
            }
    }
    val labels by prefs.labels.collectAsStateWithLifecycle(initialValue = emptyMap())
    val vault by prefs.vaultChats.collectAsStateWithLifecycle(initialValue = null)
    val options by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val opts=options ?: return
    val host=ctx as MainActivity
    var privateList by remember { mutableStateOf(false) }
    fun navigateTo(id:String) {
        val open:()->Unit={ privateList=false; settings=false; openChatId=id }
        if(opts.concealed(id)) host.authenticate(open) else open()
    }
    val privatePage=privateList || openChatId?.let {opts.concealed(it)}==true
    androidx.compose.runtime.DisposableEffect(privatePage) {
        host.securePrivateChat(privatePage)
        onDispose { host.securePrivateChat(false) }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        if(privatePage) { privateList=false; openChatId=null; aiDraft=null }
    }
    val allRows = remember(chats, labels, vault,opts) {
        val array = runCatching { JSONArray(vault ?: return@remember emptyList<Chat>()) }.getOrNull()
            ?: return@remember emptyList<Chat>()
        val hidden = (0 until array.length()).mapTo(hashSetOf()) { array.optString(it) }
        chats.orEmpty().filterNot { it.id in hidden }.map { chat ->
            val photo=opts.get("photo",chat.id).ifBlank {null}
            chat.copy(name=labels[chat.id] ?: chat.name,photoUri=photo ?: chat.photoUri,customPhoto=photo!=null)
        }
    }
    val rows=remember(allRows,opts) { allRows.filterNot { opts.on("hidden",it.id) }.map {
        if(opts.on("locked",it.id)) it.copy(lastMessage="Locked conversation",unread=0) else it
    } }
    val memberNames = remember(rows) { rows.associate { it.id to it.name } }
    val unread = remember(rows) { rows.filter { !it.archived && it.hasContent }.sumOf { it.unread } }
    LaunchedEffect(prefs) {
        current = prefs.uiTab.first().takeIf { it in 0..3 } ?: 0
        restoredTab = true
    }

    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val glass = uiMode != "material"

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

    val tabs = listOf(
        TabSpec("Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
        TabSpec("Updates", Icons.Filled.Update, Icons.Outlined.Update),
        TabSpec("Communities", Icons.Filled.Groups, Icons.Outlined.Groups),
        TabSpec("Calls", Icons.Filled.Phone, Icons.Outlined.Phone)
    )
    val visibleTabs=tabs.indices.filter {idx->idx==0 || opts.on(listOf("","updatesTab","groupsTab","callsTab")[idx],default=true)}
    LaunchedEffect(visibleTabs,current) { if(current !in visibleTabs) current=0 }
    androidx.compose.runtime.DisposableEffect(opts.on("hideStatusBar")) {
        val bars=androidx.core.view.WindowCompat.getInsetsController(host.window,host.window.decorView)
        val status=androidx.core.view.WindowInsetsCompat.Type.statusBars()
        if(opts.on("hideStatusBar")) bars.hide(status) else bars.show(status)
        onDispose {bars.show(status)}
    }
    val inChat = openChatId != null
    BackHandler(enabled = privateList || settings || aiDraft != null || inChat || current != 0) {
        when {
            privateList -> privateList=false
            aiDraft != null -> aiDraft = null
            settings -> settings = false
            inChat -> openChatId = null
            else -> current = 0
        }
    }

    if(opts.on("calls",default=true))app.orubus.exwa.ui.screens.DirectCallHost(opts,rows,history)
    if(opts.on("callBanner",default=true))app.orubus.exwa.ui.screens.IncomingCallCard()
    androidx.compose.runtime.CompositionLocalProvider(app.orubus.exwa.features.LocalMotion provides opts.on("motion",default=true)) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val dark = darkMode == "dark" || (darkMode == "system" && androidx.compose.foundation.isSystemInDarkTheme())
        when {
            aiDraft != null -> OrubusScreen(prefs, aiDraft.orEmpty()) { aiDraft = null }
            privateList -> app.orubus.exwa.features.FeatureScreen("Hidden chats",{privateList=false}) {
                val hidden=allRows.filter {opts.on("hidden",it.id)}
                if(hidden.isEmpty()) Text("Tap a chat name to hide a conversation.")
                hidden.forEach { c -> app.orubus.exwa.features.FeatureRow(c.name,"Open private conversation",onClick={
                    privateList=false; settings=false; openChatId=c.id
                }) }
            }
            settings -> YouScreen(prefs, rows.filterNot {opts.concealed(it.id)}, ::navigateTo,
                { host.authenticate { privateList=true } }) { settings = false }
            inChat -> androidx.compose.runtime.key(openChatId) { ChatScreen(openChatId.orEmpty(), allRows.firstOrNull { it.id == openChatId }, memberNames, aliases, prefs, { openChatId = null }, { aiDraft = it }) }
            else -> {
                Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = if (current == 0) 0.dp else 82.dp)
                    .then(if (current == 0) Modifier else Modifier.statusBarsPadding())) {
                    when (current) {
                        0 -> ChatsScreen(opts,rows, chats == null && !unavailable, unavailable, chatListState,
                            chatFilter, { chatFilter = it }, chatQuery, { chatQuery = it },
                            { refreshTick++ }, ::navigateTo, openSettings)
                        1 -> UpdatesScreen(prefs, openSettings)
                        2 -> CommunitiesScreen(rows, ::navigateTo, openSettings)
                        3 -> CallsScreen(rows.filterNot {opts.concealed(it.id)},opts,openSettings)
                    }
                }
                if (current == 0) {
                    val bg = MaterialTheme.colorScheme.background
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                        .height(106.dp).background(Brush.verticalGradient(
                            listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.68f), bg))))
                }
                Row(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                        .widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FloatingTabBar(visibleTabs.map { tabs[it] }, visibleTabs.indexOf(current).coerceAtLeast(0), MaterialTheme.colorScheme.primary, unread, glass, dark,
                        Modifier.weight(1f),opts.on("labels",default=true)) { current = visibleTabs[it] }
                    val lens = if (glass) Modifier.glassPanel(CircleShape, dark = dark,
                        intensity = 0.88f, blur = 14.dp, edgeWidth = 9.dp, distort = 7.dp)
                        else Modifier.background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                    if(opts.on("nav",default=true)) Box(Modifier.size(60.dp).clip(CircleShape).then(lens)
                        .background(if (dark) Color(0xC71C1E28) else Color(0xCCF1F4FF))
                        .background(Brush.linearGradient(listOf(Color(0x406F9EFF), Color(0x406F44FF), Color(0x4071F8DF))))
                        .clickable(role = Role.Button) { aiDraft = "" }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.AutoAwesome, "Orubus AI", Modifier.size(28.dp),
                            tint = if (dark) Color(0xFFD5CCFF) else Color(0xFF4625A5))
                    }
                }
            }
        }
    }
}

}

/**
 * iOS WhatsApp's floating pill bar — glass, rounded, hovering over the
 * content. ICON-ONLY by design: the user knows where the tabs are, the
 * labels were noise. Badges are real: the Chats count is the live unread
 * total from the engine.
 */
@Composable
private fun FloatingTabBar(
    tabs: List<TabSpec>,
    selected: Int,
    accent: Color,
    unreadTotal: Int,
    glass: Boolean,
    darkTheme: Boolean = true,
    modifier: Modifier = Modifier,
    showLabels:Boolean=false,
    onSelect: (Int) -> Unit
) {
    Box(
        modifier
    ) {
        val shape = RoundedCornerShape(32.dp)
        val base = if (glass) {
            // liquid material: one element, real blur + refraction from the
            // glass engine, tinted to follow the theme — never a black slab
            // on paper or a white slab on ink
            Modifier.glassPanel(
                shape,
                dark = darkTheme,
                intensity = 0.72f,
                blur = 14.dp,
                edgeWidth = 10.dp,
                distort = 8.dp
            )
        } else {
            Modifier.background(
                if (darkTheme) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.surface,
                shape
            )
        }
        BoxWithConstraints(base.fillMaxWidth()
            .background(if (darkTheme) Color(0xCF151719) else Color(0xCFF7F8FC), shape)
            .padding(4.dp)) {
            // ---- the liquid blob — the selected tab's pill glides with
            // spring physics under the icons; one element, no static fills
            val itemW = maxWidth / tabs.size
            val blobX by animateDpAsState(
                targetValue = itemW * selected,
                animationSpec = if(app.orubus.exwa.features.LocalMotion.current) spring(dampingRatio = 0.72f, stiffness = 380f) else androidx.compose.animation.core.snap(),
                label = "tab-blob"
            )
            val selectionShape = RoundedCornerShape(28.dp)
            Box(
                Modifier
                    .offset(x = blobX)
                    .width(itemW).height(52.dp)
                    .clip(selectionShape)
                    .background(if (darkTheme) Color.Black.copy(alpha = 0.62f) else Color.White.copy(alpha = 0.85f))
            )
            Row(
                Modifier.fillMaxWidth().height(52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { i, tab ->
                    val isSel = selected == i
                    Box(
                        Modifier
                            .weight(1f)
                            .height(52.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .selectable(selected = isSel, role = Role.Tab, onClick = { onSelect(i) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isSel) tab.filled else tab.outlined,
                            contentDescription = tab.label,
                            tint = if (isSel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.offset(y=if(showLabels) (-6).dp else 0.dp).size(if(showLabels) 21.dp else 25.dp)
                        )
                        if(showLabels) Text(tab.label,Modifier.align(Alignment.BottomCenter).padding(bottom=3.dp),
                            fontSize=if(tab.label=="Communities")8.sp else 9.sp,maxLines=1,color=MaterialTheme.colorScheme.onSurface)
                        // badges — only when there is something real to show
                        when (tab.label) {
                            "Chats" -> if (unreadTotal > 0) Badge(
                                (if (unreadTotal > 99) "99+" else unreadTotal.toString()), accent,
                                Modifier.align(Alignment.TopEnd)
                            )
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
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
    }
}

private data class TabSpec(
    val label: String,
    val filled: ImageVector,
    val outlined: ImageVector
)
