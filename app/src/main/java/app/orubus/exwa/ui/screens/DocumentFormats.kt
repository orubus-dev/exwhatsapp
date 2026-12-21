package app.orubus.exwa.ui.screens

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.orubus.exwa.data.Message
import org.json.JSONObject
import java.io.File

private val safeSuffix=Regex("[a-z0-9]{1,16}")
private val executable=setOf("apk","xapk","apks","apkm","aab","dex","exe","com","bat","cmd","jar","sh","ps1","msi","scr","vbs","so","dll","hta")
private val extraMime=mapOf(
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "doc" to "application/msword","xls" to "application/vnd.ms-excel","ppt" to "application/vnd.ms-powerpoint",
    "ods" to "application/vnd.oasis.opendocument.spreadsheet","odt" to "application/vnd.oasis.opendocument.text",
    "odp" to "application/vnd.oasis.opendocument.presentation","md" to "text/markdown",
    "epub" to "application/epub+zip","rtf" to "application/rtf","pdf" to "application/pdf",
    "log" to "text/plain","csv" to "text/csv","tsv" to "text/tab-separated-values",
    "json" to "application/json","mp3" to "audio/mpeg","ogg" to "audio/ogg",
    "m4a" to "audio/mp4","mp4" to "video/mp4","wav" to "audio/wav","jpg" to "image/jpeg"
)
private val extraExtension=extraMime.entries.associate{it.value to it.key}+mapOf(
    "text/plain" to "txt","audio/x-wav" to "wav","text/rtf" to "rtf"
)
internal fun documentSuffix(message:Message):String {
    val info=runCatching{JSONObject(message.meta)}.getOrNull()
    val mime=info?.optString("mimetype").orEmpty().substringBefore(';').trim().lowercase()
    val name=info?.optString("fileName").orEmpty().ifBlank{
        if(info?.optString("caption").isNullOrBlank())message.body else ""
    }
    val ext=name.substringAfterLast('.',"").trim().lowercase()
    if(ext in executable || mime=="application/vnd.android.package-archive")return "bin"
    if(safeSuffix.matches(ext))return ext
    val inferred=extraExtension[mime] ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return inferred?.takeIf{safeSuffix.matches(it) && it !in executable} ?: "bin"
}

// Share a single verified, account-local attachment only on an explicit Open with tap.
// Android grants the selected viewer temporary read access. No network converter.
internal fun documentIntent(context:Context,message:Message,file:File):Intent {
    require(message.kind=="document" && eligibleMedia(message))
    val checked=requireNotNull(localMedia(context,file.path))
    val ext=documentSuffix(message)
    val mime=extraMime[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: "application/octet-stream"
    require(mime!="application/vnd.android.package-archive")
    val uri=FileProvider.getUriForFile(context,context.packageName+".fileprovider",checked,"exwa.$ext")
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri,mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
