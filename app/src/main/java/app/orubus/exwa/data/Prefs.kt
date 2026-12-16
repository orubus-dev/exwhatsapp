package app.orubus.exwa.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "exwa_prefs")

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
        val pairCode = stringPreferencesKey("pair_code")        // last linking code shown
        val pairCodeAt = longPreferencesKey("pair_code_at")     // epoch millis it was issued
        val antiDelete = booleanPreferencesKey("anti_delete")
        val viewOnce = booleanPreferencesKey("view_once")
        val hideReceipts = booleanPreferencesKey("hide_receipts")
        val ghostLastSeen = booleanPreferencesKey("ghost_last_seen")
        val statusBypass = booleanPreferencesKey("status_bypass")
        val stickerSound = booleanPreferencesKey("sticker_sound")
    }

    val linked: Flow<Boolean> = context.dataStore.data.map { it[K.linked] ?: false }
    val phone: Flow<String> = context.dataStore.data.map { it[K.phone] ?: "" }
    val accent: Flow<String> = context.dataStore.data.map { it[K.accent] ?: "blurple" }
    val darkMode: Flow<String> = context.dataStore.data.map { it[K.darkMode] ?: "dark" }
    val uiMode: Flow<String> = context.dataStore.data.map { it[K.uiMode] ?: "glass" }
    val wizardDone: Flow<Boolean> = context.dataStore.data.map { it[K.wizardDone] ?: false }
    val countryIso: Flow<String> = context.dataStore.data.map { it[K.countryIso] ?: "NG" }
    val pairPhone: Flow<String> = context.dataStore.data.map { it[K.pairPhone] ?: "" }
    val pairCode: Flow<String> = context.dataStore.data.map { it[K.pairCode] ?: "" }
    val pairCodeAt: Flow<Long> = context.dataStore.data.map { it[K.pairCodeAt] ?: 0L }

    val antiDelete: Flow<Boolean> = context.dataStore.data.map { it[K.antiDelete] ?: true }
    val viewOnce: Flow<Boolean> = context.dataStore.data.map { it[K.viewOnce] ?: true }
    val hideReceipts: Flow<Boolean> = context.dataStore.data.map { it[K.hideReceipts] ?: true }
    val ghostLastSeen: Flow<Boolean> = context.dataStore.data.map { it[K.ghostLastSeen] ?: true }
    val statusBypass: Flow<Boolean> = context.dataStore.data.map { it[K.statusBypass] ?: true }
    val stickerSound: Flow<Boolean> = context.dataStore.data.map { it[K.stickerSound] ?: true }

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
}
