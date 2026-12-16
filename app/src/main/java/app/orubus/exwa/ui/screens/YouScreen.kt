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
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.Duo
import kotlinx.coroutines.launch
import org.json.JSONObject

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
    val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "blurple")
    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

    var engineInfo by remember { mutableStateOf("starting…") }
    var otaStatus by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        engineInfo = if (CoreBus.connected) "running · api :${CoreBus.apiPort()} · core ${ExwaCore.version}"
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

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            ExwaTopBar(title = "You", menuItems = listOf("Log out" to {}))
        }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .glassPanel(RoundedCornerShape(24.dp), dark = true)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(phone.ifBlank { "exwa" }, size = 56.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        if (phone.isBlank()) "not linked" else "+$phone",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        "Hey there! I am using exwa.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Section("Privacy & who can see you")
            ToggleRow("Anti-delete", "Messages people delete stay visible", antiDelete) {
                scope.launch { prefs.setPrivacy(antiDelete = it) }
            }
            ToggleRow("View once keeper", "View-once media stays openable", viewOnce) {
                scope.launch { prefs.setPrivacy(viewOnce = it) }
            }
            ToggleRow("No blue ticks", "Read without sending read receipts", hideReceipts) {
                scope.launch { prefs.setPrivacy(hideReceipts = it) }
            }
            ToggleRow("Ghost last seen", "Your last seen never updates", ghostLastSeen) {
                scope.launch { prefs.setPrivacy(ghostLastSeen = it) }
            }
            ToggleRow("Status bypass", "Post beyond WhatsApp quality + length caps", statusBypass) {
                scope.launch { prefs.setPrivacy(statusBypass = it) }
            }
            ToggleRow("Stickers with sound", "Sticker creation keeps the audio", stickerSound) {
                scope.launch { prefs.setPrivacy(stickerSound = it) }
            }
        }

        item {
            Section("Accent")
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .glassPanel(RoundedCornerShape(20.dp), dark = true)
                    .padding(14.dp)
            ) {
                // default blurple + seven accents + monochrome (ink/paper)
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
            }
        }
        item {
            Section("Theme")
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("dark", "light", "system").forEach { mode ->
                    val sel = darkMode == mode
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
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
            // surface language — liquid glass or flat material
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("glass" to "Liquid Glass", "material" to "Material UI").forEach { (id, label) ->
                    val sel = uiMode == id
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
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

        item {
            Section("Engine")
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .glassPanel(RoundedCornerShape(20.dp), dark = true)
                    .padding(14.dp)
            ) {
                Column {
                    Text(
                        "ex engine",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        engineInfo,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Runs the WhatsApp session fully on-device. Battery-optimization exemption recommended in system settings.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Section("Updates (OTA)")
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .glassPanel(RoundedCornerShape(20.dp), dark = true)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "exwa " + BuildConfig.VERSION_NAME,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (otaStatus.isNotEmpty()) {
                        Text(
                            otaStatus,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            otaStatus = "checking…"
                            scope.launch {
                                val m = OtaManager.check()
                                otaStatus = if (m == null) "already on the latest build"
                                else "update available: v${m.version} · downloading…"
                                if (m != null) {
                                    runCatching { OtaManager.installLatest(ctx, m) }
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        "Check",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }

        item {
            Section("About")
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(
                    "exwa " + BuildConfig.VERSION_NAME,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "made by Orubus, not Meta",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "app.orubus.exwa",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(90.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
    )
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp)
            .glassPanel(RoundedCornerShape(18.dp), dark = true, intensity = 0.8f)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                subtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
