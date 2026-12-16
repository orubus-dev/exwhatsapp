package app.orubus.exwa.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import app.orubus.exwa.engine.CrashNet

// A corrupt prefs file (force-stopped mid-write) used to THROW on every read
// and crash-loop the app on every launch — the "cleared storage, app keeps
// closing" bug. Now: corrupt file is replaced with clean defaults.
private val Context.dataStore by preferencesDataStore(
    name = "exwa_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

/**
 * Local, on-device preferences. Nothing here leaves the phone.
 */
class ExwaPrefs(private val context: Context) {

    private object K {
        val linked = booleanPreferencesKey("linked")
        val phone = stringPreferencesKey("phone")
        val accent = stringPreferencesKey("accent")
        val darkMode = stringPreferencesKey("dark_mode") // system | dark | light
        val uiMode = stringPreferencesKey("ui_mode")    // glass | material
        val wizardDone = booleanPreferencesKey("wizard_done")
        val countryIso = stringPreferencesKey("country_iso")
        val pairPhone = stringPreferencesKey("pair_phone")      // full number being paired
        val pairNational = stringPreferencesKey("pair_national") // mid-typing snapshot
        val pairCode = stringPreferencesKey("pair_code")        // last linking code shown
        val pairCodeAt = longPreferencesKey("pair_code_at")     // epoch millis it was issued
        val uiTab = intPreferencesKey("ui_tab")                 // last tab the user was on
        val draftStatus = stringPreferencesKey("draft_status")  // status composer snapshot
        val antiDelete = booleanPreferencesKey("anti_delete")
        val viewOnce = booleanPreferencesKey("view_once")
        val hideReceipts = booleanPreferencesKey("hide_receipts")
        val ghostLastSeen = booleanPreferencesKey("ghost_last_seen")
        val statusBypass = booleanPreferencesKey("status_bypass")
        val stickerSound = booleanPreferencesKey("sticker_sound")
        val celebrated = booleanPreferencesKey("link_celebrated")
        val chatLocal = stringPreferencesKey("chat_local") // JSON map of per-chat local flags
    }

    private fun draftKey(chatId: String) = stringPreferencesKey("draft_chat_${chatId.hashCode()}")

    // ------------------------------------------------------------------
    //  the defusal layer — prefs can NEVER take the app down
    //
    //  ReplaceFileCorruptionHandler only covers CorruptionException. A raw
    //  IOException (disk full, EIO, a storage stack gone sick after a
    //  storage wipe) used to propagate straight into composition, where
    //  every collectAsStateWithLifecycle in MainActivity crashes the app —
    //  on EVERY install, on EVERY version, until the phone healed. This is
    //  the all-versions-broken loop. Reads now degrade to defaults and log
    //  the reason; writes are swallowed and logged. The app outlives the
    //  storage, always.
    // ------------------------------------------------------------------
    private val safeData: Flow<Preferences> = context.dataStore.data
        .catch { e ->
            CrashNet.log("prefs.read: ${e.javaClass.simpleName}: ${e.message ?: "-"}")
            emit(emptyPreferences())
        }

    private suspend fun edit(mutate: (MutablePreferences) -> Unit) {
        runCatching { context.dataStore.edit(mutate) }
            .onFailure { e ->
                CrashNet.log("prefs.write: ${e.javaClass.simpleName}: ${e.message ?: "-"}")
            }
    }

    val linked: Flow<Boolean> = safeData.map { it[K.linked] ?: false }
    val phone: Flow<String> = safeData.map { it[K.phone] ?: "" }
    val accent: Flow<String> = safeData.map { it[K.accent] ?: "blurple" }
    val darkMode: Flow<String> = safeData.map { it[K.darkMode] ?: "dark" }
    val uiMode: Flow<String> = safeData.map { it[K.uiMode] ?: "glass" }
    val wizardDone: Flow<Boolean> = safeData.map { it[K.wizardDone] ?: false }
    val countryIso: Flow<String> = safeData.map { it[K.countryIso] ?: "NG" }
    val pairPhone: Flow<String> = safeData.map { it[K.pairPhone] ?: "" }
    val pairNational: Flow<String> = safeData.map { it[K.pairNational] ?: "" }
    val pairCode: Flow<String> = safeData.map { it[K.pairCode] ?: "" }
    val pairCodeAt: Flow<Long> = safeData.map { it[K.pairCodeAt] ?: 0L }
    val uiTab: Flow<Int> = safeData.map { it[K.uiTab] ?: 0 }
    val draftStatus: Flow<String> = safeData.map { it[K.draftStatus] ?: "" }

    val antiDelete: Flow<Boolean> = safeData.map { it[K.antiDelete] ?: true }
    val viewOnce: Flow<Boolean> = safeData.map { it[K.viewOnce] ?: true }
    val hideReceipts: Flow<Boolean> = safeData.map { it[K.hideReceipts] ?: true }
    val ghostLastSeen: Flow<Boolean> = safeData.map { it[K.ghostLastSeen] ?: true }
    val statusBypass: Flow<Boolean> = safeData.map { it[K.statusBypass] ?: true }
    val stickerSound: Flow<Boolean> = safeData.map { it[K.stickerSound] ?: true }
    val celebrated: Flow<Boolean> = safeData.map { it[K.celebrated] ?: false }
    val chatLocalJson: Flow<String> = safeData.map { it[K.chatLocal] ?: "{}" }

    suspend fun setLinked(v: Boolean, phone: String = "") {
        edit {
            it[K.linked] = v
            if (phone.isNotEmpty()) it[K.phone] = phone
        }
    }

    suspend fun setAccent(v: String) { edit { it[K.accent] = v } }
    suspend fun setDarkMode(v: String) { edit { it[K.darkMode] = v } }
    suspend fun setUiMode(v: String) { edit { it[K.uiMode] = v } }
    suspend fun setWizardDone() { edit { it[K.wizardDone] = true } }
    suspend fun setCountryIso(v: String) { edit { it[K.countryIso] = v } }

    /** Snapshot of the half-typed national number — survives app exit. */
    suspend fun setPairNational(v: String) { edit { it[K.pairNational] = v } }

    /** Last opened tab — the app resumes exactly where the user left it. */
    suspend fun setUiTab(v: Int) { edit { it[K.uiTab] = v } }

    /** Per-chat composer draft, saved as the user types. */
    fun chatDraft(chatId: String): Flow<String> =
        safeData.map { it[draftKey(chatId)] ?: "" }

    suspend fun setChatDraft(chatId: String, text: String) {
        edit { it[draftKey(chatId)] = text }
    }

    suspend fun clearChatDraft(chatId: String) {
        edit { it.remove(draftKey(chatId)) }
    }

    /** Status composer draft. */
    suspend fun setStatusDraft(v: String) { edit { it[K.draftStatus] = v } }

    /** Persist the pairing attempt so it survives the app going to the background. */
    suspend fun setPairing(phone: String, code: String) {
        edit {
            it[K.pairPhone] = phone
            it[K.pairCode] = code
            it[K.pairCodeAt] = System.currentTimeMillis()
        }
    }

    suspend fun clearPairing() {
        edit {
            it[K.pairCode] = ""
            it[K.pairPhone] = ""
            it[K.pairCodeAt] = 0L
        }
    }

    suspend fun setPrivacy(antiDelete: Boolean? = null, viewOnce: Boolean? = null,
                           hideReceipts: Boolean? = null, ghostLastSeen: Boolean? = null,
                           statusBypass: Boolean? = null, stickerSound: Boolean? = null) {
        edit {
            if (antiDelete != null) it[K.antiDelete] = antiDelete
            if (viewOnce != null) it[K.viewOnce] = viewOnce
            if (hideReceipts != null) it[K.hideReceipts] = hideReceipts
            if (ghostLastSeen != null) it[K.ghostLastSeen] = ghostLastSeen
            if (statusBypass != null) it[K.statusBypass] = statusBypass
            if (stickerSound != null) it[K.stickerSound] = stickerSound
        }
    }

    /** Shown once after a successful link. */
    suspend fun markCelebrated() { edit { it[K.celebrated] = true } }

    /** Per-chat local flags (muted / pinned / archived / unread-mark / favorite). */
    suspend fun setChatLocalJson(v: String) { edit { it[K.chatLocal] = v } }
}
