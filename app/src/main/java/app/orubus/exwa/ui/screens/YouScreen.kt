package app.orubus.exwa.ui.screens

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
fun YouScreen(prefs: ExwaPrefs, chats: List<app.orubus.exwa.data.Chat>, openChat: (String) -> Unit, privateChats:()->Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    val phone by prefs.phone.collectAsStateWithLifecycle(initialValue = "")
    val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "whatsapp")
    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

    var engineInfo by remember { mutableStateOf("starting…") }
    var otaStatus by remember { mutableStateOf("") }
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
    val wallpaper by prefs.wallpaper.collectAsStateWithLifecycle(initialValue = "Default")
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
    if (featureOpen != null) {
        androidx.activity.compose.BackHandler { featureOpen = null }
        when (featureOpen) {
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
            "search" -> app.orubus.exwa.features.SearchScreen(chats, openChat) { featureOpen = null }
            "export" -> app.orubus.exwa.features.ExportScreen { featureOpen = null }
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

    LazyColumn(
        Modifier.fillMaxSize().systemBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item { ExwaTopBar("Settings", onBack = onBack) }
        item {
            InfoCard {
                CardRow(Icons.Filled.Palette,"Switch account","Account "+app.orubus.exwa.Accounts.slot+" · Add or switch without logging out"){accounts=true}
                CardRow(Icons.Filled.Palette,"Customize exwa","Chat tools, calls, media and motion") { featureOpen="tools" }
                Divider()
                if(options?.on("studio",default=true)==true) {
                    CardRow(Icons.Filled.Palette,"Media studio","Photos, video, collages and documents") {featureOpen="studio"}
                    Divider()
                }
                CardRow(Icons.Filled.AutoAwesome, "Orubus AI", "Guest chat, privacy and guidelines") { featureOpen = "ai" }
                Divider()
                CardRow(Icons.Filled.Palette, "Chat wallpaper", wallpaper, expanded == "wallpaper") {
                    expanded = if (expanded == "wallpaper") null else "wallpaper"
                }
                if (expanded == "wallpaper") {
                    for (name in listOf("Default", "Lagoon", "Dusk", "Graphite")) {
                        CardRow(Icons.Filled.Palette, name, if (name == wallpaper) "Selected" else null) {
                            scope.launch { prefs.setWallpaper(name) }
                        }
                    }
                }
            }
        }

        // ---- 0.2.0 feature matrix hub ---------------------------------------
        item {
            val p = LocalPal.current
            val hub = listOf(
                Triple("vault", "Hidden Chat Vault", "PIN protection"),
                Triple("privacy", "Privacy Hub", "lock · previews · DND · profiles"),
                Triple("automation", "Automation", "workflows · focus · logs"),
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
                    .glassPanel(
                        RoundedCornerShape(22.dp),
                        dark = p.dark,
                        intensity = 0.68f,
                        blur = 14.dp,
                        edgeWidth = 9.dp,
                        distort = 7.dp
                    )
                    .background(p.surfaceHi.copy(alpha = 0.85f))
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

        // ---- avatar + name + linked device ---------------------------------
        item {
            Spacer(Modifier.height(14.dp))
            val p = LocalPal.current
            val ring = MaterialTheme.colorScheme.onSurfaceVariant
            Box(
                Modifier
                    .size(122.dp)
                    .drawBehind {
                        drawCircle(
                            color = ring.copy(alpha = 0.5f),
                            radius = size.minDimension / 2f,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Avatar(
                    if (profName.isNotBlank()) profName
                    else phone.trimStart('+').takeLast(2).ifBlank { "exwa" },
                    size = 112.dp,
                    imageUrl = profPic
                )
            }
            Spacer(Modifier.height(14.dp))
            // the number is stored WITH its leading + — formatting adds
            // nothing (the "++234…" double-plus bug is fixed for good)
            val shownNumber = phone.trimStart('+').ifBlank {
                profJid.substringBefore('@').ifBlank { "" }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        profName.isNotBlank() -> profName
                        shownNumber.isNotBlank() -> "+$shownNumber"
                        else -> "exwa"
                    },
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Filled.ExpandMore, "details",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            if (profName.isNotBlank() && shownNumber.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "+$shownNumber",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "This is a linked device. ",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Learn more",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(20.dp))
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
        // ---- card: settings -------------------------------------------------
        item {
            InfoCard {
                CardRow(Icons.Filled.Key, "Linked devices") { featureOpen = "sessions" }
                Divider()
                CardRow(Icons.Filled.Lock, "Privacy", "every privacy control in one page") {
                    featureOpen = "privacy"
                }
                Divider()
                CardRow(Icons.Filled.Lock,"Hidden chats","Unlock with your screen lock",onClick=privateChats)
                Divider()
                CardRow(Icons.Filled.ChatBubble, "Search chat history") { featureOpen = "search" }
                Divider()
                CardRow(Icons.Filled.Palette, "Appearance", expandable = expanded == "appearance") {
                    expanded = if (expanded == "appearance") null else "appearance"
                }
                Divider()
                ToggleRow("Status alerts", "Notify me about new status updates", statusAlerts) { value ->
                    scope.launch { prefs.setStatusAlerts(value) }
                }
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
                    otaStatus = "checking…"
                    scope.launch {
                        val m = OtaManager.check()
                        otaStatus = if (m == null) "already on the latest build"
                        else "update available: v${m.version} · downloading…"
                        if (m != null) runCatching { OtaManager.installLatest(ctx, m) }
                    }
                }
                Divider()
                CardRow(Icons.Filled.Logout, "Log out", subtitle = "unlink this device", danger = true) {
                    logoutAsk = true
                }
            }
        }

        // ---- logout confirmation ---------------------------------------------
        if (logoutAsk) {
            item {
                androidx.compose.material3.AlertDialog(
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
        }

        // ---- expanded: appearance (real) --------------------------------------
        if (expanded == "appearance") {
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
                                    onClick = { scope.launch { prefs.setAccent(a.id) } }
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("dark", "light", "system").forEach { mode ->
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
                                        mode,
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
            .clip(RoundedCornerShape(26.dp))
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
    val rowTint = if (danger) Color(0xFFFF6961) else p.text.copy(alpha = 0.9f)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = rowTint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = rowTint)
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = if (danger) Color(0xFFFF6961).copy(alpha = 0.7f) else p.text.copy(alpha = 0.5f)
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
