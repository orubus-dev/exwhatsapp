package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.headerIcon

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.ui.theme.CollectionStyle
import app.orubus.exwa.ui.theme.LocalCollection
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.layout.systemBarsPadding
import app.orubus.exwa.ui.components.ExwaTopBar
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.BuildConfig
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ota.OtaManager
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.Duo
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The You page — iOS WhatsApp's profile screen, 1:1: round search button,
 * QR + edit circles, the status bubble over the avatar, the linked-device
 * line, and the grouped rounded cards. Everything below the cards is real
 * exwa control surface (privacy, accent, theme, engine, OTA).
 */
@Composable
fun YouScreen(prefs: ExwaPrefs, chats: List<app.orubus.exwa.data.Chat>, openChat: (String) -> Unit, privateChats:()->Unit, nested:(Boolean)->Unit={}, onPhoto:(String)->Unit={},openResult:(String,String)->Unit, onBack: () -> Unit) {
    var requestingHistory by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    var recoveryNote by remember { mutableStateOf<String?>(null) }
    var recoveryAttempt by remember { mutableStateOf(0) }
    fun requestHistory(recent:Boolean) {
        if(requestingHistory)return
        requestingHistory=true
        recoveryAttempt++
        val attempt=recoveryAttempt
        recoveryNote="Sending request…"
        scope.launch {
            try {
                val sent=CoreBus.request("history.request",JSONObject().put("recent",recent)).optBoolean("ok")
                if(recoveryNote=="Sending request…")recoveryNote=if(sent) "Waiting for messages from your primary phone…" else "Request failed. Check that both phones are online."
                if(sent){
                    kotlinx.coroutines.delay(30000)
                    if(attempt==recoveryAttempt && recoveryNote?.startsWith("Waiting")==true)
                        recoveryNote="No messages received yet. Your primary phone may not support this request."
                }
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){ if(recoveryNote=="Sending request…")recoveryNote="No confirmation. Check that both phones are online." }
            finally {requestingHistory=false}
        }
    }
    LaunchedEffect(Unit){
        CoreBus.events.collect { ev ->
            if(recoveryAttempt>0) {
                val data=ev.optJSONObject("data")
                when(ev.optString("event")){
                    "history.answer" -> recoveryNote=when(data?.optString("state")){
                        "business_only" -> "Full transfer requires a supported business account. Try Sync recent chats."
                        "declined" -> "Your primary phone declined the transfer."
                        "expired" -> "The transfer request expired."
                        "no_history" -> "Your primary phone returned no history."
                        "offline" -> "Your primary phone is offline."
                        "accepted","access_status","recent_answer" -> "Waiting for messages from your primary phone…"
                        else -> "Your primary phone could not share this history."
                    }
                    "history.progress" -> if(data!=null){
                        recoveryNote=if(data.optInt("progress")<0) "Transfer interrupted. EXWA will retry." else
                            "Last batch saved · "+data.optInt("messages")+" new messages"
                    }
                }
            }
        }
    }
    val phone by prefs.phone.collectAsStateWithLifecycle(initialValue = "")
    val originalAccent by prefs.accent.collectAsStateWithLifecycle(initialValue = "whatsapp")
    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

    var engineInfo by remember { mutableStateOf("starting…") }
    var otaStatus by remember { mutableStateOf("") }
    var otaBusy by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf<OtaManager.Manifest?>(null) }
    offer?.let { update ->
        AlertDialog(
            onDismissRequest = { offer = null },
            title = { Text("Update to ${update.version}?") },
            text = { androidx.compose.foundation.lazy.LazyColumn {
                item { Text(update.notes) }
                item { Text(android.text.format.Formatter.formatFileSize(ctx,update.size)) }
            } },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    offer = null
                    otaBusy = true
                    otaStatus = "Downloading and verifying…"
                    scope.launch {
                        try {
                            val prompt = OtaManager.prepare(ctx,update)
                            ctx.startActivity(prompt)
                            otaStatus = "Finish installing in Android"
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { otaStatus = "Update interrupted or unverifiable. Tap to retry" }
                        finally { otaBusy = false }
                    }
                }) { Text("Download") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { offer = null }) { Text("Later") } }
        )
    }
    var expanded by remember { mutableStateOf<String?>(null) }
    var featureOpen by remember { mutableStateOf<String?>(null) }
    var accounts by remember {mutableStateOf(false)}
    if(accounts) app.orubus.exwa.AccountDialog {accounts=false}
    var logoutAsk by remember { mutableStateOf(false) }
    var loggingOut by remember { mutableStateOf(false) }
    // the REAL account profile — name, jid and the actual WhatsApp avatar
    var profName by remember { mutableStateOf("") }
    var profJid by remember { mutableStateOf("") }
    var profPic by remember { mutableStateOf("") }
    val featureStore = remember { app.orubus.exwa.features.FeatureStore(ctx) }

    val options by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val originalWall by prefs.wallpaper.collectAsStateWithLifecycle(initialValue = "Default")
    val collection=LocalCollection.current
    val accentId=collection?.let {options?.get("accent-"+it.key).orEmpty().ifBlank{it.accent.id}} ?: originalAccent
    val wallpaper=collection?.let {options?.get("wall-"+it.key).orEmpty().ifBlank{"Default"}} ?: originalWall
    val gallerySelected=GalleryWallpaper.isPhoto(wallpaper)
    val wallpaperLabel=if(gallerySelected)"Gallery photo" else wallpaper
    var importing by remember{mutableStateOf(false)}
    fun setWall(name:String?,uri:android.net.Uri?){
        if(importing)return
        val slot=app.orubus.exwa.Accounts.slot
        importing=true
        scope.launch{
            try{
                val next=name ?: GalleryWallpaper.importPhoto(ctx,requireNotNull(uri),slot)
                val old=prefs.changeWallpaper(slot,collection?.key,next)
                if(old!=next)withContext(kotlinx.coroutines.Dispatchers.IO){
                    GalleryWallpaper.file(ctx,old,slot)?.delete()
                }
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){ctx.notice("Couldn’t apply this wallpaper. Try another image.")}
            finally{importing=false}
        }
    }
    fun changeWall(name:String)=setWall(name,null)
    val wallpaperPicker=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ){uri-> if(uri!=null)setWall(null,uri) }
    val statusAlerts by prefs.statusAlerts.collectAsStateWithLifecycle(initialValue = false)
    val summary by prefs.syncSummary.collectAsStateWithLifecycle(initialValue = "")
    var totals by remember { mutableStateOf<app.orubus.exwa.data.HistoryReader.Totals?>(null) }
    LaunchedEffect(ctx, featureOpen) {
        totals = runCatching { app.orubus.exwa.data.HistoryReader(ctx).totals() }.getOrNull()
    }
    val permission = android.Manifest.permission.READ_CONTACTS
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val askContacts = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted = it }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        granted = ctx.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(featureOpen) { nested(featureOpen != null) }
    LaunchedEffect(profPic) { if(profPic.isNotBlank()) onPhoto(profPic) }
    LaunchedEffect(profName,profPic){prefs.cacheAccessProfile(profName,profPic)}
    if (featureOpen != null) {
        androidx.activity.compose.BackHandler { featureOpen = null }
        when (featureOpen) {
            "recovery" -> RecoveryScreen { featureOpen=null }
            "blocked" -> BlockedContacts(prefs,chats){featureOpen="privacy"}
            "receipts" -> ReceiptSettings(prefs,chats){featureOpen=null}
            "ai" -> AiSettings(prefs) { featureOpen = null }
            "studio" -> app.orubus.exwa.features.Studio(options?.on("compress",default=true)==true,options?.on("soundClip",default=true)==true) {featureOpen=null}
            "tools" -> app.orubus.exwa.features.ToolSettings(prefs) { featureOpen = null }
            "privacy" -> app.orubus.exwa.features.PrivacyHubScreen(
                prefs, featureStore,
                onOpen = { featureOpen = it },
                onBack = { featureOpen = null }
            )
            "profiles" -> app.orubus.exwa.features.ProfilesScreen(prefs, featureStore) { featureOpen = null }
            "contact" -> app.orubus.exwa.features.ContactPrivacyScreen(featureStore) { featureOpen = null }
            "dashboard" -> app.orubus.exwa.features.DashboardScreen(featureStore) { featureOpen = null }
            "sessions" -> app.orubus.exwa.features.SessionsScreen { featureOpen = null }
            "permissions" -> app.orubus.exwa.features.PermissionsScreen { featureOpen = null }
            "vault" -> app.orubus.exwa.features.VaultScreen(prefs, featureStore) { featureOpen = null }
            "reminders" -> app.orubus.exwa.features.RemindersScreen(featureStore) { featureOpen = null }
            "notes" -> app.orubus.exwa.features.NotesScreen(featureStore) { featureOpen = null }
            "labels" -> app.orubus.exwa.features.LabelsScreen(featureStore) { featureOpen = null }
            "search" -> app.orubus.exwa.features.SearchScreen(chats, openChat, { featureOpen = null }, onMatch=openResult)
            "export" -> app.orubus.exwa.features.ExportScreen { featureOpen = null }
            "aiAccounts" -> AiAccountAccess(prefs,profName,profPic) { featureOpen = null }
            "automation" -> app.orubus.exwa.features.AutomationScreen(featureStore, prefs) { featureOpen = null }
            "gallery" -> app.orubus.exwa.features.MediaGalleryScreen { featureOpen = null }
            "storage" -> app.orubus.exwa.features.StorageScreen { featureOpen = null }
            "duplicates" -> app.orubus.exwa.features.DuplicatesScreen { featureOpen = null }
        }
        return
    }

    LaunchedEffect(Unit) {
        engineInfo = runCatching {
            val version = CoreBus.request("ping").getJSONObject("result").getString("version")
            "Running · core $version"
        }.getOrDefault("Connecting…")
    }

    // ---- real profile sync ------------------------------------------------
    // profile.get answers from the session (live avatar fetch against
    // WhatsApp's w:profile:0) and falls back to its store cache offline —
    // the name and picture are the account's own, never a placeholder
    LaunchedEffect(Unit) {
        suspend fun load() {
            runCatching {
                val res = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    CoreBus.request("profile.get", JSONObject())
                }
                val r = res.optJSONObject("result") ?: return@runCatching
                r.optString("name").takeIf { it.isNotBlank() }?.let { profName = it }
                r.optString("jid").takeIf { it.isNotBlank() }?.let { profJid = it }
                r.optString("picture").takeIf { it.isNotBlank() }?.let { profPic = it }
            }
        }
        load()
        CoreBus.events.collect { ev ->
            when (ev.optString("event")) {
                "socket.opened", "connection.state", "history.progress" -> load()
            }
        }
    }

        if (logoutAsk) {
                AlertDialog(
                    onDismissRequest = { logoutAsk = false },
                    title = { Text("Log out of this account?") },
                    text = {
                        Text(
                            "Switch accounts to keep your link. Logging out removes this account’s keys and you’ll need a new code. " +
                                "Relink only this account. Remove the device from your primary phone too.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    confirmButton = {
                        Text(
                            "Log out",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFF6961),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !loggingOut) {
                                    loggingOut = true
                                    scope.launch {
                                        val confirmed=runCatching {
                                            CoreBus.request("session.logout", JSONObject()).optBoolean("ok")
                                        }.getOrDefault(false)
                                        if(!confirmed) {
                                            loggingOut=false
                                            ctx.notice("Logout unconfirmed. Reopen exwa to check your link.")
                                            return@launch
                                        }
                                        prefs.setLinked(false)
                                        prefs.clearPairing()
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    },
                    dismissButton = {
                        Text(
                            "Cancel",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { logoutAsk = false }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    textContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
        }

    val list=androidx.compose.foundation.lazy.rememberLazyListState()
    val number=phone.trimStart('+').ifBlank { app.orubus.exwa.data.HistoryReader.number(profJid)?.trimStart('+').orEmpty() }
    val title=profName.ifBlank { if(number.isBlank()) "You" else "+$number" }
    var showingProfile by remember {mutableStateOf(false)}
    if(showingProfile)FullPage({showingProfile=false}) {
        val palette=LocalPal.current
        Column(Modifier.fillMaxSize().displayCutoutPadding().systemBarsPadding().verticalScroll(rememberScrollState()),
            horizontalAlignment=Alignment.CenterHorizontally) {
            ExwaTopBar("Profile",onBack={showingProfile=false})
            Box(Modifier.padding(vertical=16.dp)){ Avatar(title,180.dp,imageUrl=profPic) }
            InfoCard {
                Column(Modifier.fillMaxWidth().padding(18.dp)){
                    Text("Name",color=palette.textDim,fontSize=14.sp)
                    Text(profName.ifBlank{"Unavailable"},fontSize=18.sp)
                    Spacer(Modifier.height(18.dp))
                    Text("Phone",color=palette.textDim,fontSize=14.sp)
                    Text(if(number.isBlank())"Unavailable" else "+$number",fontSize=18.sp)
                }
                Divider()
                ProfileAbout()
            }
            internationalNumber("+"+number)?.let {digits->
                val link="https://wa.me/"+digits
                var showCode by remember(link){mutableStateOf(false)}
                androidx.compose.material3.TextButton(onClick={showCode=!showCode}){
                    Text(if(showCode)"Hide contact code" else "Show my contact QR code")
                }
                if(showCode) {
                    val code by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null,link) {
                        value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){contactCode(link)}
                    }
                    code?.let{Image(it.asImageBitmap(),"QR code for your public chat link",
                        Modifier.size(200.dp))}
                    Text("Anyone with this link can see your phone number and start a chat.",
                        Modifier.padding(horizontal=22.dp),color=palette.textDim,fontSize=14.sp)
                    androidx.compose.material3.TextButton(onClick={shareText(ctx,link)}){Text("Share contact link")}
                }
            }
            Text("Your WhatsApp privacy settings control who can see your About.",Modifier.padding(22.dp),color=palette.textDim,fontSize=15.sp)
        }
    }
    var searchSettings by remember {mutableStateOf(false)}
    if(searchSettings)FullPage({searchSettings=false}) {
        var term by remember {mutableStateOf("")}
        val links=listOf("Profile" to "profile","Switch account" to "account","Search chat history" to "search",
            "Appearance and theme" to "appearance","Chat wallpaper" to "wallpaper","Storage and data" to "storage",
            "Diagnostics and refresh" to "recovery","Chat receipts" to "receipts","Privacy" to "privacy","Linked devices" to "sessions","Customize exwa" to "tools",
            "Orubus AI" to "ai","Permissions" to "permissions","Media gallery" to "gallery",
            "Notes" to "notes","Reminders" to "reminders")
        Column(Modifier.fillMaxSize().displayCutoutPadding().systemBarsPadding().imePadding().padding(horizontal=16.dp)) {
            ExwaTopBar("Settings",onBack={searchSettings=false})
            OutlinedTextField(term,{term=it.take(80)},singleLine=true,
                placeholder={Text("Search settings")},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp))
            val found=links.filter{it.first.contains(term.trim(),true)}
            val showPreload=PRELOAD_TITLE.contains(term.trim(),true) || MOBILE_PRELOAD_TITLE.contains(term.trim(),true)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if(found.isEmpty() && !showPreload)Text("No matching settings",Modifier.padding(16.dp))
                if(showPreload)StatusPreloadToggle(prefs)
                found.forEach { (label,key)->
                    Text(label,Modifier.fillMaxWidth().clickable {
                        searchSettings=false
                        when(key) {
                            "account"->accounts=true
                            "profile"->showingProfile=true
                            "appearance","wallpaper"->{expanded=key}
                            else->featureOpen=key
                        }
                    }.padding(horizontal=8.dp,vertical=15.dp),fontSize=17.sp)
                }
            }
        }
    }
    if(expanded!=null) SettingsWindow({expanded=null}){
        Column(Modifier.fillMaxSize().displayCutoutPadding().systemBarsPadding()){
            app.orubus.exwa.ui.components.ExwaTopBar(if(expanded=="appearance")"Appearance" else "Chat wallpaper",onBack={expanded=null})
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal=14.dp),contentPadding=androidx.compose.foundation.layout.PaddingValues(bottom=32.dp)){
        if (expanded == "appearance") {
            item {
                val interfaceId=options?.get("interface").orEmpty().ifBlank{"exwa"}
                TypePicker("App font",options?.get("typeName").orEmpty(),"System"){scope.launch{prefs.saveOption("typeName",it)}}
                TypePicker("Message font",options?.get("messageType").orEmpty(),"Use app font"){scope.launch{prefs.saveOption("messageType",it)}}
                CollectionGallery(interfaceId){key->scope.launch{prefs.saveOption("interface",key)}}
                Text("Interface",Modifier.padding(start=16.dp,top=12.dp,bottom=8.dp),color=LocalPal.current.textDim,fontSize=14.sp)
                InfoCard{
                    listOf("exwa" to "ExWhatsApp UI","ios" to "iOS WhatsApp UI").forEach{(key,label)->
                        val active=interfaceId==key
                        Row(Modifier.fillMaxWidth().clickable{scope.launch{prefs.saveOption("interface",key)}}.padding(16.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(label,fontSize=16.sp,fontWeight=FontWeight.Medium)
                                Text(if(key=="ios")"Swipe the left dock to see You · Orubus on the right" else "Default · Fixed tabs, Inbox and settings gear",fontSize=13.sp,color=LocalPal.current.textDim)
                            }
                            if(active)Icon(Icons.Filled.Check,"Selected",tint=MaterialTheme.colorScheme.primary)
                        }
                        if(key=="exwa")Divider()
                    }
                }
                Spacer(Modifier.height(12.dp))
                InfoCard{
                    ToggleRow("Save incoming stickers","Automatically add stickers to your library",options?.on("autoStickers",default=true)?:true){
                        scope.launch{prefs.option("autoStickers",it)}
                    }
                }
            }
            item {
                Spacer(Modifier.height(14.dp))
                InfoCard {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "Accent",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(Modifier.height(10.dp))
                        Accent.entries.chunked(5).forEach { row ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                row.forEach { a -> AccentSwatch(
                                    accent = a,
                                    selected = a.id == accentId,
                                    onClick = { scope.launch { if(collection==null)prefs.setAccent(a.id) else prefs.saveOption("accent-"+collection.key,a.id) } }
                                ) }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        Text(
                            Accent.byId(accentId).label + if (Accent.byId(accentId).isMono) " — pure black & white, alternating" else "",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Theme",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("dark", "amoled", "light", "system").forEach { mode ->
                                val sel = darkMode == mode
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (sel) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant
                                        )
                                        .clickable { scope.launch { prefs.setDarkMode(mode) } }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        if(mode=="amoled")"AMOLED" else mode,
                                        fontSize = 13.sp,
                                        color = if (sel) MaterialTheme.colorScheme.onPrimary
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("glass" to "Liquid Glass", "material" to "Material UI").forEach { (id, label) ->
                                val sel = uiMode == id
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (sel) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant
                                        )
                                        .clickable { scope.launch { prefs.setUiMode(id) } }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        label,
                                        fontSize = 13.sp,
                                        color = if (sel) MaterialTheme.colorScheme.onPrimary
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

                item{
                    if(expanded=="appearance"){
                        Spacer(Modifier.height(16.dp))
                        InfoCard{
                            val shape=options?.get("shape").orEmpty().ifBlank{if(options?.on("round")==true)"Round" else "Classic"}
                            val scale=options?.get("bubbleScale").orEmpty().ifBlank{"Standard"}
                            val composerKey=options?.composerKey() ?: "rightControls"
                            val right=options?.rightComposer()==true
                            val corner=when(shape){"Square"->5;"Round"->23;else->14}
                            val size=when(scale){"Small"->14;"Large"->19;else->16}
                            Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement=Arrangement.End){
                                Text("How does this look?",Modifier.background(LocalPal.current.bubbleOut,RoundedCornerShape(corner.dp))
                                    .padding(14.dp),fontSize=size.sp,color=LocalPal.current.text)
                            }
                            CardRow(Icons.Filled.ChatBubble,"Bubble shape",shape){
                                scope.launch{prefs.option("shape",when(shape){"Classic"->"Round";"Round"->"Square";else->"Classic"})}
                            }
                            CardRow(Icons.Filled.FormatSize,"Message size",scale){
                                scope.launch{prefs.option("bubbleScale",when(scale){"Small"->"Standard";"Standard"->"Large";else->"Small"})}
                            }
                            CardRow(Icons.Filled.Tune,"Composer controls",if(right)"All on right" else if(composerKey=="iosRightControls" || collection!=null)"Plus on left" else "Split"){
                                scope.launch{prefs.option(composerKey,!right)}
                            }
                            app.orubus.exwa.features.OptionRow(prefs,"hideStatusBar","Immersive view","Swipe from an edge to reveal system controls.",true)
                            CardRow(Icons.Filled.Wallpaper,"Chat wallpaper",wallpaperLabel){expanded="wallpaper"}
                        }
                    }else InfoCard{
                if (expanded == "wallpaper") {
                    CardRow(Icons.Filled.PhotoLibrary,"Select from gallery",
                        when{importing->"Applying…";gallerySelected->"Selected";else->"Choose a photo"}) {
                        if(!importing)runCatching {
                            wallpaperPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }.onFailure{ctx.notice("No photo picker available.")}
                    }
                    CollectionGallery(wallpaper,true,::changeWall)
                    val savedTone=options?.get("wallTone")?.toIntOrNull()?.coerceIn(0,85) ?: 0
                    var tone by remember(savedTone){mutableStateOf(savedTone.toFloat())}
                    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
                        val preview=CollectionStyle.backdrop(collection,wallpaper,"","")
                        Box(Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(16.dp))){
                            ChatBackdrop(wallpaper,preview,tone.toInt())
                            Text("Wallpaper preview",Modifier.align(Alignment.BottomStart).padding(10.dp)
                                .background(LocalPal.current.bubbleIn,RoundedCornerShape(14.dp)).padding(10.dp),fontSize=14.sp)
                        }
                        Text("Fade wallpapers  ·  "+tone.toInt()+"%",Modifier.padding(top=10.dp),fontSize=14.sp)
                        androidx.compose.material3.Slider(value=tone,onValueChange={tone=it},valueRange=0f..85f,
                            onValueChangeFinished={scope.launch{prefs.saveOption("wallTone",tone.toInt().toString())}})
                    }
                    for (name in listOf("Default", "Lagoon", "Dusk", "Graphite")) {
                        CardRow(Icons.Filled.Palette, if(name=="Default")collection?.let{"Default · "+it.title} ?: "Theme default" else name, if (name == wallpaper) "Selected" else null) {
                            changeWall(name)
                        }
                    }
                }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().systemBarsPadding()){
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
            androidx.compose.material3.IconButton(onClick={searchSettings=true},modifier=Modifier.headerIcon()) {Icon(Icons.Filled.Search,"Search settings")}
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.IconButton(onClick={accounts=true},modifier=Modifier.headerIcon()) {Icon(Icons.Filled.SwitchAccount,"Switch account")}
        }
        LazyColumn(
        Modifier.fillMaxWidth().weight(1f),
        state=list,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            val palette=LocalPal.current
            Box(Modifier.fillMaxWidth()){
            Box(Modifier.fillMaxWidth().height(91.dp).background(if(palette.dark)androidx.compose.ui.graphics.Color(0xFF101010) else androidx.compose.ui.graphics.Color(0xFFF5F0E8))){ChatPattern()}
            Column(Modifier.fillMaxWidth().padding(bottom=16.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Spacer(Modifier.height(32.dp))
                Box(Modifier.clip(CircleShape).background(palette.bg).padding(3.dp).clip(CircleShape).clickable(onClickLabel="View profile") {showingProfile=true}) {Avatar(title,98.dp,imageUrl=profPic)}
                Spacer(Modifier.height(10.dp))
                Text(title,Modifier.padding(horizontal=20.dp).clickable{showingProfile=true},fontSize=25.sp,
                    lineHeight=30.sp,fontWeight=FontWeight.Bold,color=palette.text,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                Text("Account "+app.orubus.exwa.Accounts.slot+(if(number.isNotBlank())" · +$number" else ""),Modifier.clickable{accounts=true}.padding(4.dp),
                    fontSize=13.sp,color=palette.textDim)
            }
            }
            Text("Settings",Modifier.fillMaxWidth().padding(start=32.dp,bottom=6.dp),color=palette.textDim,fontSize=14.sp)

        }
        item {
            InfoCard {
                CardRow(Icons.Filled.SwitchAccount,"Switch account"){accounts=true}
                Divider()
                CardRow(Icons.Filled.Tune,"Customize EXWA") {featureOpen="tools"}
            }
            Spacer(Modifier.height(14.dp))
        }
        // ---- card: settings -------------------------------------------------
        item {
            InfoCard {
                CardRow(Icons.Filled.HealthAndSafety,"Diagnostics and refresh"){featureOpen="recovery"}
                Divider()
                CardRow(Icons.Filled.Key, "Linked devices") { featureOpen = "sessions" }
                Divider()
                CardRow(Icons.Filled.Lock, "Privacy") {
                    featureOpen = "privacy"
                }
                Divider()
                CardRow(androidx.compose.material.icons.Icons.Filled.DoneAll,"Chat receipts") {featureOpen="receipts"}
                Divider()
                CardRow(Icons.Filled.Lock,"Hidden chats",onClick=privateChats)
                Divider()
                CardRow(Icons.Filled.ChatBubble, "Search chat history") { featureOpen = "search" }
                Divider()
                LocalImportButton(prefs)
                Divider()
                CardRow(Icons.Filled.ChatBubble,"Sync recent chats",subtitle=recoveryNote ?: "Request the latest messages from your primary phone") { requestHistory(true) }
                Divider()
                CardRow(Icons.Filled.ChatBubble,"Recover missing messages",subtitle="Request full history where supported") { requestHistory(false) }
                Divider()
                CardRow(Icons.Filled.Palette, "Appearance", expandable = expanded == "appearance") {
                    expanded = if (expanded == "appearance") null else "appearance"
                }
                Divider()
                ToggleRow("Status alerts", "Notify me about new status updates", statusAlerts) { value ->
                    scope.launch { prefs.setStatusAlerts(value) }
                }
                Divider()
                StatusPreloadToggle(prefs)
                Divider()
                CardRow(Icons.Filled.Notifications, "Notifications", subtitle = "Messages, calls and status updates") {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }
                Divider()
                CardRow(Icons.Filled.Storage, "Storage and data") { featureOpen = "storage" }
                Divider()
                CardRow(Icons.Filled.Memory, "ex engine", subtitle = engineInfo) { featureOpen = "dashboard" }
                Divider()
                CardRow(Icons.Filled.Archive, "Updates", subtitle = if (otaStatus.isBlank()) "v" + BuildConfig.VERSION_NAME else otaStatus) {
                    if (!OtaManager.supported(ctx.packageName)) {
                        otaStatus = "Lab requires a matching Lab update"
                    } else if (!otaBusy) {
                        otaBusy = true
                        otaStatus = "Checking for updates…"
                        scope.launch {
                            try {
                                offer = OtaManager.check(ctx)
                                otaStatus = offer?.let { "Version ${it.version} available" } ?: "Up to date"
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { otaStatus = "Couldn’t check for updates. Tap to retry" }
                            finally { otaBusy = false }
                        }
                    }
                }
                Divider()
                CardRow(Icons.Filled.Logout, "Log out", subtitle = "unlink this device", danger = true) {
                    logoutAsk = true
                }
            }
        }

        item { Spacer(Modifier.height(14.dp)) }
        item {
            InfoCard {
                if(options?.on("studio",default=true)==true) {
                    CardRow(Icons.Filled.PhotoLibrary,"Media studio","Photos, video, collages and documents") {featureOpen="studio"}
                    Divider()
                }
                CardRow(Icons.Filled.AutoAwesome, "Orubus AI", "Voice, images and conversations") { featureOpen = "ai" }
                Divider()
                CardRow(Icons.Filled.Wallpaper, "Chat wallpaper", wallpaperLabel, expanded == "wallpaper") {
                    expanded = if (expanded == "wallpaper") null else "wallpaper"
                }

            }
        }

        // ---- 0.2.0 feature matrix hub ---------------------------------------
        item {
            val p = LocalPal.current
            val hub = listOf(
                Triple("vault", "Hidden Chat Vault", "PIN protection"),
                Triple("privacy", "Privacy Hub", "lock · previews · DND · profiles"),
                Triple("aiAccounts", "AI account access", "reply permissions · history"),
                Triple("automation", "Automations", "schedules · workflows · focus · logs"),
                Triple("reminders", "Reminders", "never miss the follow-up"),
                Triple("notes", "Notes & Labels", "private notes, contact labels"),
                Triple("gallery", "Media & Storage", "gallery · analyser · duplicates"),
                Triple("export", "Export chat", "save or share a conversation"),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(p.surface)
                    .background(p.surfaceHi)
                    .padding(vertical = 6.dp)
            ) {
                hub.forEach { (id, title, subtitle) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { featureOpen = id }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                            Text(subtitle, fontSize = 11.5.sp, color = p.textDim)
                        }
                        Text("›", fontSize = 18.sp, color = p.textDim)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        item {
            InfoCard {
                val t = totals
                val details = if (t == null) "History counts unavailable" else
                    "${t.chats} chats · ${t.messages} displayable messages\n${t.archived} archived · ${t.empty} without history"
                Text(details + if (summary.startsWith("Partial")) "\nPartial transfer" else "",
                    modifier = Modifier.padding(18.dp), color = LocalPal.current.textDim, fontSize = 14.sp)
                Divider()
                CardRow(Icons.Filled.ChatBubble, if (granted) "Contact names enabled" else "Use saved contact names",
                    "Match shared phone numbers on this device") {
                    if (granted) ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + ctx.packageName)))
                    else askContacts.launch(permission)
                }
            }
        }
        // ---- logout confirmation ---------------------------------------------
        // ---- expanded: appearance (real) --------------------------------------
        item {
            Spacer(Modifier.height(26.dp))
            Text(
                "made by Orubus, not Meta · ${BuildConfig.VERSION_NAME}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(100.dp))
        }
    }
    }
}

@Composable
private fun RoundCircle(content: @Composable () -> Unit) {
    val p = LocalPal.current
    Box(
        Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(p.pill)
            .clickable(onClick = {}),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** iOS grouped card — rounded container holding rows, themed. */
@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    val p = LocalPal.current
    Column(
        Modifier
            .padding(horizontal = 18.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(17.dp))
            .background(p.surfaceHi)
            .padding(vertical = 4.dp)
    ) { content() }
}

@Composable
private fun Divider() {
    val p = LocalPal.current
    Box(
        Modifier
            .padding(start = 56.dp)
            .fillMaxWidth()
            .height(0.6.dp)
            .background(p.divider)
    )
}

@Composable
private fun CardRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    expandable: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val p = LocalPal.current
    val rowTint = if (danger) MaterialTheme.colorScheme.error else p.text.copy(alpha = 0.9f)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = rowTint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 16.sp, lineHeight=21.sp,color = rowTint)
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = if (danger) MaterialTheme.colorScheme.error else p.textDim
                )
            }
        }
        if (!expandable) {
            Icon(
                Icons.Filled.ChevronRight, null,
                tint = p.text.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        } else {
            Icon(
                if (expandable) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                null,
                tint = p.text.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private const val PRELOAD_TITLE="Preload status media"

private const val MOBILE_PRELOAD_TITLE="Use mobile data for status"

@Composable
private fun StatusPreloadToggle(prefs:ExwaPrefs) {
    val policy by prefs.statusPreload.collectAsStateWithLifecycle(initialValue = null)
    val scope=rememberCoroutineScope()
    ToggleRow(PRELOAD_TITLE, "Cache photos and videos up to 16 MB on unmetered Wi-Fi. Upcoming posts get priority. Preloading doesn’t mark them viewed.", policy!=null) { value ->
        scope.launch { prefs.setStatusPreload(value) }
    }
    policy?.let { current ->
        Spacer(Modifier.height(8.dp))
        ToggleRow(MOBILE_PRELOAD_TITLE, "Also download in the background over mobile data, up to 8 MB every five minutes. Pauses while roaming or using Data Saver.", current.mobile) { value ->
            scope.launch { prefs.setMobileStatusPreload(current,value) }
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    app.orubus.exwa.features.GlassRow(title,subtitle,checked,onChange)
}

/**
 * One accent choice. MONO renders as a half-ink / half-paper circle — the
 * pure black & white mode; colored accents render themselves. A ring marks
 * the active pick.
 */
@Composable
private fun AccentSwatch(accent: Accent, selected: Boolean, onClick: () -> Unit) {
    val ring = MaterialTheme.colorScheme.onBackground
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .drawBehind {
                if (accent.isMono) {
                    drawCircle(Duo.Paper)
                    drawArc(
                        color = Duo.Ink,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = true
                    )
                } else {
                    drawCircle(accent.primary)
                }
                if (selected) {
                    drawCircle(
                        color = ring,
                        radius = size.minDimension / 2f - 2.dp.toPx(),
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }
            }
            .clickable(onClick = onClick)
    )
}

/** Encodes only a public contact URL. Pairing credentials never enter this function. */
internal fun contactCode(link:String):android.graphics.Bitmap {
    require(link.matches(Regex("https://wa[.]me/[1-9][0-9]{6,14}")))
    val matrix=com.google.zxing.qrcode.QRCodeWriter().encode(link,com.google.zxing.BarcodeFormat.QR_CODE,640,640)
    val pixels=IntArray(matrix.width*matrix.height){idx->
        if(matrix[idx%matrix.width,idx/matrix.width])android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return android.graphics.Bitmap.createBitmap(pixels,matrix.width,matrix.height,android.graphics.Bitmap.Config.ARGB_8888)
}

@Composable
private fun TypePicker(label:String,value:String,default:String,select:(String)->Unit){
    var choosing by remember{mutableStateOf(false)}
    InfoCard{
        CardRow(Icons.Filled.FormatSize,label,subtitle=value.ifBlank{default}){choosing=true}
    }
    if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text(label)},
        confirmButton={androidx.compose.material3.TextButton(onClick={choosing=false}){Text("Done")}},
        text={LazyColumn(Modifier.heightIn(max=410.dp)){
            val keys=app.orubus.exwa.ui.theme.families.keys.toList()
            for(name in listOf("")+if(default=="System")keys.drop(1) else keys){
                item(key="font"+name) {
                    Row(Modifier.fillMaxWidth().clickable{select(name)}.padding(vertical=13.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(name.ifEmpty{default},Modifier.weight(1f),fontSize=18.sp,
                            fontFamily=if(name.isEmpty() && default!="System")null else app.orubus.exwa.ui.theme.family(name))
                        if(name==value)Icon(Icons.Filled.Check,"Selected",tint=MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }})
}
