package app.orubus.exwa.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class Portraits {
    private val slots = Semaphore(2)
    private val recent = android.util.LruCache<String, Pair<Long,String?>>(128)

    fun cached(id: String) = recent.get(id)?.takeIf { it.first > android.os.SystemClock.elapsedRealtime() }

    suspend fun preview(id: String): String? = slots.withPermit {
        cached(id)?.let { return@withPermit it.second }
        val url = withTimeoutOrNull(10000) {
            coroutineScope {
                val response = async(start = CoroutineStart.UNDISPATCHED) {
                    CoreBus.events.first { event ->
                        event.optString("event") == "profile.preview" &&
                            event.optJSONObject("data")?.optString("jid") == id
                    }.getJSONObject("data").optString("url").takeIf { it.startsWith("https://") }
                }
                if (!CoreBus.request("profile.preview", JSONObject().put("jid",id)).optBoolean("ok")) {
                    response.cancel()
                    null
                } else response.await()
            }
        }
        val lifetime = if (url == null) 60000L else 600000L
        recent.put(id, (android.os.SystemClock.elapsedRealtime() + lifetime) to url)
        url
    }
}

// The composition that owns these URLs is destroyed on unlink.
internal val LocalPortraits = staticCompositionLocalOf<Portraits?> { null }

@Composable
internal fun ChatAvatar(chat: Chat, size: Dp) {
    if(chat.customPhoto) { Avatar(chat.name,size,chat.id.hashCode(),chat.photoUri);return }
    val portraits = LocalPortraits.current
    var picture by remember(chat.id, portraits) { mutableStateOf(portraits?.cached(chat.id)?.second) }
    LaunchedEffect(chat.id, portraits, chat.hasContent) {
        if (portraits == null || !chat.hasContent) return@LaunchedEffect
        delay(350)
        while (!CoreBus.connected) delay(800)
        try {
            picture = portraits.preview(chat.id)
            if (picture == null) {
                delay(61000)
                picture = portraits.preview(chat.id)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { picture = null }
    }
    Avatar(chat.name, size, chat.id.hashCode(), picture ?: chat.photoUri)
}
