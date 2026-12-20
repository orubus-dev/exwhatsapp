package app.orubus.exwa.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.OutputStream

// Only explicit exports belong in shared storage. Automatic downloads, sticker
// imports and view-once media stay within the account's existing privacy rules.
internal class DeviceFile(private val name: String, requestedType: String, internal val picked: Uri? = null) {
    private val extension = name.substringAfterLast('.', "").lowercase()
    private val type = requestedType.substringBefore(';').trim().lowercase().takeUnless {
        it.isBlank() || '*' in it || it == "application/octet-stream"
    } ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    private val folder = when {
        name.startsWith("status.", true) -> "Status"
        name.startsWith("Orubus-", true) -> "Orubus"
        name.startsWith("voice.", true) -> "Voice notes"
        name.startsWith("sticker-", true) -> "Stickers"
        type.startsWith("image/") -> "Photos"
        type.startsWith("video/") -> "Videos"
        type.startsWith("audio/") -> "Audio"
        extension in setOf("zip", "json") -> "Exports"
        else -> "Documents"
    }
    val path = Environment.DIRECTORY_DOWNLOADS + "/EXWA/" + folder + "/"
    val result = if (picked == null) "Saved to Downloads/EXWA/$folder" else "Saved to the selected folder"

    // The provider owns the unique URI. Failed writes never publish a partial
    // file. A URI selected through the legacy picker is always user-owned.
    suspend fun <T> write(ctx: Context, block: suspend (OutputStream) -> T): T {
        val resolver = ctx.contentResolver
        if (picked != null) return requireNotNull(resolver.openOutputStream(picked, "wt")).use { block(it) }
        if (Build.VERSION.SDK_INT < 29) error("Choose a destination using Files")
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 ._-]{0,128}")))
        currentCoroutineContext().ensureActive()
        val record = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, record))
        try {
            val value = requireNotNull(resolver.openOutputStream(uri, "w")).use { block(it) }
            currentCoroutineContext().ensureActive()
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1)
            return value
        } catch (failure: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }
}

internal fun interface DeviceSave { fun launch(name: String) }

// API 26–28 keep the Android document picker to avoid requesting broad storage access.
@Composable
internal fun rememberDeviceSave(type: String, selected: (DeviceFile?) -> Unit): DeviceSave {
    if (Build.VERSION.SDK_INT >= 29) return DeviceSave { selected(DeviceFile(it, type)) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(type)) { uri ->
        selected(uri?.let { DeviceFile("export", type, it) })
    }
    return DeviceSave { picker.launch(it) }
}

internal fun ComponentActivity.registerDeviceSave(type: String, selected: (DeviceFile?) -> Unit): DeviceSave {
    if (Build.VERSION.SDK_INT >= 29) return DeviceSave { selected(DeviceFile(it, type)) }
    val picker = registerForActivityResult(ActivityResultContracts.CreateDocument(type)) { uri ->
        selected(uri?.let { DeviceFile("export", type, it) })
    }
    return DeviceSave { picker.launch(it) }
}
