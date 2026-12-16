package app.orubus.exwa.data

import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * Per-chat local flags — muted, pinned, archived, marked-unread, favorite.
 * Everything the long-press menu changes lives here, on-device only.
 */
class ChatLocal(private val prefs: ExwaPrefs) {

    data class Flags(
        val muted: Boolean = false,
        val pinned: Boolean = false,
        val archived: Boolean = false,
        val unreadMark: Boolean = false,
        val favorite: Boolean = false
    )

    private suspend fun load(): MutableMap<String, Flags> {
        val raw = prefs.chatLocalJson.first()
        val out = mutableMapOf<String, Flags>()
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = obj.optJSONObject(k) ?: continue
                out[k] = Flags(
                    muted = o.optBoolean("muted"),
                    pinned = o.optBoolean("pinned"),
                    archived = o.optBoolean("archived"),
                    unreadMark = o.optBoolean("unreadMark"),
                    favorite = o.optBoolean("favorite")
                )
            }
        }
        return out
    }

    suspend fun flags(chatId: String): Flags = load()[chatId] ?: Flags()

    suspend fun all(): Map<String, Flags> = load()

    suspend fun update(chatId: String, transform: (Flags) -> Flags) {
        val map = load()
        map[chatId] = transform(map[chatId] ?: Flags())
        val obj = JSONObject()
        map.forEach { (k, f) ->
            obj.put(
                k, JSONObject()
                    .put("muted", f.muted)
                    .put("pinned", f.pinned)
                    .put("archived", f.archived)
                    .put("unreadMark", f.unreadMark)
                    .put("favorite", f.favorite)
            )
        }
        prefs.setChatLocalJson(obj.toString())
    }

    suspend fun toggle(chatId: String, field: String) = update(chatId) { f ->
        when (field) {
            "muted" -> f.copy(muted = !f.muted)
            "pinned" -> f.copy(pinned = !f.pinned)
            "archived" -> f.copy(archived = !f.archived)
            "unreadMark" -> f.copy(unreadMark = !f.unreadMark)
            "favorite" -> f.copy(favorite = !f.favorite)
            else -> f
        }
    }

    suspend fun remove(chatId: String) {
        val map = load()
        map.remove(chatId)
        val obj = JSONObject()
        map.forEach { (k, f) ->
            obj.put(
                k, JSONObject()
                    .put("muted", f.muted)
                    .put("pinned", f.pinned)
                    .put("archived", f.archived)
                    .put("unreadMark", f.unreadMark)
                    .put("favorite", f.favorite)
            )
        }
        prefs.setChatLocalJson(obj.toString())
    }
}
