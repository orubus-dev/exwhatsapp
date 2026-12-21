package app.orubus.exwa.ui.components

import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.orubus.exwa.Accounts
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
    private val slots = Semaphore(4)
    private val recent = android.util.LruCache<String, Pair<Long,String?>>(128)

    fun cached(id: String) = recent.get(id)?.takeIf { it.first > android.os.SystemClock.elapsedRealtime() }

    suspend fun preview(id: String,full:Boolean=false): String? = slots.withPermit {
        val eventName=if(full)"profile.image" else "profile.preview"
        val cacheKey=if(full)"full:"+id else id
        // Full-size actions require a fresh server-authorized URL. The list
        // thumbnail cache remains independent and never enables exporting.
        if(!full)cached(cacheKey)?.let { return@withPermit it.second }
        val url = withTimeoutOrNull(10000) {
            coroutineScope {
                val response = async(start = CoroutineStart.UNDISPATCHED) {
                    CoreBus.events.first { event ->
                        event.optString("event") == eventName &&
                            event.optJSONObject("data")?.optString("jid") == id
                    }.getJSONObject("data").optString("url").takeIf { it.startsWith("https://") }
                }
                if (!CoreBus.request(eventName, JSONObject().put("jid",id)).optBoolean("ok")) {
                    response.cancel()
                    null
                } else response.await()
            }
        }
        val lifetime = if (url == null) 60000L else 600000L
        if(!full)recent.put(cacheKey, (android.os.SystemClock.elapsedRealtime() + lifetime) to url)
        url
    }
}

// The composition that owns these URLs is destroyed on unlink.
internal val LocalPortraits = staticCompositionLocalOf<Portraits?> { null }

@Composable
internal fun ChatAvatar(chat: Chat, size: Dp) {
    Avatar(chat.name,size,chat.id.hashCode(),portraitSource(chat))
}

@Composable
internal fun portraitSource(chat: Chat):String? {
    if(chat.customPhoto)return chat.photoUri
    val portraits = LocalPortraits.current
    val ctx=androidx.compose.ui.platform.LocalContext.current.applicationContext
    var picture by remember(chat.id, portraits) { mutableStateOf(portraits?.cached(chat.id)?.second) }
    LaunchedEffect(chat.id, portraits, chat.hasContent) {
        if (portraits == null || !chat.hasContent) return@LaunchedEffect
        val cached=withContext(Dispatchers.IO){
            val token=java.util.UUID.nameUUIDFromBytes(chat.id.toByteArray())
            ctx.cacheDir.resolve(Accounts.scoped("portraits")).resolve(token.toString()+".jpg")
        }
        if(withContext(Dispatchers.IO){cached.isFile && System.currentTimeMillis()-cached.lastModified() in 0..86400000L}){
            picture=android.net.Uri.fromFile(cached).toString()
            if(withContext(Dispatchers.IO){System.currentTimeMillis()-cached.lastModified()<600000})return@LaunchedEffect
        }
        delay(65)
        while (!CoreBus.connected) delay(250)
        try {
            val url=portraits.preview(chat.id)?:run{delay(61000);portraits.preview(chat.id)}?:return@LaunchedEffect
            val image=ctx.imageLoader.execute(coil.request.ImageRequest.Builder(ctx).data(url).size(160,160)
                .diskCachePolicy(coil.request.CachePolicy.DISABLED).allowHardware(false).build())
            val bitmap=(image.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?:return@LaunchedEffect
            picture=withContext(Dispatchers.IO){
                cached.parentFile?.mkdirs()
                val temp=java.io.File.createTempFile("avatar-",".jpg",cached.parentFile)
                try{
                    temp.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,it))}
                    if(temp.renameTo(cached))android.net.Uri.fromFile(cached).toString() else url
                }finally{temp.delete()}
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* Keep the local thumbnail on transient errors. */ }
    }
    return picture ?: chat.photoUri
}
