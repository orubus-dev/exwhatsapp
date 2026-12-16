package app.orubus.exwa.ui.screens

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.R
import app.orubus.exwa.data.Country
import app.orubus.exwa.data.CountryData
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaCore
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.EngineState
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.GlassButton
import app.orubus.exwa.glass.GlassChip
import app.orubus.exwa.glass.glassPanel
import app.orubus.ui.glass.OrubusFlow
import app.orubus.ui.glass.orubusFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// ---------------------------------------------------------------------------
//  honest, one-line status copy
// ---------------------------------------------------------------------------

private fun shortError(raw: String): String = when {
    raw.contains("core socket", true) -> "Engine starting"
    raw.contains("not running", true) -> "Engine starting"
    raw.contains("Offline", true) -> "Reaching WhatsApp"
    raw.contains("Timed out", true) || raw.contains("timeout", true) -> "Timed out"
    raw.contains("refused", true) || raw.contains("not-authorized", true) -> "Code refused"
    raw.contains("rate-overlimit", true) || raw.contains("Wait a moment", true) -> "Slow down"
    raw.contains("Bad number", true) -> "Bad number"
    raw.contains("Closed", true) || raw.contains("closed", true) -> "Reconnecting"
    else -> "Try again"
}

/** errors that are worth an automatic retry (transport-level, not user faults) */
private fun retryable(raw: String): Boolean {
    val s = shortError(raw)
    return s == "Engine starting" || s == "Reaching WhatsApp" ||
        s == "Reconnecting" || s == "Timed out" || s == "Try again"
}

/**
 * TRUE engine readiness: the core ANSWERS. Not the WhatsApp transport —
 * that can only come up after linking. The old gate waited for
 * `connected` and locked every fresh install out behind "Warming up".
 */
private suspend fun engineAlive(): Boolean = runCatching {
    withContext(Dispatchers.IO) {
        val res = CoreBus.request("ping")
        res.optBoolean("ok", true)
    }
}.getOrDefault(false)

/** Full ping snapshot: transport + registration for the status pill. */
private suspend fun pingSnapshot(): JSONObject? = runCatching {
    withContext(Dispatchers.IO) { CoreBus.request("ping") }
}.getOrNull()

// ---------------------------------------------------------------------------
//  PairScreen — full screen, Orubus UI
// ---------------------------------------------------------------------------

/**
 * Login, WhatsApp-style — full screen now, no pop-up: pick your country on
 * the bar, type your number, get a code, paste it into WhatsApp "Link a
 * device". Everything lives in the engine service, so leaving the app to
 * paste the code never kills the pairing: come back and the app is logged
 * in by itself.
 */
@Composable
fun PairScreen(prefs: ExwaPrefs) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val ctx = LocalContext.current
    val dark = MaterialTheme.colorScheme.background.luminant()

    var showPicker by remember { mutableStateOf(false) }
    var country by remember { mutableStateOf(CountryData.byIso("NG") ?: CountryData.all.first()) }
    var national by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Starting engine") }
    var copied by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableStateOf(0) }

    val engineState by ExEngineService.state.collectAsStateWithLifecycle()

    val savedIso by prefs.countryIso.collectAsStateWithLifecycle(initialValue = "NG")
    LaunchedEffect(savedIso) {
        CountryData.byIso(savedIso)?.let { country = it }
    }

    // ---- restore an in-flight pairing after the app came back -----------
    val savedPhone by prefs.pairPhone.collectAsStateWithLifecycle(initialValue = "")
    val savedCode by prefs.pairCode.collectAsStateWithLifecycle(initialValue = "")
    val savedAt by prefs.pairCodeAt.collectAsStateWithLifecycle(initialValue = 0L)
    LaunchedEffect(savedCode, savedAt) {
        if (code == null && savedCode.isNotBlank() && savedPhone.isNotBlank()) {
            val ageMs = System.currentTimeMillis() - savedAt
            if (ageMs < 10 * 60_000L) {
                code = savedCode
                national = savedPhone.removePrefix("+${country.dial}")
                secondsLeft = ((10 * 60_000L - ageMs) / 1000L).toInt().coerceIn(10, 600)
            }
        }
    }

    // ---- engine service + live status ------------------------------------
    LaunchedEffect(Unit) {
        ExEngineService.start(ctx)
        while (isActive) {
            val snap = pingSnapshot()
            val alive = snap?.optBoolean("ok", true) == true
            val transport = snap?.optBoolean("connected", false) == true
            val registered = snap?.optJSONObject("result")?.optBoolean("registered", false) == true ||
                snap?.optBoolean("registered", false) == true
            status = when {
                engineState == EngineState.STARTING || !alive -> "Starting engine"
                registered -> "Linked"
                transport -> "Ready — get your code"
                else -> "Reaching WhatsApp"
            }
            if (registered) prefs.setLinked(true, "+${country.dial}${national}")
            delay(if (registered) 5_000 else 1_500)
        }
    }

    // ---- countdown on the displayed code ----------------------------------
    LaunchedEffect(code) {
        if (code != null) {
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft -= 1
            }
        }
    }

    // ---- copied feedback ----------------------------------------------------
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_600)
            copied = false
        }
    }

    // ---- the engine announces codes on the bus too (async emit) ----------
    LaunchedEffect(Unit) {
        CoreBus.events.collect { ev ->
            when (ev.optString("event")) {
                "pair.code" -> {
                    val c = ev.optString("code")
                    if (c.isNotBlank()) {
                        code = c
                        busy = false
                        error = null
                        secondsLeft = 120
                        scope.launch {
                            prefs.setPairing("+${country.dial}${national}", c)
                        }
                    }
                }
                "pair.linked" -> {
                    busy = false
                    prefs.setLinked(true, "+${country.dial}${national}")
                    scope.launch { prefs.clearPairing() }
                }
            }
        }
    }

    // ---- while a code is on screen, watch for the link completing ---------
    LaunchedEffect(code) {
        if (code == null) return@LaunchedEffect
        while (isActive && code != null) {
            delay(3_000)
            val snap = pingSnapshot()
            val registered = snap?.optBoolean("registered", false) == true
            if (registered) {
                busy = false
                prefs.setLinked(true, "+${country.dial}${national}")
                scope.launch { prefs.clearPairing() }
                return@LaunchedEffect
            }
        }
    }

    if (showPicker) {
        CountryPickerScreen(
            onPick = { c ->
                country = c
                showPicker = false
                scope.launch { prefs.setCountryIso(c.iso) }
            },
            onBack = { showPicker = false }
        )
        return
    }

    // ------------------------------------------------------------------
    //  full-screen body
    // ------------------------------------------------------------------
    Box(
        Modifier
            .fillMaxSize()
            .orubusFlow(if (dark) OrubusFlow.Ink else OrubusFlow.Lagoon, speed = 0.8f)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(20.dp))

            // ---- brand row ----
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_wa_mono),
                    contentDescription = "exwa",
                    modifier = Modifier.size(34.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "exwa",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp,
                    color = Color.White
                )
                Spacer(Modifier.weight(1f))
                GlassChip(label = "Login", selected = false, onClick = {})
            }

            Spacer(Modifier.height(34.dp))

            // ---- title ----
            Text(
                "Link your WhatsApp",
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Black,
                color = Color.White,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Type your number, paste the code in WhatsApp. The engine keeps pairing alive while you switch apps.",
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(20.dp))

            // ---- steps ----
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassChip("1 Number", code == null, {}, modifier = Modifier.weight(1f))
                GlassChip("2 Code", code != null, {}, modifier = Modifier.weight(1f))
                GlassChip("3 WhatsApp", false, {}, modifier = Modifier.weight(1f))
            }

            Spacer(Modifier.height(18.dp))

            if (code == null) {
                // ---- country bar (full width) ----
                Row(
                    Modifier
                        .fillMaxWidth()
                        .glassPanel(
                            RoundedCornerShape(ExwaGlass.radiusRow),
                            dark = true,
                            intensity = 1.05f
                        )
                        .clip(RoundedCornerShape(ExwaGlass.radiusRow))
                        .clickable { showPicker = true }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Country",
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.6f)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${country.iso} +${country.dial}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.ExpandMore,
                        contentDescription = "pick country",
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(Modifier.height(12.dp))

                // ---- phone number field ----
                Row(
                    Modifier
                        .fillMaxWidth()
                        .glassPanel(
                            RoundedCornerShape(ExwaGlass.radiusRow),
                            dark = true,
                            intensity = 1.05f
                        )
                        .clip(RoundedCornerShape(ExwaGlass.radiusRow))
                        .padding(horizontal = 18.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "+${country.dial}",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(
                        value = national,
                        onValueChange = { national = it.filter { c -> c.isDigit() }.take(15) },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        decorationBox = { inner ->
                            Box(Modifier.padding(vertical = 16.dp)) {
                                if (national.isEmpty()) {
                                    Text(
                                        "phone number",
                                        fontSize = 16.sp,
                                        color = Color.White.copy(alpha = 0.4f)
                                    )
                                }
                                inner()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(20.dp))

                // ---- CTA ----
                GlassButton(
                    label = "Get linking code",
                    busy = busy,
                    onClick = { requestWithRetry(scope, prefs, country, national) { c, e, b ->
                        if (c != null) code = c
                        if (e != null) error = e
                        busy = b
                    } },
                    enabled = national.length >= 7
                )

                Spacer(Modifier.height(14.dp))
            } else {
                // ---- the code ----
                Spacer(Modifier.height(6.dp))
                Text(
                    "Your code",
                    fontSize = 13.sp,
                    letterSpacing = 2.sp,
                    color = Color.White.copy(alpha = 0.6f)
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        code!!.chunked(4).joinToString("-"),
                        fontSize = 40.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center,
                        color = Color.White,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier
                            .size(52.dp)
                            .glassPanel(CircleShape, dark = true, intensity = 1.2f)
                            .clip(CircleShape)
                            .clickable {
                                clipboard.setText(AnnotatedString(code!!))
                                copied = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                            contentDescription = if (copied) "copied" else "copy code",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (copied) "Copied — paste it in WhatsApp"
                    else "expires in ${secondsLeft / 60}m ${secondsLeft % 60}s",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.65f)
                )
                Spacer(Modifier.height(22.dp))

                // ---- instructions card ----
                Column(
                    Modifier
                        .fillMaxWidth()
                        .glassPanel(
                            RoundedCornerShape(ExwaGlass.radiusRow),
                            dark = true,
                            intensity = 1.0f
                        )
                        .padding(18.dp)
                ) {
                    Text(
                        "In WhatsApp",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(Modifier.height(8.dp))
                    Instruction("Open WhatsApp on your phone")
                    Instruction("Settings → Linked devices")
                    Instruction("Link a device → Link with phone number instead")
                    Instruction("Paste the code — done, you're in")
                }

                Spacer(Modifier.height(16.dp))
                GlassChip(
                    "Get a new code",
                    selected = false,
                    onClick = {
                        code = null
                        error = null
                        scope.launch { prefs.clearPairing() }
                    },
                    modifier = Modifier
                )
                Spacer(Modifier.height(10.dp))
            }

            // ---- live status pill ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                status.startsWith("Linked") -> MaterialTheme.colorScheme.primary
                                busy -> MaterialTheme.colorScheme.primary
                                else -> Color.White.copy(alpha = 0.35f)
                            }
                        )
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    status,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.6f)
                )
            }

            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(28.dp))
            Text(
                "made by orubus",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f)
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun Instruction(text: String) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.55f))
        )
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, color = Color.White.copy(alpha = 0.82f))
    }
}


/**
 * One tap, then we keep working: spinner stays up while the engine warms
 * and the transport shakes hands, transport-level failures auto-retry for
 * up to 90s, real failures surface instantly.
 */
private fun requestWithRetry(
    scope: kotlinx.coroutines.CoroutineScope,
    prefs: ExwaPrefs,
    country: Country,
    national: String,
    onResult: (String?, String?, Boolean) -> Unit
) {
    scope.launch {
        onResult(null, null, true)
        val full = "+${country.dial}${national}"
        val deadline = System.currentTimeMillis() + 90_000
        var lastError = ""
        while (System.currentTimeMillis() < deadline) {
            try {
                // wait for the core to answer (not the transport!)
                var waited = 0
                while (!engineAlive() && waited < 30_000) {
                    delay(300)
                    waited += 300
                }
                if (!engineAlive()) {
                    lastError = "Engine starting"
                    delay(2_500)
                    continue
                }
                val res = withContext(Dispatchers.IO) { pairRequest(full) }
                if (res.optBoolean("ok")) {
                    val c = res.optJSONObject("result")?.optString("code")
                    if (!c.isNullOrBlank()) {
                        prefs.setPairing(full, c)
                        onResult(c, null, false)
                        return@launch
                    }
                } else {
                    lastError = res.optString("error", "")
                    if (!retryable(lastError)) {
                        onResult(null, shortError(lastError), false)
                        return@launch
                    }
                }
            } catch (t: Throwable) {
                lastError = t.message ?: ""
                if (!retryable(lastError)) {
                    onResult(null, shortError(lastError), false)
                    return@launch
                }
            }
            delay(2_500)
        }
        onResult(null, "Timed out", false)
    }
}

/**
 * Request a real linking code. Primary path: the live core socket.
 * Fallback: direct JNI into the core. BOTH paths block; callers keep this
 * off the main thread.
 */
private suspend fun pairRequest(phone: String): JSONObject = withContext(Dispatchers.IO) {
    try {
        CoreBus.request("pair.request", JSONObject().put("phone", phone))
    } catch (t: Throwable) {
        runCatching {
            val res = ExwaCore.request(
                JSONObject()
                    .put("id", "ui-pair")
                    .put("method", "pair.request")
                    .put("params", JSONObject().put("phone", phone))
                    .toString()
            )
            JSONObject(res)
        }.getOrElse { throw t }
    }
}

// ---------------------------------------------------------------------------
//  country picker — full screen, glass header
// ---------------------------------------------------------------------------

/** Full-screen country dial code picker — search + alphabetized list. */
@Composable
fun CountryPickerScreen(onPick: (Country) -> Unit, onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val results = remember(query) { CountryData.search(query) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "back",
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .clickable(onClick = onBack)
                    .padding(10.dp),
                tint = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "Country",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search", fontSize = 15.sp) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(ExwaGlass.radiusChip),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(results) { c ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(c) }
                        .padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        c.name,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "+${c.dial}",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** cheap luminance check for choosing flow palettes */
private fun Color.luminant(): Boolean =
    0.2126f * red + 0.7152f * green + 0.0722f * blue > 0.5f
