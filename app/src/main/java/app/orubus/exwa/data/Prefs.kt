package app.orubus.exwa.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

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

    val linked: Flow<Boolean> = context.dataStore.data.map { it[K.linked] ?: false }
    val phone: Flow<String> = context.dataStore.data.map { it[K.phone] ?: "" }
    val accent: Flow<String> = context.dataStore.data.map { it[K.accent] ?: "blurple" }
    val darkMode: Flow<String> = context.dataStore.data.map { it[K.darkMode] ?: "dark" }
    val uiMode: Flow<String> = context.dataStore.data.map { it[K.uiMode] ?: "glass" }
    val wizardDone: Flow<Boolean> = context.dataStore.data.map { it[K.wizardDone] ?: false }
    val countryIso: Flow<String> = context.dataStore.data.map { it[K.countryIso] ?: "NG" }
    val pairPhone: Flow<String> = context.dataStore.data.map { it[K.pairPhone] ?: "" }
    val pairNational: Flow<String> = context.dataStore.data.map { it[K.pairNational] ?: "" }
    val pairCode: Flow<String> = context.dataStore.data.map { it[K.pairCode] ?: "" }
    val pairCodeAt: Flow<Long> = context.dataStore.data.map { it[K.pairCodeAt] ?: 0L }
    val uiTab: Flow<Int> = context.dataStore.data.map { it[K.uiTab] ?: 0 }
    val draftStatus: Flow<String> = context.dataStore.data.map { it[K.draftStatus] ?: "" }

    val antiDelete: Flow<Boolean> = context.dataStore.data.map { it[K.antiDelete] ?: true }
    val viewOnce: Flow<Boolean> = context.dataStore.data.map { it[K.viewOnce] ?: true }
    val hideReceipts: Flow<Boolean> = context.dataStore.data.map { it[K.hideReceipts] ?: true }
    val ghostLastSeen: Flow<Boolean> = context.dataStore.data.map { it[K.ghostLastSeen] ?: true }
    val statusBypass: Flow<Boolean> = context.dataStore.data.map { it[K.statusBypass] ?: true }
    val stickerSound: Flow<Boolean> = context.dataStore.data.map { it[K.stickerSound] ?: true }
    val celebrated: Flow<Boolean> = context.dataStore.data.map { it[K.celebrated] ?: false }
    val chatLocalJson: Flow<String> = context.dataStore.data.map { it[K.chatLocal] ?: "{}" }

    suspend fun setLinked(v: Boolean, phone: String = "") {
        context.dataStore.edit {
            it[K.linked] = v
            if (phone.isNotEmpty()) it[K.phone] = phone
        }
    }

    suspend fun setAccent(v: String) { context.dataStore.edit { it[K.accent] = v } }
    suspend fun setDarkMode(v: String) { context.dataStore.edit { it[K.darkMode] = v } }
    suspend fun setUiMode(v: String) { context.dataStore.edit { it[K.uiMode] = v } }
    suspend fun setWizardDone() { context.dataStore.edit { it[K.wizardDone] = true } }
    suspend fun setCountryIso(v: String) { context.dataStore.edit { it[K.countryIso] = v } }

    /** Snapshot of the half-typed national number — survives app exit. */
    suspend fun setPairNational(v: String) { context.dataStore.edit { it[K.pairNational] = v } }

    /** Last opened tab — the app resumes exactly where the user left it. */
    suspend fun setUiTab(v: Int) { context.dataStore.edit { it[K.uiTab] = v } }

    /** Per-chat composer draft, saved as the user types. */
    fun chatDraft(chatId: String): Flow<String> =
        context.dataStore.data.map { it[draftKey(chatId)] ?: "" }

    suspend fun setChatDraft(chatId: String, text: String) {
        context.dataStore.edit { it[draftKey(chatId)] = text }
    }

    suspend fun clearChatDraft(chatId: String) {
        context.dataStore.edit { it.remove(draftKey(chatId)) }
    }

    /** Status composer draft. */
    suspend fun setStatusDraft(v: String) { context.dataStore.edit { it[K.draftStatus] = v } }

    /** Persist the pairing attempt so it survives the app going to the background. */
    suspend fun setPairing(phone: String, code: String) {
        context.dataStore.edit {
            it[K.pairPhone] = phone
            it[K.pairCode] = code
            it[K.pairCodeAt] = System.currentTimeMillis()
        }
    }

    suspend fun clearPairing() {
        context.dataStore.edit {
            it[K.pairCode] = ""
            it[K.pairPhone] = ""
            it[K.pairCodeAt] = 0L
        }
    }

    suspend fun setPrivacy(antiDelete: Boolean? = null, viewOnce: Boolean? = null,
                           hideReceipts: Boolean? = null, ghostLastSeen: Boolean? = null,
                           statusBypass: Boolean? = null, stickerSound: Boolean? = null) {
        context.dataStore.edit {
            if (antiDelete != null) it[K.antiDelete] = antiDelete
            if (viewOnce != null) it[K.viewOnce] = viewOnce
            if (hideReceipts != null) it[K.hideReceipts] = hideReceipts
            if (ghostLastSeen != null) it[K.ghostLastSeen] = ghostLastSeen
            if (statusBypass != null) it[K.statusBypass] = statusBypass
            if (stickerSound != null) it[K.stickerSound] = stickerSound
        }
    }

    /** Shown once after a successful link. */
    suspend fun markCelebrated() { context.dataStore.edit { it[K.celebrated] = true } }

    /** Per-chat local flags (muted / pinned / archived / unread-mark / favorite). */
    suspend fun setChatLocalJson(v: String) { context.dataStore.edit { it[K.chatLocal] = v } }
}
