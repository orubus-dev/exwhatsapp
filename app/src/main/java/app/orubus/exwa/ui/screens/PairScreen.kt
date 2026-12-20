package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import app.orubus.exwa.Accounts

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.R
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Country
import app.orubus.exwa.data.CountryData
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.engine.PairRelay
import app.orubus.exwa.ui.components.flowingWave
import app.orubus.exwa.ui.components.rememberWavePhase
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.onInk
import app.orubus.exwa.ui.theme.onPaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

// ---------------------------------------------------------------------------
//  the exwa login palette — monochrome + one accent, Discord-referenced
// ---------------------------------------------------------------------------

/** near-black ink — the top half of the canvas */
private val Ink = Color(0xFF0A0B0D)
/** paper white — the bottom half of the canvas */
private val Paper = Color(0xFFFFFFFF)
private val Muted = Color(0xFF6C7280)

// ---------------------------------------------------------------------------
//  honest, one-line status copy
// ---------------------------------------------------------------------------

/**
 * v0.2.5.1 — org.json's optString() renders a JSON null as the literal text
 * "null", which this screen once displayed as the pairing code. Every string
 * read out of a relay response goes through this filter first.
 */
private fun relStr(raw: String?): String? =
    raw?.takeIf { it.isNotBlank() && it != "null" && it != "NULL" }

/**
 * v0.2.5.2 — the old fallback was a bare "Try again", which read like the
 * app blaming the user. Every relay failure class now says what actually
 * happened and what to do next; unknown failures get the honest catch-all.
 */
private fun shortError(raw: String): String = when {
    raw.contains("rate-limit", true) || raw.contains("rate-overlimit", true) || raw.contains("rate limiting", true) ->
        "WhatsApp is rate-limiting pairing — wait a few minutes, then get a new code"
    raw.contains("not registered on WhatsApp", true) || raw.contains("not-registered", true) || raw.contains("bad-request", true) -> "That number is not on WhatsApp"
    raw.contains("core socket", true) -> "Engine starting"
    raw.contains("invalid channel", true) -> "Invalid pairing response. Wait a moment, then try again."
    raw.contains("Relay update required", true) -> "Secure linking is temporarily unavailable. Try again shortly."
    raw.contains("already in progress", true) -> "A link is active. Return to the original device or wait for it to expire."
    raw.contains("History storage failed", true) -> "Could not save history. Please try linking again."
    raw.contains("not running", true) -> "Engine starting"
    raw.contains("not permitted", true) -> "Engine starting"
    raw.contains("offline", true) -> "Reaching the relay"
    raw.contains("Timed out", true) || raw.contains("timeout", true) -> "Timed out"
    raw.contains("bad handoff", true) || raw.contains("wrong code", true) -> "Handoff refused"
    raw.contains("already claimed", true) -> "Session already claimed"
    raw.contains("Bad number", true) || raw.contains("bad phone", true) -> "Bad number"
    raw.contains("expired", true) -> "Pairing window expired"
    raw.contains("did not issue", true) -> "WhatsApp didn't issue a code — tap to try again"
    raw.contains("dropped", true) || raw.contains("terminated", true) || raw.contains("connection closed", true) ->
        "The channel to WhatsApp dropped — tap to reopen it"
    raw.contains("conflict", true) -> "WhatsApp says another session is pairing — wait a moment, then retry"
    raw.contains("logged out", true) -> "WhatsApp logged this device out — pair again"
    raw.contains("stream", true) || raw.contains("precondition", true) || raw.contains("unavailable", true) ||
        raw.contains("internal", true) -> "WhatsApp hiccupped — tap to try again"
    else -> "Connection hiccup — tap to try again"
}

/**
 * TRUE dead ends end the spinner immediately: rate limits (retrying widens
 * the cooldown), numbers that are not on WhatsApp, and logged-out devices.
 * Every other channel failure is transient — the app reopens the channel
 * silently instead of throwing an error at the user.
 */
private fun pairingErrorIsTerminal(raw: String): Boolean = when {
    raw.contains("rate", true) || raw.contains("overlimit", true) -> true
    raw.contains("not registered", true) || raw.contains("not-registered", true) || raw.contains("bad-request", true) -> true
    raw.contains("History storage failed", true) -> true
    raw.contains("logged out", true) -> true
    else -> false
}

/**
 * TRUE engine readiness — the core ANSWERS, through the socket.
 *
 * The socket is the ONLY path: the UI process never touches the native
 * library (it runs in its own :engine process — a native crash there must
 * never take the app down). If the socket is down, the engine is starting
 * or dead, and the UI says exactly that while the service self-heals.
 */
private suspend fun engineAlive(): Boolean {
    return runCatching {
        withContext(Dispatchers.IO) {
            // a hung engine socket used to freeze this loop forever — bound it
            withTimeoutOrNull(4_000) { CoreBus.request("ping").optBoolean("ok", true) } ?: false
        }
    }.getOrDefault(false)
}

/**
 * Full ping snapshot: transport + registration for the status pill.
 * Socket only — null when the engine is unreachable.
 */
private val claimLock=kotlinx.coroutines.sync.Mutex()

private suspend fun pingSnapshot(): JSONObject? {
    return runCatching {
        withContext(Dispatchers.IO) {
            // same bound — a stuck engine must never freeze the status pill
            withTimeoutOrNull(4_000) { CoreBus.request("ping") }
        }
    }.getOrNull()
}

// ---------------------------------------------------------------------------
//  PairScreen — full screen, monochrome + accent, flowing wave
// ---------------------------------------------------------------------------

/**
 * Login, WhatsApp-style — full screen duotone: ink-black top half holding
 * the brand, the title and the country bar; paper-white bottom half holding
 * the number field, the accent CTA and the linking code. The halves meet in
 * a flowing, never-static wave traced with the accent. No glass, no shaders
 * here — the login must be instant and unshakeable on every device.
 */
@Composable
fun PairScreen(prefs: ExwaPrefs,repairNumber:String="",leaveRepair:()->Unit={}) {
    val repairing=repairNumber.isNotBlank()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    androidx.compose.runtime.DisposableEffect(ctx) {
        val host=ctx as? app.orubus.exwa.MainActivity
        host?.securePrivateChat(true)
        onDispose {host?.securePrivateChat(false)}
    }

    var availability by remember { mutableStateOf<PairRelay.Availability?>(null) }
    var probe by remember { mutableStateOf(0) }
    val localReady = availability?.let { it == PairRelay.Availability.READY }
    LaunchedEffect(probe) {
        while (isActive) {
            availability = PairRelay.readiness()
            delay(if (availability == PairRelay.Availability.READY) 30_000 else 10_000)
        }
    }
    var showPicker by remember { mutableStateOf(false) }
    var country by remember { mutableStateOf(CountryData.byIso("NG") ?: CountryData.all.first()) }
    var national by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Starting engine") }
    var copied by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableStateOf(0) }
    // the relay channel — the WhatsApp connection lives on the server, so the
    // app may be closed at any point; sid+pin survive in prefs and the poll
    // resumes on relaunch
    var relaySid by remember { mutableStateOf<String?>(null) }
    var relayPin by remember { mutableStateOf<String?>(null) }
    var showHandoff by remember { mutableStateOf(false) }
    var handoffInput by remember { mutableStateOf("") }
    // v0.2.5.3 — the message-history download is a real, visible thing: the
    // relay reports 0-100 while it captures the chats, and the top of the
    // screen carries a progress bar for it. -1 = no sync in flight.
    var syncProgress by remember { mutableIntStateOf(-1) }
    // v0.2.5.4 — when the current "Opening the channel…" effort started, so
    // the pill can be honest when WhatsApp is simply slow instead of sitting
    // silent for a minute looking frozen.
    var openingSince by remember { mutableStateOf(0L) }

    /**
     * v0.2.5.4 — the digits that actually travel to the relay. WhatsApp
     * refuses the pairing IQ when the number is malformed, and two shapes
     * read as "that number is not on WhatsApp" for a perfectly real one:
     * the local trunk zero (Nigerians type 0809… — the dial code must NOT
     * be glued onto it, the 0 has to go), and a pasted full international
     * number (the dial code must not be glued on twice). This is the ONLY
     * place the number is assembled.
     */
    fun normalizedDigits(): String {
        if(repairing) return repairNumber
        val dial = country.dial.filter { it.isDigit() }
        var raw = national.filter { it.isDigit() }
        if (raw.startsWith("00")) raw = raw.drop(2)
        if (raw.length > dial.length && raw.startsWith(dial)) return raw
        raw = raw.dropWhile { it == '0' }
        return dial + raw
    }

    /** Display a code the relay issued and remember it across relaunches. */
    fun showCode(c: String, expiresAt: Long = 0L) {
        // never display or persist a null-string relay artifact
        val c = relStr(c) ?: return
        code = c
        busy = false
        error = null
        secondsLeft = if (expiresAt > 0L) {
            ((expiresAt - System.currentTimeMillis()) / 1000L).toInt().coerceIn(10, 600)
        } else 90
        val full = "+${normalizedDigits()}"
        scope.launch { prefs.setPairing(full, c) }
    }

    /**
     * WhatsApp accepted — claim the finished session (one-time, pin-guarded)
     * and hand it to the engine. The engine adopts the keys, reconnects, and
     * the user lands in their chats.
     */
    suspend fun importTransfer(sid: String, pin: String, full: String?): Boolean {
        busy = true
        syncProgress = -1
        status = "WhatsApp accepted the link — importing chat history…"
        if (pingSnapshot()?.optBoolean("ok") != true) {
            ExEngineService.start(ctx)
            status = "Waiting for the on-device engine…"
            return false
        }
        code = null
        val res = runCatching { PairRelay.claim(sid, pin) }.getOrElse {
            error = "Connection interrupted. Waiting to retry…"
            status = "Connection interrupted — retrying session claim…"
            return false
        }
        error = null
        val http = res.optInt("httpCode", 0)
        if(res.optBoolean("keyUnavailable")) {
            status="Unlock this device to resume secure import."
            return false
        }
        if (http == 409 || http in 500..599) {
            status = if (http == 409) "WhatsApp is still preparing the session…" else "Transfer interrupted. Retrying…"
            return false
        }
        if (!res.optBoolean("ok")) {
            busy = false
            error = when (http) {
                403 -> "Handoff refused — wrong code"
                410 -> "This transfer can’t be resumed here. Check Linked devices in WhatsApp and start a fresh link for this account."
                else -> shortError(res.optString("error", "claim failed"))
            }
            relaySid = null
            relayPin = null
            prefs.clearPairing()
            status = "Session not claimed"
            return true
        }
        val creds = res.optJSONObject("creds")
        if (creds == null) {
            busy = false
            relaySid = null
            relayPin = null
            prefs.clearPairing()
            error = "Session came back malformed"
            return true
        }
        val previousNumber=repairNumber.ifEmpty { prefs.phone.first().filter { it in '0'..'9' } }
        val verified=creds.optJSONObject("me")?.optString("id").orEmpty().substringBefore('@')
            .substringBefore(':').substringBefore('.')
        val requested=full.orEmpty().removePrefix("+")
        if(verified.length !in 7..15 || verified.any{it !in '0'..'9'} ||
            (requested.isNotEmpty() && requested!=verified) || (previousNumber.isNotBlank() && previousNumber!=verified) || withContext(Dispatchers.IO){Accounts.existing(ctx,verified)}!=null) {
            busy=false
            PairRelay.finish(sid,pin)
            error="This link doesn’t match this account. Remove only the new link in WhatsApp."
            status="Import stopped"
            prefs.clearPairing()
            relaySid=null
            relayPin=null
            return true
        }
        // The relay hands off credentials AND the message history it captured
        // while the channel was open. The core imports the batches straight
        // into its SQLite store. The response reports partial transfers.
        res.optJSONObject("history")?.let { creds.put("history", it) }
        // the engine is the only writer of the core store — hand the session over
        val imp = runCatching {
            withContext(Dispatchers.IO) {
                CoreBus.request("pair.import_creds", JSONObject().put("creds", creds))
            }
        }.getOrNull()
        if (imp == null || !imp.optBoolean("ok")) {
            if(imp==null || imp.optString("error")=="Could not pause the old connection") {
                val current=runCatching {CoreBus.request("pair.status").getJSONObject("result")}.getOrNull()
                if(current?.optBoolean("registered")==true && !current.optBoolean("needsRepair") &&
                    current.optString("phone")==creds.optJSONObject("me")?.optString("id")){
                    PairRelay.finish(sid,pin)
                    prefs.completeLink("+$verified","Linked. Check your history after sync.",
                        res.optJSONObject("history")?.optJSONObject("phoneAliases")?.toString() ?: "{}")
                    if(repairing)leaveRepair()
                    return true
                }
                status="Restoring the interrupted transfer…"
                return false
            }
            PairRelay.finish(sid,pin)
            busy = false
            error = "The engine could not adopt the session" +
                (imp?.optString("error")?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "")
            relaySid = null
            relayPin = null
            prefs.clearPairing()
            status = "Import failed. Remove this linked device in WhatsApp before trying again."
            return true
        }
        busy = false
        code = null
        relaySid = null
        relayPin = null
        val result = imp.getJSONObject("result")
        val digits = result.optString("jid").substringBefore('@').substringBefore(':').substringBefore('.')
        val hc = result.optInt("historyChats")
        val hm = result.optInt("historyMessages")
        val history = res.optJSONObject("history")
        val partial = history?.optBoolean("partial") == true ||
            hm < (history?.optJSONArray("messages")?.length() ?: 0)
        val summary = when {
            partial -> "Partial sync • $hm messages imported. Some history could not be transferred."
            hm == 0 -> "No messages were imported. Check your linked devices and keep your main phone online."
            else -> "Imported $hm message records and $hc chat records. Repeated IDs count once in local storage."
        }
        PairRelay.finish(sid,pin)
        prefs.completeLink(if (digits.isBlank()) full.orEmpty() else "+$digits", summary,
            history?.optJSONObject("phoneAliases")?.toString() ?: "{}")
        if(repairing) leaveRepair()
        return true
    }

    suspend fun claimAndImport(sid:String,pin:String,full:String?):Boolean {
        if(!claimLock.tryLock())return false
        try {
            if(relaySid!=sid || (!repairing && prefs.linked.first()))return true
            return importTransfer(sid,pin,full)
        } finally {claimLock.unlock()}
    }

    /**
     * Watch the server-held channel until WhatsApp accepts the link.
     *
     * v0.2.5.2 — the two rules the old loop broke:
     *  · the button spinner runs from the tap until a code is on screen OR a
     *    real error lands — never a dead gap in between (that gap is what
     *    made users re-click "Get linking code" and rate-limit their account);
     *  · transient channel deaths are reopened silently (depth-bounded), so
     *    the user sees ONE continuous effort instead of a wall of errors.
     */
    suspend fun relayPoll(sid: String, pin: String, full: String, depth: Int = 0) {
        while (kotlin.coroutines.coroutineContext.isActive) {
            delay(3_000)
            if (relaySid != sid) return
            val st = runCatching { PairRelay.state(sid) }.getOrNull()
            if (st == null) {
                status = "Waiting for a connection to the relay…"
                continue
            }
            if (relaySid != sid) return
            if (!st.optBoolean("ok")) {
                status = "Waiting for the relay to reconnect…"
                continue
            }
            when (st.optString("phase")) {
                "issuing", "waiting", "syncing" -> {
                    // spinner rule: busy is NOT cleared here — showCode (a real
                    // code on screen) or a terminal state below owns that. The
                    // old loop spun the spinner down the moment the channel
                    // said "issuing", leaving nothing on screen to wait for.
                    val c = relStr(st.optString("code"))
                    // A missing code can mean WhatsApp is restarting the accepted
                    // socket. Keep polling until the server confirms the outcome.
                    if (st.optString("phase") == "waiting" && c == null) {
                        secondsLeft = 0
                        if (code == null && st.optBoolean("codeExpired")) {
                            busy = false
                            error = "Code expired. If you already entered it, wait here for confirmation."
                        }
                        status = "Checking whether WhatsApp accepted the link…"
                        continue
                    }
                    if (st.optString("phase") == "issuing" && c == null) {
                        code = null
                        busy = true
                    }
                    if (c != null && c != code) showCode(c, st.optLong("expiresAt"))
                    if (st.optString("phase") == "syncing") {
                        busy = true
                        code = null
                    }
                    val prog = st.optInt("historyProgress", 0).coerceIn(0, 100)
                    // the top progress bar lives while the history download is
                    // real: determinate once WhatsApp reports a percentage,
                    // indeterminate while the stream is warming up
                    syncProgress = if (st.optString("phase") == "syncing") prog else -1
                    status = when (st.optString("phase")) {
                        "syncing" -> if (prog in 1..99)
                            "WhatsApp linked — syncing your messages… $prog%"
                        else "WhatsApp linked — receiving your message history…"
                        else -> if (!c.isNullOrBlank())
                            "Channel alive on the server — enter the code in WhatsApp (safe to leave the app)"
                        else {
                            // v0.2.5.4 — an opening that outlives ~20s says so,
                            // instead of one frozen line for a whole minute
                            val waitedS = ((System.currentTimeMillis() - openingSince) / 1000L).toInt()
                            if (openingSince > 0L && waitedS > 20)
                                "Still opening the channel — WhatsApp is slow right now (${waitedS}s)…"
                            else "Opening the channel…"
                        }
                    }
                    // the sync window is not a countdown — keep the TTL ring
                    // for the pairing code itself
                    if (st.optString("phase") != "syncing") {
                        st.optLong("expiresAt", 0L).takeIf { it > 0L }?.let {
                            secondsLeft = ((it - System.currentTimeMillis()) / 1000L).toInt().coerceIn(0, 600)
                        }
                    }
                }
                "claiming" -> {busy=true;code=null;status="Preparing your secure transfer…"}
                "linked","claimed" -> {
                    if (claimAndImport(sid, pin, full)) return
                }
                "failed", "expired", "canceled", "new", "complete", "unavailable" -> {
                    val phaseNow = st.optString("phase")
                    val rawErr = (st.optString("error") + " " + st.optString("pairError")).trim()
                    // "new" = the DO was evicted before the channel opened;
                    // both it and plain "failed" get a silent reopen while the
                    // spinner keeps running. Rate limits / unregistered numbers
                    // / logged-out devices surface immediately. The reopen needs
                    // a number: the caller's, or the one the relay still holds.
                    val reopenDigits = full.removePrefix("+").ifBlank { st.optString("phone", "") }
                    val recoverable = (phaseNow == "failed" || phaseNow == "new") &&
                        depth < 2 && reopenDigits.length >= 7 && !pairingErrorIsTerminal(rawErr)
                    if (recoverable) {
                        status = "The channel dropped — reopening it…"
                        val again = runCatching { PairRelay.start(reopenDigits) }.getOrNull()
                        val nsid = again?.optString("sid").orEmpty()
                        if (again != null && again.optBoolean("ok") && nsid.isNotBlank()) {
                            val npin = again.optString("pin")
                            relaySid = nsid
                            relayPin = npin
                            prefs.setPairRelay(nsid, npin)
                            relStr(again.optString("code"))?.let { showCode(it) }
                            relayPoll(nsid, npin, full, depth + 1)
                            return
                        }
                        // Stop here instead of re-opening a failed channel on every poll.
                    }
                    busy = false
                    syncProgress = -1
                    error = when (phaseNow) {
                        "unavailable" -> "Secure linking is temporarily unavailable. Try again shortly."
                        "expired" -> "Pairing window expired — get a new code"
                        "canceled" -> "Channel canceled"
                        "complete" -> "Transfer finished. Check your linked accounts."
                        else -> shortError(rawErr)
                    }
                    status = "Channel closed"
                    relaySid = null
                    relayPin = null
                    code = null
                    prefs.clearPairing()
                    return
                }
            }
        }
    }

    /**
     * Open the relay channel and show the code it issues. THE fix for the
     * two WhatsApp errors ("wrong code" / "couldn't connect"): the companion
     * connection is on exwa.pages.dev, not in this app — leaving the app to
     * paste the code can no longer kill the handshake.
     */
    fun beginPairing() {
        if (busy || localReady != true) return
        val previous = relaySid
        error = null
        val digits = normalizedDigits()
        // v0.2.5.4 — refuse impossible numbers locally instead of burning a
        // WhatsApp IQ on them (the relay's 7-15 gate, enforced before travel)
        if (digits.length < 8 || digits.length > 15) {
            error = "That number doesn't look right for +${country.dial} — use the full number without the leading 0"
            status = "Check the number"
            return
        }
        busy = true
        status = "Opening the channel…"
        openingSince = System.currentTimeMillis()
        val full = "+$digits"
        scope.launch {
            val previousNumber=repairNumber.ifEmpty { prefs.phone.first().filter { it in '0'..'9' } }
            if(previousNumber.isNotBlank() && previousNumber!=digits) {
                busy=false
                error="This account has saved chats. Tap Accounts above, then Add account for a different number."
                status="Check the number"
                return@launch
            }
            val other=withContext(Dispatchers.IO){Accounts.existing(ctx,digits)}
            if(other!=null){
                busy=false
                status="Switch accounts"
                error="This number belongs to account "+other.number+". Tap Accounts to switch."
                return@launch
            }
            if (previous != null) {
                relaySid = null
                relayPin = null
                prefs.clearPairing()
                PairRelay.cancel(previous)
            }
            // v0.2.5.2 — transport retry: one flaky moment on the relay or a
            // half-second data drop must not land as an error. The spinner
            // keeps running until the channel is real or the retries are
            // spent — the error and the stopped spinner always land together.
            var res: JSONObject? = null
            for (attempt in 0 until 3) {
                if (attempt > 0) delay(1_500)
                val r = runCatching { PairRelay.start(digits) }
                val jr = r.getOrNull()
                if (jr == null) {
                    continue
                }
                res = jr
                if (jr.optBoolean("ok")) break
                val errTxt = jr.optString("error", "")
                // definite refusals (bad number, rate limit) are terminal —
                // surface them now; 5xx-style bodies get one more try
                val refused = jr.optInt("httpCode") in 400..499 || jr.optString("phase") == "busy" || errTxt.contains("bad phone", true) ||
                    errTxt.contains("rate", true) ||
                    errTxt.contains("not registered", true)
                if (refused) break
            }
            val start = res
            if (start == null || !start.optBoolean("ok")) {
                busy = false
                error = if (start == null)
                    "Couldn't reach the relay. Check your connection and try again."
                else
                    shortError(start.optString("error", "relay refused"))
                probe++
                status = "Channel not opened"
                return@launch
            }
            val sid = start.optString("sid")
            val pin = start.optString("pin")
            if (sid.isBlank()) {
                busy = false
                error = "Relay gave no channel id"
                return@launch
            }
            relaySid = sid
            relayPin = pin
            prefs.setPairRelay(sid, pin)
            relStr(start.optString("code"))?.let { showCode(it) }
            relayPoll(sid, pin, full)
        }
    }

    /** Sessions started on the website: paste the sid.pin handoff and claim. */
    fun importHandoff(raw: String) {
        val parts = raw.trim().split(".", ":")
        val sid = parts.getOrNull(0).orEmpty()
        val pin = parts.getOrNull(1).orEmpty()
        if (parts.size != 2 || !PairRelay.validHandoff(sid, pin)) {
            error = "That handoff doesn't look right — it is sid.pin"
            return
        }
        busy = true
        error = null
        status = "Receiving the session from the relay…"
        scope.launch {
            // wait for the engine before asking it to adopt keys
            var waited = 0
            while (!engineAlive() && waited < 20_000) {
                delay(300); waited += 300
            }
            relaySid = sid
            relayPin = pin
            prefs.setPairRelay(sid, pin)
            if (!claimAndImport(sid, pin, null)) relayPoll(sid, pin, "")
        }
    }

    // the one accent — from settings, monochrome alternates ink/paper
    val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "whatsapp")
    val accent = Accent.byId(accentId)
    val accentOnInk = accent.onInk()
    val accentOnPaper = accent.onPaper()

    // the flowing demarcation — drifting phase, two superposed sines
    val motionOptions by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val phase = rememberWavePhase(code!=null,motionOptions?.on("motion",default=true)==true)

    val savedIso by prefs.countryIso.collectAsStateWithLifecycle(initialValue = "NG")
    LaunchedEffect(savedIso) {
        CountryData.byIso(savedIso)?.let { country = it }
    }

    // ---- snapshot: the half-typed number survives app exit ----------------
    val savedNational by prefs.pairNational.collectAsStateWithLifecycle(initialValue = "")
    LaunchedEffect(savedNational,savedIso) {
        if(repairing) {
            country=CountryData.byIso(savedIso)?.takeIf {repairNumber.startsWith(it.dial)}
                ?: CountryData.all.filter {repairNumber.startsWith(it.dial)}.maxByOrNull {it.dial.length} ?: country
            national=repairNumber.removePrefix(country.dial)
            return@LaunchedEffect
        }
        // restore only when the field is untouched — never clobber typing
        if (national.isEmpty() && savedNational.isNotBlank() && code == null) {
            national = savedNational
        }
    }
    LaunchedEffect(national) {
        if (national.isNotEmpty()) {
            delay(250) // debounce: save the snapshot after typing settles
            prefs.setPairNational(national)
        }
    }

    // ---- restore a server-held pairing after the app was killed -------
    // the channel lives on the relay: the sid+pin survive in prefs, so the
    // poll simply resumes — the code was never tied to this process
    LaunchedEffect(Unit) {
        val savedPhone = prefs.pairPhone.first()
        val savedCode = prefs.pairCode.first()
        val savedRelaySid = prefs.pairRelaySid.first()
        val savedRelayPin = prefs.pairRelayPin.first()
        if (code == null && relaySid == null && savedRelaySid.isNotBlank() && savedRelayPin.isNotBlank()) {
            val ageMs = System.currentTimeMillis() - prefs.pairCodeAt.first()
            if (ageMs < 45 * 60_000L) {
                relaySid = savedRelaySid
                relayPin = savedRelayPin
                if (national.isEmpty() && savedPhone.isNotBlank()) {
                    national = savedPhone.removePrefix("+${country.dial}")
                }
                if (ageMs < 90_000 && relStr(savedCode) != null) {
                    secondsLeft = ((90_000L - ageMs) / 1000).toInt().coerceIn(0, 90)
                    code = savedCode
                } else if (savedCode == "null") {
                    // a stale null-string artifact from the 0.2.5 bug — drop it
                    scope.launch { prefs.clearPairing() }
                    secondsLeft = ((10 * 60_000L - ageMs) / 1000L).toInt().coerceIn(10, 600)
                }
                status = "Channel alive on the server — checking…"
                openingSince = System.currentTimeMillis()
                // while we check the saved channel with no code on screen the
                // CTA stays busy — the spinner rule holds across relaunches too
                if (code == null) busy = true
                relayPoll(savedRelaySid, savedRelayPin, savedPhone)
            } else {
                scope.launch { prefs.clearPairing() }
            }
        }
    }

    // ---- engine service + live status ------------------------------------
    LaunchedEffect(Unit) {
        ExEngineService.start(ctx)
        var pingFailures = 0
        while (isActive) {
            // keep this process's socket pointed at the live engine
            CoreBus.ensureEngineSocket()
            val snap = pingSnapshot()
            val alive = snap?.optBoolean("ok", true) == true
            val registered = !repairing && (snap?.optJSONObject("result")?.optBoolean("registered", false) == true ||
                snap?.optBoolean("registered", false) == true)
            // v0.2.5.2 — the ping loop used to stomp the pairing status every
            // 1.5s. Now it only fills the quiet moments: while a relay effort
            // is in flight (spinner on, no code yet) the relay's own status
            // lines own the pill.
            if (registered || (error == null && !busy && code == null && relaySid == null && !showHandoff)) {
                // v0.2.5.4 — the false alarm is gone. For an UNREGISTERED
                // engine `connected` is ALWAYS false — that is normal while
                // the relay holds the WhatsApp channel, but the old mapping
                // printed "Reaching WhatsApp" for it forever, flip-flopping
                // against the relay flow's own lines. A live relay flow (busy,
                // code on screen, sid held, handoff import) owns the pill;
                // the engine only speaks in the quiet moments after it.
                status = when {
                    registered -> "Linked"
                    alive -> "Ready — get your code"
                    else -> "Starting engine"
                }
            }
            if (registered && !busy) prefs.setLinked(true)
            // self-heal: two unanswered cycles in a row -> nudge the service
            // (the engine runs in its own process and restarts cleanly)
            if (snap == null) pingFailures++ else pingFailures = 0
            if (pingFailures >= 2) ExEngineService.start(ctx)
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
            if (relaySid != null) return@collect
            when (ev.optString("event")) {
                "pair.code" -> {
                    val c = ev.optJSONObject("data")?.optString("code").orEmpty()
                    if (c.isNotBlank()) {
                        code = c
                        busy = false
                        error = null
                        secondsLeft = 120
                        scope.launch {
                            prefs.setPairing("+${normalizedDigits()}", c)
                        }
                    }
                }
                "pair.linked" -> {
                    if(repairing) return@collect
                    busy = false
                    prefs.setLinked(true, "+${normalizedDigits()}")
                    scope.launch { prefs.clearPairing() }
                }
                "pair.failed" -> {
                    // the edge refused the link or the device got unlinked —
                    // stay on this screen and say so honestly
                    busy = false
                    val reason = ev.optJSONObject("data")?.optString("reason").orEmpty()
                    error = when {
                        reason.isBlank() -> "Failed"
                        reason == "unlinked" -> "Unlinked — pair again"
                        else -> reason
                    }
                    scope.launch { prefs.clearPairing() }
                }
            }
        }
    }

    if (showPicker) {
        BackHandler { showPicker = false }
        CountryPickerScreen(
            onPick = { c ->
                country = c
                showPicker = false
                scope.launch { prefs.setCountryIso(c.iso) }
            },
            onBack = { showPicker = false },
            accentOnPaper = accentOnPaper,
            accentDim = accent.onPaper()
        )
        return
    }

    // the web-handoff dialog — for pairings started on exwa.pages.dev/link:
    // the site shows sid.pin once WhatsApp accepts; paste it here and the
    // finished session is claimed and adopted
    if (showHandoff) {
        AlertDialog(
            onDismissRequest = { showHandoff = false },
            title = { Text("Paired on the website?", fontWeight = FontWeight.Black, color = Ink) },
            text = {
                Column {
                    Text(
                        "After WhatsApp accepts the link, exwa.pages.dev/link shows a private handoff code. Paste the entire code here. Never share it with anyone.",
                        fontSize = 14.sp,
                        color = Ink.copy(alpha = 0.75f)
                    )
                    Spacer(Modifier.height(12.dp))
                    BasicTextField(
                        value = handoffInput,
                        onValueChange = { handoffInput = it.trim().take(64) },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = Ink
                        ),
                        cursorBrush = SolidColor(accentOnPaper),
                        decorationBox = { inner ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .border(2.dp, Ink, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                if (handoffInput.isEmpty()) {
                                    Text("sid.pin", fontSize = 14.sp, color = Color(0xFF9CA3AF))
                                }
                                inner()
                            }
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showHandoff = false
                    importHandoff(handoffInput)
                    handoffInput = ""
                }) { Text("Claim", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showHandoff = false }) { Text("Cancel") }
            },
            containerColor = Paper
        )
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
            // ═══════════════ INK HALF — flowing wave bottom ═══════════════
            Box(
                Modifier
                    .fillMaxWidth()
                    .flowingWave(ink = Ink, edge = accentOnInk, phase = phase, amplitude = 14.dp, base = 36.dp)
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 80.dp) // clears the highest wave crest
                ) {
                    Spacer(Modifier.height(22.dp))

                    // v0.2.5.3 — the history-download bar, at the top where the
                    // user asked for it: indeterminate while the channel warms
                    // up or the claim is importing, determinate on the relay's
                    // 0-100, gone the rest of the time
                    if (syncProgress >= 0 || (busy && status.contains("import", true))) {
                        val barModifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                        if (syncProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = { syncProgress / 100f },
                                modifier = barModifier,
                                color = accentOnInk,
                                trackColor = Color.White.copy(alpha = 0.14f),
                            )
                        } else {
                            // warming up, settled, or claiming — indeterminate
                            LinearProgressIndicator(
                                modifier = barModifier,
                                color = accentOnInk,
                                trackColor = Color.White.copy(alpha = 0.14f),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                    }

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
                        app.orubus.exwa.AccountButton(pairing=true,enabled=!busy && relaySid==null)
                    }

                    Spacer(Modifier.height(24.dp))

                    // ---- title — nothing else, plain and simple ----
                    Text(
                        if(repairing) "Repair your link" else "Link your WhatsApp",
                        fontSize = 33.sp,
                        lineHeight = 38.sp,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(20.dp))

                    // ---- country bar (lives in the ink half) ----
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.07f))
                            .border(1.5.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
                            .clickable(enabled=!repairing) { showPicker = true }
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
                Spacer(Modifier.height(12.dp))

                if (syncProgress >= 0) {
                    Text("Importing your chats", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Spacer(Modifier.height(12.dp))
                    Text("Leave your main phone online. You can return to exwa while your history transfers.",
                        color = Muted, fontSize = 14.sp)
                    Spacer(Modifier.height(16.dp))
                } else if (code == null) {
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
                                    cornerRadius = CornerRadius(18.dp.toPx())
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
                            readOnly = repairing,
                            onValueChange = { national = it.filter { c -> c.isDigit() }.take(15) },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink
                            ),
                            cursorBrush = SolidColor(accentOnPaper),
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

                    Text(if (PairRelay.localTest) when (localReady) {
                        true -> "Mac relay connected. Keep wireless debugging and the Mac on. This test temporarily processes your session and readable chat history in Mac memory. Use your own test account."
                        false -> "Mac relay offline. Reconnect wireless debugging and keep the Mac awake."
                        null -> "Checking the local test relay…"
                    } else if(repairing) "The old link lacks a valid device signature. Relink this number once to enable sending. Your chats stay here. The exwa relay temporarily receives the new session and readable history. Return after approval. Back opens your chats."
                    else "Only link your own account. The exwa relay temporarily receives your linked session and readable chat history. Return here to import them. Unclaimed sessions expire 30 minutes after sync. An encrypted retry copy lasts up to 5 minutes or until import.",
                        fontSize = 13.sp, color = Ink)
                    Spacer(Modifier.height(12.dp))
                    // ---- CTA — accent, ink border, hard shadow ----
                    val ctaShape = RoundedCornerShape(16.dp)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawRoundRect(
                                    color = Ink,
                                    topLeft = Offset(4.dp.toPx(), 6.dp.toPx()),
                                    size = size,
                                    cornerRadius = CornerRadius(16.dp.toPx())
                                )
                            }
                            .background(if (national.length >= 7 && !busy && localReady == true) accentOnPaper else accentOnPaper.copy(alpha = 0.45f), ctaShape)
                            .border(2.dp, Ink, ctaShape)
                            .clip(ctaShape)
                            .clickable(enabled = national.length >= 7 && !busy && localReady == true) {
                                // no battery gate, no background permission dance —
                                // the pairing channel is on the server now; the
                                // app can be closed the moment the code appears
                                beginPairing()
                            }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.4.dp,
                                color = Paper
                            )
                        } else {
                            Text(
                                "Generate pairing code",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Paper
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    if (!PairRelay.localTest) Text(
                        "Paired on exwa.pages.dev? Enter the handoff code",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Muted,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !busy) { showHandoff = true }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        textAlign = TextAlign.Center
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
                                .background(accentOnPaper, CircleShape)
                                .border(2.dp, Ink, CircleShape)
                                .clip(CircleShape)
                                .clickable(enabled = secondsLeft > 0) {
                                    code?.let {
                                        val clip=android.content.ClipData.newPlainText("Pairing code",it)
                                        clip.description.extras=android.os.PersistableBundle().apply {
                                            putBoolean("android.content.extra.IS_SENSITIVE",true)
                                        }
                                        copied=runCatching {
                                            requireNotNull(ctx.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(clip)
                                        }.isSuccess
                                        if(!copied)ctx.notice("Couldn’t copy. Enter the code manually.")
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                                contentDescription = if (copied) "copied" else "copy code",
                                tint = Paper,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (secondsLeft == 0) "Code expired. If you already entered it, wait for confirmation."
                        else if (copied) "Copied — paste it in WhatsApp"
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
                        Instruction("Open WhatsApp on your phone", accentOnPaper)
                        Instruction("Settings → Linked devices", accentOnPaper)
                        Instruction("Link a device → Link with phone number instead", accentOnPaper)
                        Instruction("Paste the code, then return here to finish syncing.", accentOnPaper)
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Get a new code",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentOnPaper,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                // kill the server-held channel too, not just the UI
                                val sid = relaySid
                                busy = true
                                code = null
                                error = null
                                relaySid = null
                                relayPin = null
                                scope.launch {
                                    prefs.clearPairing()
                                    if (sid != null) PairRelay.cancel(sid)
                                    busy = false
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                }

                // ---- live status pill ----
                if (error == null || busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    status.startsWith("Linked") -> accentOnPaper
                                    busy -> accentOnPaper
                                    else -> Color(0xFFB9BFCC)
                                }
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            busy || code != null || relaySid != null || status == "Linked" -> status
                            availability == null -> "Checking secure linking…"
                            availability == PairRelay.Availability.INCOMPATIBLE -> "Secure linking unavailable. Retrying shortly…"
                            localReady != true -> "Relay offline. Check your connection. Retrying…"
                            else -> status
                        },
                        fontSize = 12.sp,
                        color = Muted
                    )
                }

                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 13.sp, color = Color(0xFFD83C3E), fontWeight = FontWeight.SemiBold)
                }

                Spacer(Modifier.height(20.dp))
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
private fun Instruction(text: String, accent: Color) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, color = Ink.copy(alpha = 0.78f))
    }
}

// ---------------------------------------------------------------------------
//  country picker — full screen paper sheet, search + alphabet sections
// ---------------------------------------------------------------------------

/** Full-screen country dial code picker — search + alphabetized sections. */
@Composable
fun CountryPickerScreen(
    onPick: (Country) -> Unit,
    onBack: () -> Unit,
    accentOnPaper: Color = Color(0xFF5865F2),
    accentDim: Color = Color(0xFF4752C4)
) {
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
                    cursorBrush = SolidColor(accentOnPaper),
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
                        color = accentOnPaper,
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
                                .background(accentOnPaper.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("fast", fontSize = 10.sp, color = accentDim, fontWeight = FontWeight.Bold)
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
