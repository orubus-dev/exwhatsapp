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
import app.orubus.exwa.data.ExwaCore
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ota.OtaManager
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.Duo
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The You page — iOS WhatsApp's profile screen, 1:1: round search button,
 * QR + edit circles, the status bubble over the avatar, the linked-device
 * line, and the grouped rounded cards. Everything below the cards is real
 * exwa control surface (privacy, accent, theme, engine, OTA).
 */
@Composable
fun YouScreen(prefs: ExwaPrefs) {
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    val phone by prefs.phone.collectAsStateWithLifecycle(initialValue = "")
    val antiDelete by prefs.antiDelete.collectAsStateWithLifecycle(initialValue = true)
    val viewOnce by prefs.viewOnce.collectAsStateWithLifecycle(initialValue = true)
    val hideReceipts by prefs.hideReceipts.collectAsStateWithLifecycle(initialValue = true)
    val ghostLastSeen by prefs.ghostLastSeen.collectAsStateWithLifecycle(initialValue = true)
    val statusBypass by prefs.statusBypass.collectAsStateWithLifecycle(initialValue = true)
    val stickerSound by prefs.stickerSound.collectAsStateWithLifecycle(initialValue = true)
    val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "whatsapp")
    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

    var engineInfo by remember { mutableStateOf("starting…") }
    var otaStatus by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    var featureOpen by remember { mutableStateOf<String?>(null) }
    val featureStore = remember { app.orubus.exwa.features.FeatureStore(ctx) }

    if (featureOpen != null) {
        when (featureOpen) {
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
            "export" -> app.orubus.exwa.features.ExportScreen { featureOpen = null }
            "automation" -> app.orubus.exwa.features.AutomationScreen(featureStore, prefs) { featureOpen = null }
            "gallery" -> app.orubus.exwa.features.MediaGalleryScreen { featureOpen = null }
            "storage" -> app.orubus.exwa.features.StorageScreen { featureOpen = null }
            "duplicates" -> app.orubus.exwa.features.DuplicatesScreen { featureOpen = null }
        }
        return
    }

    LaunchedEffect(Unit) {
        engineInfo = if (CoreBus.connected) "running · core ${ExwaCore.version}"
        else "connecting… (engine keeps retrying)"
        // push current privacy flags to the core on open
        runCatching {
            CoreBus.request(
                "privacy.set",
                JSONObject()
                    .put("antiDelete", antiDelete)
                    .put("viewOnce", viewOnce)
                    .put("hideReadReceipts", hideReceipts)
                    .put("ghostLastSeen", ghostLastSeen)
                    .put("statusBypass", statusBypass)
                    .put("stickerSound", stickerSound)
            )
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ---- top circles: search left, QR + edit right ---------------------
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundCircle { Icon(Icons.Filled.Search, "search", tint = Color.White, modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.weight(1f))
                RoundCircle { Icon(Icons.Filled.QrCode2, "QR", tint = Color.White, modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.width(10.dp))
                RoundCircle { Icon(Icons.Filled.Edit, "edit", tint = Color.White, modifier = Modifier.size(18.dp)) }
            }
        }

        // ---- 0.2.0 feature matrix hub ---------------------------------------
        item {
            val hub = listOf(
                Triple("vault", "Hidden Chat Vault", "PIN / pattern / biometric"),
                Triple("privacy", "Privacy Hub", "lock · previews · DND · profiles"),
                Triple("automation", "Automation", "workflows · focus · logs"),
                Triple("reminders", "Reminders", "never miss the follow-up"),
                Triple("notes", "Notes & Labels", "private notes, contact labels"),
                Triple("gallery", "Media & Storage", "gallery · analyser · duplicates"),
                Triple("export", "Search & Export", "find anything, take it with you"),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White.copy(alpha = 0.05f))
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
                            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(subtitle, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.6f))
                        }
                        Text("›", fontSize = 18.sp, color = Color.White.copy(alpha = 0.5f))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // ---- status bubble ---------------------------------------------------
        item {
            Box(
                Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF2A2E33))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    if (phone.isBlank()) "Set your status" else "Away — leave a message",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White
                )
            }
        }

        // ---- avatar + name + linked device ---------------------------------
        item {
            Spacer(Modifier.height(14.dp))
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
                Avatar(if (phone.isBlank()) "exwa" else phone.takeLast(2), size = 112.dp)
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (phone.isBlank()) "exwa" else "+$phone",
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

        // ---- card: starred / archived --------------------------------------
        item {
            InfoCard {
                CardRow(Icons.Filled.Star, "Starred") { }
                Divider()
                CardRow(Icons.Filled.Archive, "Archived") { }
            }
            Spacer(Modifier.height(22.dp))
        }

        // ---- card: chat history --------------------------------------------
        item {
            InfoCard {
                CardRow(Icons.Filled.History, "Chat history") { }
            }
            Spacer(Modifier.height(22.dp))
        }

        // ---- card: settings -------------------------------------------------
        item {
            InfoCard {
                CardRow(Icons.Filled.Key, "Account") { }
                Divider()
                CardRow(Icons.Filled.Lock, "Privacy", expandable = expanded == "privacy") {
                    expanded = if (expanded == "privacy") null else "privacy"
                }
                Divider()
                CardRow(Icons.Filled.ChatBubble, "Chats") { }
                Divider()
                CardRow(Icons.Filled.Palette, "Appearance", expandable = expanded == "appearance") {
                    expanded = if (expanded == "appearance") null else "appearance"
                }
                Divider()
                CardRow(Icons.Filled.Notifications, "Notifications") { }
                Divider()
                CardRow(Icons.Filled.Storage, "Storage and data") { }
                Divider()
                CardRow(Icons.Filled.Memory, "ex engine", subtitle = engineInfo) { }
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
            }
        }

        // ---- expanded: privacy toggles (real) --------------------------------
        if (expanded == "privacy") {
            item {
                Spacer(Modifier.height(14.dp))
                InfoCard {
                    ToggleRow("Anti-delete", "Messages people delete stay visible", antiDelete) {
                        scope.launch { prefs.setPrivacy(antiDelete = it) }
                    }
                    Divider()
                    ToggleRow("View once keeper", "View-once media stays openable", viewOnce) {
                        scope.launch { prefs.setPrivacy(viewOnce = it) }
                    }
                    Divider()
                    ToggleRow("No blue ticks", "Read without sending read receipts", hideReceipts) {
                        scope.launch { prefs.setPrivacy(hideReceipts = it) }
                    }
                    Divider()
                    ToggleRow("Ghost last seen", "Your last seen never updates", ghostLastSeen) {
                        scope.launch { prefs.setPrivacy(ghostLastSeen = it) }
                    }
                    Divider()
                    ToggleRow("Status bypass", "Post beyond WhatsApp quality + length caps", statusBypass) {
                        scope.launch { prefs.setPrivacy(statusBypass = it) }
                    }
                    Divider()
                    ToggleRow("Stickers with sound", "Sticker creation keeps the audio", stickerSound) {
                        scope.launch { prefs.setPrivacy(stickerSound = it) }
                    }
                }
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
    Box(
        Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Color(0xFF2A2E33))
            .clickable(onClick = {}),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** iOS grouped card — dark rounded container holding rows. */
@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 18.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xFF1C1F24))
            .padding(vertical = 4.dp)
    ) { content() }
}

@Composable
private fun Divider() {
    Box(
        Modifier
            .padding(start = 56.dp)
            .fillMaxWidth()
            .height(0.6.dp)
            .background(Color.White.copy(alpha = 0.08f))
    )
}

@Composable
private fun CardRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    expandable: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = Color.White)
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.5f)
                )
            }
        }
        if (!expandable) {
            Icon(
                Icons.Filled.ChevronRight, null,
                tint = Color.White.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        } else {
            Icon(
                if (expandable) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                null,
                tint = Color.White.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Color.White)
            Text(subtitle, fontSize = 11.sp, color = Color.White.copy(alpha = 0.55f))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
            )
        )
    }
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
