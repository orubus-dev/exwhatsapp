package app.orubus.exwa.ui.screens

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// ---------------------------------------------------------------------------
//  the exwa login palette — monochrome + one accent, Discord-referenced
// ---------------------------------------------------------------------------

/** near-black ink — the top half of the canvas */
private val Ink = Color(0xFF0A0B0D)
/** paper white — the bottom half of the canvas */
private val Paper = Color(0xFFFFFFFF)
/** the single accent — Discord blurple, no random colors */
private val Blurple = Color(0xFF5865F2)
private val BlurpleDeep = Color(0xFF4752C4)
private val Muted = Color(0xFF6C7280)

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
 * that can only come up after linking.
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
//  PairScreen — full screen, monochrome + blurple, wavy demarcation
// ---------------------------------------------------------------------------

/**
 * Login, WhatsApp-style — full screen duotone: ink-black top half holding
 * the brand + the country bar, paper-white bottom half holding the number
 * field, the accent CTA and the linking code. The two halves meet in a
 * wavy demarcation traced with the accent. No glass, no shaders here —
 * the login must be instant and unshakeable on every device; the Orubus
 * liquid glass lives in the app behind the login.
 */
@Composable
fun PairScreen(prefs: ExwaPrefs) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val ctx = LocalContext.current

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
    //  the duotone canvas
    // ------------------------------------------------------------------
    Box(
        Modifier
            .fillMaxSize()
            .background(Paper)
            .imePadding()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            // ═══════════════ INK HALF ═══════════════
            Box(
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        // wavy demarcation — the ink half bleeds into the
                        // paper half across two gentle humps, traced once
                        // with the accent. Static: zero per-frame cost.
                        val w = size.width
                        val h = size.height
                        val base = h - 66.dp.toPx()
                        val amp = 20.dp.toPx()
                        val wave = Path().apply {
                            moveTo(0f, 0f)
                            lineTo(0f, base)
                            cubicTo(w * 0.16f, base - amp * 1.1f, w * 0.34f, base + amp * 1.25f, w * 0.52f, base + amp * 0.1f)
                            cubicTo(w * 0.70f, base - amp * 0.95f, w * 0.84f, base + amp * 0.9f, w, base - amp * 0.45f)
                            lineTo(w, 0f)
                            close()
                        }
                        drawPath(wave, Ink)
                        val edge = Path().apply {
                            moveTo(0f, base)
                            cubicTo(w * 0.16f, base - amp * 1.1f, w * 0.34f, base + amp * 1.25f, w * 0.52f, base + amp * 0.1f)
                            cubicTo(w * 0.70f, base - amp * 0.95f, w * 0.84f, base + amp * 0.9f, w, base - amp * 0.45f)
                        }
                        drawPath(edge, Blurple, style = Stroke(width = 2.5.dp.toPx()))
                    }
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 132.dp) // clears the highest wave crest
                ) {
                    Spacer(Modifier.height(24.dp))

                    // ---- brand row ----
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_wa_mono),
                            contentDescription = "exwa",
                            modifier = Modifier.size(32.dp)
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
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .clickable { }
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                "Login",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    }

                    Spacer(Modifier.height(42.dp))

                    // ---- title ----
                    Text(
                        "Link your WhatsApp",
                        fontSize = 33.sp,
                        lineHeight = 38.sp,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Type your number, paste the code in WhatsApp. Pairing keeps running while you switch apps — come back and you're in.",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = Color.White.copy(alpha = 0.68f),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(32.dp))

                    // ---- country bar (lives in the ink half) ----
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.07f))
                            .border(1.5.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
                            .clickable { showPicker = true }
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Country",
                            fontSize = 14.sp,
                            color = Color.White.copy(alpha = 0.62f)
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            "${country.iso}  +${country.dial}",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Filled.ExpandMore,
                            contentDescription = "pick country",
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // ═══════════════ PAPER HALF ═══════════════
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .navigationBarsPadding()
            ) {
                Spacer(Modifier.height(40.dp)) // clears the deepest wave dip

                if (code == null) {
                    // ---- phone number field — ink border, impossible to miss
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                // neo-brutalist hard shadow
                                drawRoundRect(
                                    color = Ink,
                                    topLeft = Offset(4.dp.toPx(), 6.dp.toPx()),
                                    size = size,
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx())
                                )
                            }
                            .background(Paper, RoundedCornerShape(18.dp))
                            .border(2.dp, Ink, RoundedCornerShape(18.dp))
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "+${country.dial}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Ink.copy(alpha = 0.85f)
                        )
                        Spacer(Modifier.width(12.dp))
                        BasicTextField(
                            value = national,
                            onValueChange = { national = it.filter { c -> c.isDigit() }.take(15) },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink
                            ),
                            cursorBrush = SolidColor(Blurple),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            decorationBox = { inner ->
                                Box(Modifier.padding(vertical = 16.dp)) {
                                    if (national.isEmpty()) {
                                        Text(
                                            "phone number",
                                            fontSize = 16.sp,
                                            color = Color(0xFF9CA3AF)
                                        )
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(Modifier.height(20.dp))

                    // ---- CTA — blurple, ink border, hard shadow ----
                    val ctaShape = RoundedCornerShape(16.dp)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawRoundRect(
                                    color = Ink,
                                    topLeft = Offset(4.dp.toPx(), 6.dp.toPx()),
                                    size = size,
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx())
                                )
                            }
                            .background(if (national.length >= 7 && !busy) Blurple else Blurple.copy(alpha = 0.45f), ctaShape)
                            .border(2.dp, Ink, ctaShape)
                            .clip(ctaShape)
                            .clickable(enabled = national.length >= 7 && !busy) {
                                requestWithRetry(scope, prefs, country, national) { c, e, b ->
                                    if (c != null) code = c
                                    if (e != null) error = e
                                    busy = b
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.4.dp,
                                color = Color.White
                            )
                        } else {
                            Text(
                                "Get linking code",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (national.length >= 7) Color.White else Color.White.copy(alpha = 0.75f)
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        "WhatsApp sends the code — nothing leaves your phone until then.",
                        fontSize = 12.sp,
                        color = Muted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                } else {
                    // ---- the code ----
                    Text(
                        "YOUR LINKING CODE",
                        fontSize = 12.sp,
                        letterSpacing = 2.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Muted
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            code!!.chunked(4).joinToString("-"),
                            fontSize = 36.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.Center,
                            color = Ink,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(14.dp))
                        Box(
                            Modifier
                                .size(54.dp)
                                .drawBehind {
                                    drawCircle(
                                        color = Ink,
                                        radius = size.minDimension / 2f,
                                        center = center + Offset(3.dp.toPx(), 4.dp.toPx())
                                    )
                                }
                                .background(Blurple, CircleShape)
                                .border(2.dp, Ink, CircleShape)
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
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (copied) "Copied — paste it in WhatsApp"
                        else "expires in ${secondsLeft / 60}m ${secondsLeft % 60}s",
                        fontSize = 12.sp,
                        color = Muted,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(20.dp))

                    // ---- instructions card ----
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(Paper, RoundedCornerShape(18.dp))
                            .border(2.dp, Ink, RoundedCornerShape(18.dp))
                            .padding(18.dp)
                    ) {
                        Text(
                            "In WhatsApp",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Ink
                        )
                        Spacer(Modifier.height(10.dp))
                        Instruction("Open WhatsApp on your phone")
                        Instruction("Settings → Linked devices")
                        Instruction("Link a device → Link with phone number instead")
                        Instruction("Paste the code — done, you're in")
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Get a new code",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Blurple,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                code = null
                                error = null
                                scope.launch { prefs.clearPairing() }
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                }

                // ---- live status pill ----
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    status.startsWith("Linked") -> Blurple
                                    busy -> Blurple
                                    else -> Color(0xFFB9BFCC)
                                }
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        status,
                        fontSize = 12.sp,
                        color = Muted
                    )
                }

                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 13.sp, color = Color(0xFFD83C3E), fontWeight = FontWeight.SemiBold)
                }

                Spacer(Modifier.height(30.dp))
                Text(
                    "made by orubus",
                    fontSize = 12.sp,
                    color = Muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun Instruction(text: String) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(Blurple)
        )
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, color = Ink.copy(alpha = 0.78f))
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
//  country picker — full screen paper sheet, search + alphabet sections
// ---------------------------------------------------------------------------

/** Full-screen country dial code picker — search + alphabetized sections. */
@Composable
fun CountryPickerScreen(onPick: (Country) -> Unit, onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val results = remember(query) { CountryData.search(query) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // header
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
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
                tint = Ink
            )
            Text(
                "Select country",
                fontSize = 18.sp,
                fontWeight = FontWeight.Black,
                color = Ink
            )
        }

        // search — ink border, brutalist
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .background(Paper, RoundedCornerShape(16.dp))
                .border(2.dp, Ink, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                tint = Ink.copy(alpha = 0.55f),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        "Search country or code",
                        fontSize = 15.sp,
                        color = Color(0xFF9CA3AF)
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 15.sp, color = Ink, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(Blurple),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "clear search",
                    tint = Ink.copy(alpha = 0.5f),
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable { query = "" }
                        .padding(2.dp)
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(results, key = { _, c -> c.iso }) { idx, c ->
                val showHeader = idx == 0 ||
                    results[idx - 1].name.firstOrNull()?.uppercaseChar() != c.name.firstOrNull()?.uppercaseChar()
                if (showHeader) {
                    Text(
                        c.name.firstOrNull()?.uppercase() ?: "#",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = Blurple,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(c) }
                        .padding(horizontal = 24.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        c.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Ink,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "+${c.dial}",
                        fontSize = 14.sp,
                        color = Muted
                    )
                    Spacer(Modifier.width(10.dp))
                    if (c.iso == "NG") {
                        // keep the home market discoverable
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Blurple.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("fast", fontSize = 10.sp, color = BlurpleDeep, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (idx != results.lastIndex) {
                    Box(
                        Modifier
                            .padding(horizontal = 24.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(Ink.copy(alpha = 0.06f))
                    )
                }
            }
        }
    }
}
