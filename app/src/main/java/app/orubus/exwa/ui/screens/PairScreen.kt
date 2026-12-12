package app.orubus.exwa.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.res.painterResource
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
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.GlassButton
import app.orubus.exwa.glass.glassPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Honest, one-word error copy — premium lowkey. */
private fun shortError(raw: String): String = when {
    raw.contains("core socket", true) -> "Warming up"
    raw.contains("Offline", true) -> "Offline"
    raw.contains("engine", true) -> "Warming up"
    raw.contains("Timed out", true) || raw.contains("timeout", true) -> "Timed out"
    raw.contains("refused", true) || raw.contains("not-authorized", true) -> "Code refused"
    raw.contains("rate-overlimit", true) || raw.contains("Wait", true) -> "Slow down"
    raw.contains("Bad number", true) -> "Bad number"
    raw.contains("Closed", true) -> "Reconnecting"
    else -> "Try again"
}

/**
 * Login, WhatsApp-style: pick your country, type your number (no country
 * code), get a code, paste it into WhatsApp "Link a device". Linked.
 */
@Composable
fun PairScreen(prefs: ExwaPrefs) {
    val scope = rememberCoroutineScope()
    var showPicker by remember { mutableStateOf(false) }
    var country by remember { mutableStateOf(CountryData.byIso("NG") ?: CountryData.all.first()) }
    var national by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableStateOf(0) }

    val savedIso by prefs.countryIso.collectAsStateWithLifecycle(initialValue = "NG")
    LaunchedEffect(savedIso) {
        CountryData.byIso(savedIso)?.let { country = it }
    }

    LaunchedEffect(code) {
        if (code != null) {
            secondsLeft = 120
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft -= 1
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

    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .fillMaxWidth()
                .glassPanel(RoundedCornerShape(ExwaGlass.radiusSheet), dark = true, intensity = 1.1f)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.logo_full),
                contentDescription = "exwa",
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Link your WhatsApp",
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(22.dp))

            if (code == null) {
                // country chip + national number, iOS-WhatsApp style
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(ExwaGlass.radiusChip))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { showPicker = true }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${country.iso} +${country.dial}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Icon(
                            Icons.Filled.ArrowDropDown,
                            contentDescription = "pick country",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    OutlinedTextField(
                        value = national,
                        onValueChange = { national = it.filter { c -> c.isDigit() }.take(15) },
                        placeholder = { Text("phone number", fontSize = 15.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        shape = RoundedCornerShape(ExwaGlass.radiusChip),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(16.dp))
                GlassButton(
                    label = if (busy) "One moment" else "Get linking code",
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            val full = "+${country.dial}${national}"
                            try {
                                val res = pairRequest(full)
                                if (res.optBoolean("ok")) {
                                    code = res.optJSONObject("result")?.optString("code")
                                } else {
                                    error = shortError(res.optString("error", ""))
                                }
                            } catch (t: Throwable) {
                                error = shortError(t.message ?: "")
                            }
                            busy = false
                        }
                    },
                    enabled = national.length >= 7 && !busy
                )
            } else {
                Text(
                    "Your code",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    code!!.chunked(4).joinToString("-"),
                    fontSize = 32.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "WhatsApp → Settings → Linked devices → Link a device → Link with phone number instead",
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "${secondsLeft}s",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Entered it? You're done.",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            error?.let {
                Spacer(Modifier.height(10.dp))
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    // watch for a successful link
    LaunchedEffect(Unit) {
        CoreBus.events.collect { ev ->
            if (ev.optString("event") == "pair.linked") {
                prefs.setLinked(true, "+${country.dial}${national}")
            }
        }
    }
}

/**
 * Request a real linking code. Primary path: the live core socket.
 * Fallback: direct JNI into the core — the engine may still be warming up
 * when the socket hasn't attached yet, but the core answers either way.
 */
private suspend fun pairRequest(phone: String): JSONObject {
    return try {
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
