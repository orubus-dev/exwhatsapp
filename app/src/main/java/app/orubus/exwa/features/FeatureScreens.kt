package app.orubus.exwa.features

import app.orubus.exwa.Accounts

import android.content.Context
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.glass.glassPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// shared scaffolding
// ---------------------------------------------------------------------------

@Composable
fun FeatureScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, "back",
                    tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = MaterialTheme.colorScheme.onBackground)
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) { item { content() } }
    }
}

@Composable
fun FeatureRow(title: String, subtitle: String = "", onClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            if (subtitle.isNotBlank()) {
                Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 16.sp)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun FeatureToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    GlassRow(title,subtitle,checked,onChange)
}

@Composable
fun FeatureInput(value: String, onValue: (String) -> Unit, hint: String, numeric: Boolean = false) {
    BasicTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        textStyle = TextStyle(fontSize = 15.sp, color = MaterialTheme.colorScheme.onBackground),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(hint, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                inner()
            }
        }
    )
}

@Composable
fun PrimaryButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
private fun spModifier() { Spacer(Modifier.height(10.dp)) }

// ---------------------------------------------------------------------------
// privacy hub
// ---------------------------------------------------------------------------

@Composable
fun PrivacyHubScreen(prefs: ExwaPrefs, store: FeatureStore, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val appLock by prefs.appLock.collectAsStateWithLifecycle(initialValue = false)
    val hiddenPreviews by prefs.hiddenPreviews.collectAsStateWithLifecycle(initialValue = false)
    val shotProtect by prefs.screenshotProtection.collectAsStateWithLifecycle(initialValue = false)
    val incognito by prefs.incognitoStatus.collectAsStateWithLifecycle(initialValue = false)
    val unknownFilter by prefs.unknownCallFilter.collectAsStateWithLifecycle(initialValue = false)
    val dndOn by prefs.dndEnabled.collectAsStateWithLifecycle(initialValue = false)
    val dndFrom by prefs.dndFrom.collectAsStateWithLifecycle(initialValue = 1320)
    val dndTo by prefs.dndTo.collectAsStateWithLifecycle(initialValue = 420)
    val antiDelete by prefs.antiDelete.collectAsStateWithLifecycle(initialValue = true)
    val viewOnce by prefs.viewOnce.collectAsStateWithLifecycle(initialValue = true)
    val hideReceipts by prefs.hideReceipts.collectAsStateWithLifecycle(initialValue = true)
    val ghostLastSeen by prefs.ghostLastSeen.collectAsStateWithLifecycle(initialValue = true)
    val statusBypass by prefs.statusBypass.collectAsStateWithLifecycle(initialValue = true)
    val stickerSound by prefs.stickerSound.collectAsStateWithLifecycle(initialValue = true)
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    FeatureScreen("Privacy", onBack = onBack) {
        FeatureRow("Blocked contacts","Manage your linked account’s block list",onClick={onOpen("blocked")}) {
            Text("›",fontSize=22.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FeatureRow("Chat receipts","Single, double and blue ticks",onClick={onOpen("receipts")}) {
            Text("›",fontSize=22.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        spModifier()
        OptionRow(prefs,"ghost","Ghost mode","Use inactive receipts and hide presence, typing, recording, reads, plays and status views. Turn off to restore individual choices.")
        spModifier()
        Text(
            "Messages",
            fontSize = 12.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        spModifier()
        OptionRow(prefs,"showEdits","Show edited labels","On this device only. Override in each chat’s privacy settings.")
        FeatureToggle("Anti-delete", "Keep received text and ordinary media details after sender deletion. Save a permanent copy before files expire.", antiDelete) {
            scope.launch { prefs.setPrivacy(antiDelete = it) }
        }
        spModifier()
        FeatureToggle("No blue ticks", "Applies when custom receipts are off.", hideReceipts) {
            scope.launch { prefs.setPrivacy(hideReceipts = it) }
        }
        spModifier()
        FeatureToggle("Hide online presence", "Report this companion as unavailable. Other devices control their own presence.",ghostLastSeen) {
            scope.launch { prefs.setPrivacy(ghostLastSeen=it) }
        }
        PrivacyOptions(prefs)
        spModifier()
        Text(
            "Locks & visibility",
            fontSize = 12.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        spModifier()
        FeatureToggle("App lock", "Require your device credentials every time exwa opens", appLock) {
            if (it && ctx.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure != true)
                android.widget.Toast.makeText(ctx, "Set a screen lock on your phone first.", android.widget.Toast.LENGTH_LONG).show()
            else scope.launch { prefs.setAppLock(it) }
        }
        spModifier()
        FeatureToggle("Hidden notification previews", "Notifications show \"New message\" instead of the body", hiddenPreviews) {
            scope.launch { prefs.setHiddenPreviews(it) }
        }
        spModifier()
        FeatureToggle("Screenshot protection", "Sensitive Exwa screens reject screenshots and screen recording", shotProtect) {
            scope.launch { prefs.setScreenshotProtection(it) }
        }
        spModifier()
        var allMute by remember{mutableStateOf(false)}
        if(allMute)app.orubus.exwa.ui.screens.MuteDuration(prefs,""){allMute=false}
        FeatureRow("Mute all messages","Choose a duration or unmute",onClick={allMute=true})
        FeatureToggle("Do Not Disturb", "Mute all exwa notifications in a daily window", dndOn) {
            scope.launch { prefs.setDnd(it, dndFrom, dndTo) }
        }
        spModifier()
        FeatureRow("Quiet window", "from ${FeatureStore.fmtClock(dndFrom)} to ${FeatureStore.fmtClock(dndTo)}") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("From", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    FeatureInput(
                        (dndFrom / 60).toString().padStart(2, '0'),
                        onValue = { h ->
                            val hour = h.toIntOrNull() ?: return@FeatureInput
                            if (hour in 0..23) scope.launch { prefs.setDnd(dndOn, hour * 60 + dndFrom % 60, dndTo) }
                        },
                        hint = "hh", numeric = true
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("To", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    FeatureInput(
                        (dndTo / 60).toString().padStart(2, '0'),
                        onValue = { h ->
                            val hour = h.toIntOrNull() ?: return@FeatureInput
                            if (hour in 0..23) scope.launch { prefs.setDnd(dndOn, dndFrom, hour * 60 + dndTo % 60) }
                        },
                        hint = "hh", numeric = true
                    )
                }
            }
        }
        spModifier()
        FeatureRow("Scheduled privacy profiles", "Time-boxed privacy switches that flip themselves") {
            Text("open", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { onOpen("profiles") })
        }
        spModifier()
        FeatureRow("Individual controls","Open a chat and tap its name to set a lock, mute calls or hide receipts.")
        spModifier()
        FeatureRow("Privacy activity dashboard", "What exwa has been protecting, in numbers") {
            Text("open", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { onOpen("dashboard") })
        }
        spModifier()
        FeatureRow("Session monitor", "Live connection + device session status") {
            Text("open", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { onOpen("sessions") })
        }
        spModifier()
        FeatureRow("Device permissions manager", "What exwa may touch, on the record") {
            Text("open", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { onOpen("permissions") })
        }
        spModifier()
        FeatureRow("Sensitive-data protection & local encryption", "Feature store is AES-256-GCM under a hardware keystore key; media and chats stay in app-private storage") {
        }
        spModifier(); Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// privacy profiles
// ---------------------------------------------------------------------------

@Composable
fun ProfilesScreen(prefs: ExwaPrefs, store: FeatureStore, onBack: () -> Unit) {
    val profiles = remember { mutableStateOf(store.profiles()) }
    var name by remember { mutableStateOf("") }
    var fromH by remember { mutableStateOf("22") }
    var toH by remember { mutableStateOf("7") }

    FeatureScreen("Scheduled privacy profiles", onBack) {
        spModifier()
        Text("A profile flips hide-read-receipts, ghost last-seen and DND inside its window — automatically, every day.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
        spModifier()
        profiles.value.forEach { p ->
            FeatureRow(
                p.name,
                "${FeatureStore.fmtClock(p.fromMin)} – ${FeatureStore.fmtClock(p.toMin)} · " +
                    listOfNotNull(
                        if (p.hideRead) "no blue ticks" else null,
                        if (p.ghostLastSeen) "ghost seen" else null,
                        if (p.dnd) "DND" else null
                    ).joinToString(", ").ifBlank { "no switches" },
                onClick = {
                    store.saveProfiles(profiles.value.filterNot { it.id == p.id })
                    profiles.value = store.profiles()
                },
                trailing = {
                    Icon(Icons.Filled.Delete, "delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                }
            )
            spModifier()
        }
        FeatureInput(name, { name = it }, "Profile name (e.g. Night)")
        spModifier()
        Row {
            FeatureInput(fromH, { fromH = it }, "from h", numeric = true)
            Spacer(Modifier.width(8.dp))
            FeatureInput(toH, { toH = it }, "to h", numeric = true)
        }
        spModifier()
        PrimaryButton("Add profile") {
            val f = (fromH.toIntOrNull() ?: 22) * 60
            val t = (toH.toIntOrNull() ?: 7) * 60
            if (name.isNotBlank()) {
                store.saveProfiles(
                    profiles.value + FeatureStore.PrivacyProfile(
                        "P-${System.currentTimeMillis()}", name, f, t,
                        hideRead = true, ghostLastSeen = true, dnd = true
                    )
                )
                profiles.value = store.profiles()
                name = ""
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// per-contact privacy + call blocking
// ---------------------------------------------------------------------------

@Composable
fun ContactPrivacyScreen(store: FeatureStore, onBack: () -> Unit) {
    val all = remember { mutableStateOf(store.contactPrivacyJson()) }
    val blocked = remember { mutableStateOf(store.blockedNumbers()) }
    var jid by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }

    FeatureScreen("Per-contact privacy", onBack) {
        spModifier()
        Text("Overrides per chat id. Keys: hideRead, blockCalls, ghostSeen.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        spModifier()
        all.value.keys().forEach { key ->
            val o = all.value.optJSONObject(key) ?: JSONObject()
            FeatureRow(
                key,
                o.keys().asSequence().map { "$it=${o.optString(it)}" }.joinToString(" · "),
                onClick = {
                    store.setContactPrivacy(key, null)
                    all.value = store.contactPrivacyJson()
                },
                trailing = { Icon(Icons.Filled.Delete, "remove", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) }
            )
            spModifier()
        }
        FeatureInput(jid, { jid = it }, "chat id to override (e.g. 2348012345678@s.whatsapp.net)")
        spModifier()
        PrimaryButton("Block calls + hide read for this contact") {
            if (jid.isNotBlank()) {
                store.setContactPrivacy(
                    jid,
                    JSONObject().put("hideRead", true).put("blockCalls", true).put("ghostSeen", true)
                )
                all.value = store.contactPrivacyJson()
                jid = ""
            }
        }
        spModifier(); Spacer(Modifier.height(14.dp))
        Text("Blocked numbers (global incoming-call restrictions)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
        spModifier()
        blocked.value.forEach { n ->
            FeatureRow(n, "calls from this number never ring", onClick = {
                store.setBlockedNumbers(blocked.value - n)
                blocked.value = store.blockedNumbers()
            }, trailing = { Icon(Icons.Filled.Delete, "unblock", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) })
            spModifier()
        }
        Row {
            FeatureInput(number, { number = it }, "+234…", numeric = false)
            Spacer(Modifier.width(8.dp))
            PrimaryButton("Block") {
                if (number.isNotBlank()) {
                    store.setBlockedNumbers(blocked.value + number)
                    blocked.value = store.blockedNumbers()
                    number = ""
                }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// dashboard / sessions / permissions
// ---------------------------------------------------------------------------

@Composable
fun DashboardScreen(store: FeatureStore, onBack: () -> Unit) {
    val stats = remember { mutableStateOf(JSONObject()) }
    LaunchedEffect(Unit) { stats.value = store.dashboardJson() }
    val d = stats.value
    FeatureScreen("Privacy activity dashboard", onBack) {
        spModifier()
        val rows = listOf(
            "Reminders pending" to d.optInt("remindersPending", 0),
            "Reminders completed" to d.optInt("remindersDone", 0),
            "Active workflows" to d.optInt("workflows", 0),
            "Automation runs (24h)" to d.optInt("runsToday", 0),
            "Privacy profiles" to d.optInt("profiles", 0),
            "Blocked numbers" to d.optInt("blockedNumbers", 0),
            "Conversation notes" to d.optInt("notes", 0),
            "Labels" to d.optInt("labels", 0),
        )
        rows.forEach { (k, v) ->
            FeatureRow(k, "") { Text("$v", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
            spModifier()
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun SessionsScreen(onBack: () -> Unit) {
    val info = remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        runCatching {
            withContext(Dispatchers.IO) {
                CoreBus.request("session.info", JSONObject())
            }
        }.onSuccess { info.value = it.optJSONObject("result") }
    }
    FeatureScreen("Session monitor", onBack) {
        spModifier()
        val i = info.value
        if (i == null) {
            Text("Connecting to the core session…", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            FeatureRow("Engine connection", if (i.optBoolean("connected", false)) "live — WhatsApp edge reachable" else "down — retrying in the background") {
                Icon(
                    Icons.Filled.Check,
                    null,
                    tint = if (i.optBoolean("connected", false)) Color(0xFF31C48D) else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }
            spModifier()
            FeatureRow("Linked account", i.optJSONObject("pair")?.optString("phone")?.ifBlank { "not linked" } ?: "not linked") { }
            spModifier()
            FeatureRow("Core version", i.optString("version", "-")) { }
            spModifier()
            FeatureRow("Local API", "loopback only — 127.0.0.1, nothing listens on the network") { }
        }
        spModifier()
        PrimaryButton("Refresh") {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { CoreBus.request("session.info", JSONObject()) }
                }.onSuccess { info.value = it.optJSONObject("result") }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val perms = remember {
        listOf(
            "Notifications" to "post message + call notifications",
            "Storage (app-private)" to "chat media, backups, exports — never shared",
            "Network" to "the WhatsApp session itself",
            "Battery optimization exemption" to "keeps the background session alive",
            "Contacts (optional)" to "only if you enable contact-backed names",
        )
    }
    FeatureScreen("Device permissions manager", onBack) {
        spModifier()
        perms.forEach { (name, why) ->
            FeatureRow(name, why) {
                Icon(Icons.Filled.Check, null, tint = Color(0xFF31C48D), modifier = Modifier.size(18.dp))
            }
            spModifier()
        }
        Text(
            "exwa requests no location, no microphone unless you record a voice note, and no access to other apps' data.",
            fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp
        )
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// vault
// ---------------------------------------------------------------------------

@Composable
fun VaultScreen(prefs: ExwaPrefs, store: FeatureStore, onBack: () -> Unit) {
    val vaultOn by prefs.vaultEnabled.collectAsStateWithLifecycle(initialValue = false)
    val vaultSecret by prefs.vaultSecret.collectAsStateWithLifecycle(initialValue = "")
    val vaultMethod by prefs.vaultMethod.collectAsStateWithLifecycle(initialValue = "pin")
    val vaultChatsJson by prefs.vaultChats.collectAsStateWithLifecycle(initialValue = "[]")
    var entry by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var newChat by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    var unlocked by remember(vaultSecret) { mutableStateOf(false) }
    var wrongPin by remember { mutableStateOf(false) }
    val hiddenChats = runCatching {
        val arr = JSONArray(vaultChatsJson)
        (0 until arr.length()).map { arr.optString(it) }
    }.getOrDefault(emptyList())

    FeatureScreen("Hidden Chat Vault", onBack) {
        spModifier()
        if (!vaultOn || vaultSecret.isBlank()) {
            Text(
                "Set a PIN of 4–8 digits. This hides chats from the list and message search on this device. It does not encrypt chat files.",
                fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp
            )
            spModifier()
            FeatureInput(entry, { entry = it.filter { c -> c.isDigit() } }, if (vaultMethod == "pattern") "pattern path (e.g. 12589)" else "PIN (4–8 digits)", numeric = true)
            spModifier()
            FeatureInput(confirm, { confirm = it.filter { c -> c.isDigit() } }, "confirm", numeric = true)
            spModifier()
            Row {
                PrimaryButton("Set PIN") {
                    if (entry.length in 4..8 && entry == confirm) {
                        scope.launch {
                            prefs.setVault(true, store.hashSecret(entry), "pin")
                            entry = ""; confirm = ""
                        }
                    }
                }
            }
        } else if (!unlocked) {
            androidx.compose.material3.OutlinedTextField(
                value = entry, onValueChange = { entry = it.filter(Char::isDigit).take(8); wrongPin = false },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                label = { Text("Vault PIN") }, singleLine = true)
            if (wrongPin) Text("Incorrect PIN", color = MaterialTheme.colorScheme.error)
            PrimaryButton("Unlock") {
                unlocked = store.hashSecret(entry) == vaultSecret
                wrongPin = !unlocked
                entry = ""
            }
        } else {
            FeatureRow("Vault armed (${vaultMethod.uppercase()})", "Chats below stay invisible until the vault unlocks") { }
            spModifier()
            hiddenChats.forEach { chat ->
                FeatureRow(chat, "hidden", onClick = {
                    scope.launch {
                        val arr = JSONArray()
                        (hiddenChats - chat).forEach { arr.put(it) }
                        prefs.setVaultChats(arr.toString())
                    }
                }, trailing = { Icon(Icons.Filled.Delete, "unhide", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) })
                spModifier()
            }
            FeatureInput(newChat, { newChat = it }, "chat id to hide (e.g. 23480…@s.whatsapp.net)")
            spModifier()
            PrimaryButton("Hide chat") {
                if (newChat.isNotBlank()) {
                    scope.launch {
                        val arr = JSONArray()
                        (hiddenChats + newChat).distinct().forEach { arr.put(it) }
                        prefs.setVaultChats(arr.toString())
                        newChat = ""
                    }
                }
            }
            spModifier()
            PrimaryButton("Disable vault") {
                scope.launch { prefs.setVaultChats("[]"); prefs.setVault(false, "", "pin") }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// reminders / notes / labels
// ---------------------------------------------------------------------------

@Composable
fun RemindersScreen(store: FeatureStore, onBack: () -> Unit) {
    val reminders = remember { mutableStateOf(store.reminders()) }
    var chatId by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("30") }

    FeatureScreen("Message reminders", onBack) {
        spModifier()
        reminders.value.forEach { r ->
            FeatureRow(
                r.text.ifBlank { "(reminder)" },
                "${r.chatId.substringBefore("@")} · ${FeatureStore.fmtTime(r.atMs)}" + if (r.done) " · done" else "",
                onClick = {
                    if (!r.done) {
                        store.completeReminder(r.id)
                        reminders.value = store.reminders()
                    }
                },
                trailing = {
                    Icon(
                        if (r.done) Icons.Filled.Check else Icons.Filled.Delete,
                        null,
                        tint = if (r.done) Color(0xFF31C48D) else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
            spModifier()
        }
        FeatureInput(chatId, { chatId = it }, "chat id (leave blank = general)")
        spModifier()
        FeatureInput(text, { text = it }, "what to remind")
        spModifier()
        FeatureInput(minutes, { minutes = it }, "in how many minutes", numeric = true)
        spModifier()
        PrimaryButton("Schedule") {
            val mins = minutes.toIntOrNull() ?: 30
            store.addReminder(chatId.trim(), text.trim(), System.currentTimeMillis() + mins * 60_000L)
            reminders.value = store.reminders()
            text = ""
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun NotesScreen(store: FeatureStore, onBack: () -> Unit) {
    val notes = remember { mutableStateOf(store.allNotes()) }
    var chatId by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    FeatureScreen("Conversation notes", onBack) {
        spModifier()
        notes.value.forEach { (chat, note) ->
            FeatureRow(chat.substringBefore("@"), note, onClick = {
                chatId = chat; text = note
            })
            spModifier()
        }
        FeatureInput(chatId, { chatId = it }, "chat id")
        spModifier()
        FeatureInput(text, { text = it }, "private note (only visible to you)")
        spModifier()
        PrimaryButton("Save note") {
            if (chatId.isNotBlank()) {
                store.setNote(chatId.trim(), text)
                notes.value = store.allNotes()
                text = ""
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun LabelsScreen(store: FeatureStore, onBack: () -> Unit) {
    val labels = remember { mutableStateOf(store.labels()) }
    var name by remember { mutableStateOf("") }
    val colors = listOf(0xFF5865F2.toInt(), 0xFF31C48D.toInt(), 0xFFF59E0B.toInt(), 0xFFEF4444.toInt(), 0xFF8B5CF6.toInt())
    var colorIdx by remember { mutableIntStateOf(0) }
    FeatureScreen("Contact labels", onBack) {
        spModifier()
        labels.value.forEach { l ->
            FeatureRow(
                l.name,
                "${l.chats.size} chat(s)",
                onClick = {
                    store.saveLabels(labels.value.filterNot { it.id == l.id })
                    labels.value = store.labels()
                },
                trailing = {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(Color(l.color)))
                }
            )
            spModifier()
        }
        FeatureInput(name, { name = it }, "label name (e.g. Work, Family)")
        spModifier()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            colors.forEachIndexed { i, c ->
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(c).copy(alpha = if (i == colorIdx) 1f else 0.4f))
                        .clickable { colorIdx = i }
                )
            }
        }
        spModifier()
        PrimaryButton("Add label") {
            if (name.isNotBlank()) {
                store.saveLabels(labels.value + FeatureStore.Label("L-${System.currentTimeMillis()}", name.trim(), colors[colorIdx], emptyList()))
                labels.value = store.labels()
                name = ""
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// search + export
// ---------------------------------------------------------------------------

@Composable
fun SearchScreen(chats: List<app.orubus.exwa.data.Chat>, onOpenChat: (String) -> Unit, onBack: () -> Unit, initial:String="", onMatch:((String,String)->Unit)?=null) {
    var query by remember { mutableStateOf(initial) }
    var msgs by remember { mutableStateOf(listOf<Map<String, String>>()) }
    val visible = remember(chats) { chats.associateBy { it.id } }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(query, visible) {
        msgs = emptyList()
        error = false
        busy = query.trim().length >= 2
        if (!busy) return@LaunchedEffect
        kotlinx.coroutines.delay(200)
        try {
            val response = CoreBus.request("messages.search", JSONObject().put("q", query.trim()))
            val arr = response.getJSONObject("result").getJSONArray("messages")
            msgs = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val id = item.optString("chatId")
                    if (id !in visible || item.optBoolean("viewOnce") || item.optBoolean("deleted")) continue
                    add(mapOf("chatId" to id, "id" to item.optString("id"), "body" to item.optString("body").take(100),
                        "ts" to TimeFmt.short(item.optLong("ts"))))
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { error = true }
        finally { busy = false }
    }
    FeatureScreen("Search chat history", onBack) {
        spModifier()
        FeatureInput(query, { query = it }, "Search messages…")
        spModifier()
        when {
            error -> Text("Search is temporarily unavailable.")
            busy -> Text("Searching…")
            msgs.isEmpty() && query.trim().length >= 2 -> Text("No matches in synced history.")
        }
        msgs.forEach { message ->
            val id = message["chatId"] ?: return@forEach
            val row = visible[id] ?: return@forEach
            FeatureRow(row.name + " · " + message["ts"], message["body"].orEmpty(), onClick = {
                val target=message["id"].orEmpty()
                if(onMatch!=null && target.isNotBlank())onMatch(id,target) else onOpenChat(id)
            })
            spModifier()
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun ExportScreen(onBack: () -> Unit) {
    var chatId by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    val prefs = remember(ctx) { ExwaPrefs(ctx) }
    var lastExport by remember { mutableStateOf<Pair<String,java.io.File>?>(null) }
    val writer=app.orubus.exwa.data.rememberDeviceSave("application/json"){target->
        val export=lastExport
        if(target!=null && export!=null)scope.launch{
            status=try{
                withContext(Dispatchers.IO){
                    check(!prefs.options.first().concealed(export.first))
                    val hidden=JSONArray(prefs.vaultChats.first())
                    check((0 until hidden.length()).none{hidden.optString(it)==export.first})
                    target.write(ctx){out->export.second.inputStream().use{it.copyTo(out)}}
                }
                target.result
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){"Couldn’t save this export. Check chat access and storage."}
        }
    }
    FeatureScreen("Conversation export", onBack) {
        spModifier()
        Text("Exports the last 5,000 messages of a chat as JSON into app storage, then shares it through the system share sheet.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
        spModifier()
        FeatureInput(chatId, { chatId = it }, "chat id (e.g. 23480…@s.whatsapp.net)")
        spModifier()
        PrimaryButton("Export chat") {
            val selectedChat=chatId.trim()
            lastExport=null
            status = "Exporting…"
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        require(!prefs.options.first().concealed(selectedChat)) { "Unlock and unhide this chat before exporting." }
                        val hidden = JSONArray(prefs.vaultChats.first())
                        require((0 until hidden.length()).none { hidden.optString(it) == selectedChat }) { "Unhide this chat before exporting." }
                        val res = CoreBus.request("messages.export", JSONObject().put("chatId", selectedChat))
                        val result = res.optJSONObject("result") ?: throw IllegalStateException("no data")
                        val dir = java.io.File(Accounts.files(ctx), "exports").apply { mkdirs() }
                        val f = java.io.File(dir, "export-${System.currentTimeMillis()}.json")
                        f.writeText(result.toString())
                        f
                    }
                }.onSuccess { f ->
                    lastExport=selectedChat to f
                    status = "Export ready"
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        ctx, ctx.packageName + ".fileprovider", f
                    )
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "Share export")) }
                }.onFailure { status = "Export failed: ${it.message ?: "-"}" }
            }
        }
        lastExport?.takeIf{it.first==chatId.trim()}?.let{(_,file)->
            Text("The device copy is unencrypted and remains after deleting a chat.",fontSize=12.sp)
            androidx.compose.material3.TextButton(onClick={writer.launch(file.name)}){Text("Save export to device")}
        }
        spModifier()
        if (status.isNotEmpty()) Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// media
// ---------------------------------------------------------------------------

@Composable
fun MediaGalleryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { FeatureStore(ctx) }
    val files = remember { mutableStateOf(emptyList<java.io.File>()) }
    val prefs=remember(ctx){ExwaPrefs(ctx)}
    LaunchedEffect(Unit) {
        runCatching {
            val hidden=JSONArray(prefs.vaultChats.first())
            files.value=app.orubus.exwa.data.HistoryReader(ctx).visibleFiles(prefs.options.first(),
                (0 until hidden.length()).map{hidden.getString(it)}.toSet()).sortedByDescending{it.lastModified()}
        }
    }
    FeatureScreen("Unified media gallery", onBack) {
        spModifier()
        if (files.value.isEmpty()) {
            Text(
                "No media yet — images, videos, documents and stickers you receive are stored app-private and appear here.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp
            )
        }
        files.value.take(100).forEach { f ->
            FeatureRow(
                f.name,
                "${store.humanSize(f.length())} · ${FeatureStore.fmtTime(f.lastModified())}",
                onClick = {
                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
                    val open = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, ctx.contentResolver.getType(uri) ?: "*/*")
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { ctx.startActivity(open) }
                }
            )
            spModifier()
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun StorageScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { FeatureStore(ctx) }
    val roots = remember { mutableStateOf(listOf<Pair<String, Long>>()) }
    LaunchedEffect(Unit) {
        roots.value = store.mediaRoots(ctx).map { it.name to (it.walk().filter { f -> f.isFile }.map { f -> f.length() }.sum()) }
    }
    FeatureScreen("Storage analyser", onBack) {
        spModifier()
        var total = 0L
        roots.value.forEach { (name, size) ->
            total += size
            FeatureRow(name, store.humanSize(size)) { }
            spModifier()
        }
        FeatureRow("Total media", store.humanSize(total)) {
            Text(store.humanSize(total), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        spModifier()
        FeatureRow("Automatic media organisation", "Files sort themselves into images / videos / audios / documents / stickers on arrival") { }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
fun DuplicatesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { FeatureStore(ctx) }
    val dupes = remember { mutableStateOf<Map<String, List<java.io.File>>>(emptyMap()) }
    var scanning by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { dupes.value = store.duplicates(ctx) }
        scanning = false
    }
    FeatureScreen("Duplicate media detection", onBack) {
        spModifier()
        if (scanning) {
            Text("Hashing media…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (dupes.value.isEmpty()) {
            Text("No duplicates — every stored file is unique content.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            dupes.value.forEach { (_, group) ->
                val keep = group.first()
                FeatureRow(keep.name, "${group.size - 1} duplicate(s) · keep newest", onClick = {
                    group.drop(1).forEach { it.delete() }
                    dupes.value = store.duplicates(ctx)
                }, trailing = {
                    Text("clean", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                })
                spModifier()
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// ---------------------------------------------------------------------------
// automation
// ---------------------------------------------------------------------------

@Composable
fun AutomationScreen(store: FeatureStore, prefs: ExwaPrefs, onBack: () -> Unit) {
    val workflows = remember { mutableStateOf(store.workflows()) }
    val logs = remember { mutableStateOf(store.logs()) }
    val focusUntil by prefs.focusUntil.collectAsStateWithLifecycle(initialValue = 0L)
    var name by remember { mutableStateOf("") }
    var trigger by remember { mutableIntStateOf(0) }
    var condition by remember { mutableStateOf("") }
    var action by remember { mutableIntStateOf(0) }
    val triggers = listOf("message", "keyword", "contact", "schedule")
    val actions = listOf("notify", "log")

    FeatureScreen("Automations", onBack) {
        SchedulePanel { logs.value = store.logs() }
        Text("Message triggers", fontWeight = FontWeight.Bold)
        spModifier()
        Text(
            "Log events or notify on a match. Set up automatic replies in the conversation’s Chat details.",
            fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp
        )
        spModifier()
        workflows.value.forEach { wf ->
            FeatureRow(
                wf.name,
                "${wf.trigger} · ${wf.condition.ifBlank { "any" }} → ${wf.action}" + if (wf.enabled) "" else " · paused",
                onClick = {
                    store.saveWorkflows(workflows.value.map { if (it.id == wf.id) it.copy(enabled = !it.enabled) else it })
                    workflows.value = store.workflows()
                },
                trailing = {
                    Text(if (wf.enabled) "on" else "off", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                }
            )
            spModifier()
        }

        Text("New workflow", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
        spModifier()
        FeatureInput(name, { name = it }, "name")
        spModifier()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            triggers.forEachIndexed { i, t ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (trigger == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { trigger = i }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) { Text(t, fontSize = 12.5.sp, color = if (trigger == i) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
            }
        }
        spModifier()
        FeatureInput(condition, { condition = it }, when (triggers[trigger]) {
            "keyword" -> "message contains…"
            "contact" -> "chat id contains…"
            "schedule" -> "window 22-7"
            else -> "(no condition)"
        })
        spModifier()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEachIndexed { i, t ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (action == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { action = i }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) { Text(t, fontSize = 12.5.sp, color = if (action == i) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
            }
        }
        spModifier()
        PrimaryButton("Add workflow") {
            if (name.isNotBlank()) {
                store.saveWorkflows(
                    workflows.value + FeatureStore.Workflow(
                        "W-${System.currentTimeMillis()}", name.trim(),
                        triggers[trigger], condition.trim(), actions[action],
                        condition.trim(), enabled = true
                    )
                )
                workflows.value = store.workflows()
                name = ""; condition = ""
            }
        }
        spModifier(); Spacer(Modifier.height(12.dp))

        // focus session
        val inFocus = focusUntil > System.currentTimeMillis()
        FeatureRow("Focus session", if (inFocus) "until ${FeatureStore.fmtTime(focusUntil)} — notifications are held" else "60 minutes of notification silence") {
            GlassSwitch(
                checked = inFocus,
                onCheckedChange = { on ->
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        prefs.setFocusUntil(if (on) System.currentTimeMillis() + 60 * 60_000L else 0L)
                    }
                }
            )
        }
        spModifier()
        Text("Execution log", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
        spModifier()
        if (logs.value.isEmpty()) {
            Text("No runs yet — workflows log every evaluation here.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        logs.value.take(30).forEach { l ->
            FeatureRow(
                l.workflow,
                "${FeatureStore.fmtTime(l.atMs)} · " + (if (l.ok) "ok" else "failed") + (if (l.detail.isNotBlank()) " · ${l.detail}" else "")
            ) { }
            spModifier()
        }
        Spacer(Modifier.height(30.dp))
    }
}
