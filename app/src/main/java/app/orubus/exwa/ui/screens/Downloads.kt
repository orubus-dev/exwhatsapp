package app.orubus.exwa.ui.screens

import app.orubus.exwa.data.rememberDeviceSave
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.orubus.exwa.data.Message
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import org.json.JSONObject

// Older downloads are keyed by their historical suffix. Keep that identity stable even
// when additional file formats become recognizable for preview, export and sharing.
internal fun mediaSuffix(m:Message):String =
    if(m.kind=="document")documentSuffix(m) else cachedMediaSuffix(m)

internal fun cachedMediaSuffix(m:Message):String {
    val mime=runCatching { JSONObject(m.meta).optString("mimetype").substringBefore(';') }.getOrNull()
    return when(m.kind) {
        "ptt" -> "ogg"
        "sticker" -> "webp"
        "image" -> when(mime) {"image/png"->"png"; "image/webp"->"webp";else->"jpg"}
        "video" -> "mp4"
        "audio" -> when(mime) {"audio/mpeg"->"mp3";"audio/mp4"->"m4a";"audio/ogg"->"ogg";else->"audio"}
        "document" -> when (mime) {
            "application/pdf" -> "pdf"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "application/zip" -> "zip"
            "application/msword" -> "doc"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "video/mp4" -> "mp4"
            "audio/mpeg" -> "mp3"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/mp4" -> "m4a"
            "audio/ogg" -> "ogg"
            "application/json" -> "json"
            "text/markdown" -> "md"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            else -> runCatching {JSONObject(m.meta).optString("fileName").substringAfterLast('.', "").lowercase()}
                .getOrNull()?.takeIf{it in setOf("pdf","txt","csv","tsv","docx","xlsx","pptx","odt","ods","odp",
                    "xml","md","json","zip","log","jpg","jpeg","webp","gif","png","mp4","mp3","wav","ogg","m4a","doc","xls","ppt")} ?: "bin"
        }
        else -> error("Unsupported attachment")
    }
}

internal fun eligibleMedia(m:Message)= !m.viewOnce && !m.deleted &&
    m.kind in setOf("image","video","audio","ptt","sticker","document") && m.chatId!="status@broadcast"

// Names contain no sender identifiers. Never use filenames supplied by a remote device.
internal suspend fun saveBatch(ctx:Context,chat:String,rows:List<Message>,dest:OutputStream,
                               progress:suspend(Int,Int)->Unit):Int {
    require(chat.isNotBlank() && rows.size in 1..250 && rows.all { it.chatId==chat && eligibleMedia(it) })
    var saved=0
    ZipOutputStream(dest.buffered()).use { zip->
        zip.setLevel(0)
        rows.forEachIndexed { i,m->
            currentCoroutineContext().ensureActive()
            val data=try { StickerMedia.mediaFile(ctx,m) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){null}
            currentCoroutineContext().ensureActive()
            if(data!=null) {
                zip.putNextEntry(ZipEntry("exwa-"+(i+1).toString().padStart(3,'0')+"."+mediaSuffix(m)))
                data.inputStream().use{it.copyTo(zip,65536)}
                zip.closeEntry()
                saved++
            }
            progress(i+1,saved)
        }
    }
    return saved
}

@Composable
internal fun DownloadQueue(chat:String,rows:List<Message>) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val files=remember(rows){rows.filter(::eligibleMedia)}
    if(files.isEmpty())return
    var count by remember {mutableIntStateOf(minOf(files.size,10))}
    var completed by remember {mutableIntStateOf(0)}
    var summary by remember {mutableStateOf("")}
    var job by remember {mutableStateOf<Job?>(null)}
    var chosen by remember {mutableStateOf(emptyList<Message>())}
    val writer=rememberDeviceSave("application/zip"){uri->
        if(uri!=null && chosen.isNotEmpty() && job==null) {
            val batch=chosen
            completed=0
            job=scope.launch {
                summary="Preparing files…"
                try {
                    val saved=withContext(Dispatchers.IO){
                        uri.write(ctx) {out->
                            saveBatch(ctx,chat,batch,out) {n,s->
                                withContext(Dispatchers.Main){completed=n;summary="Checked "+n+" of "+batch.size+" · saved "+s}
                            }
                        }
                    }
                    summary=uri.result+" · saved "+saved+" · unavailable "+(batch.size-saved)
                } catch(e:CancellationException) {
                    summary="Stopped saving the ZIP."
                    throw e
                } catch(_:Exception) {
                    summary="Couldn’t finish the ZIP. Check storage and try again."
                } finally {job=null}
            }
        }
    }
    Text("Save the newest "+count+" attachments as an unencrypted ZIP. This may use mobile data. Unavailable files are skipped.")
    if(job==null) {
        if(files.size>1)Slider(count.toFloat(),{count=it.toInt().coerceIn(1,files.size)},valueRange=1f..files.size.toFloat())
        TextButton(onClick={chosen=files.take(count);runCatching {writer.launch("exwa-media.zip")}.onFailure{ctx.notice("File picker unavailable")}}){Text("Save media together")}
    } else {
        LinearProgressIndicator(progress={completed.toFloat()/chosen.size},modifier=Modifier.fillMaxWidth())
        TextButton(onClick={job?.cancel()}){Text("Stop")}
    }
    if(summary.isNotBlank()) Text(summary)
    HorizontalDivider()
}

// Explicit user-selected external copy. No account ID, media key or network URL is exported.
internal fun permanentEligible(m:Message):Boolean {
    if(m.viewOnce || m.chatId=="status@broadcast" || (m.deleted && m.fromMe)) return false
    return if(m.kind=="text")m.body.isNotBlank()
    else m.kind in setOf("image","video","audio","ptt","sticker","document") && m.meta.isNotBlank()
}

internal suspend fun permanentBytes(ctx:Context,m:Message):ByteArray {
    require(permanentEligible(m))
    if(m.kind=="text") return m.body.toByteArray()
    val meta=JSONObject(m.meta)
    val local=localMedia(ctx,meta.optString("localPath").ifBlank{meta.optString("path")})
    if(local!=null) return local.readBytes()
    return StickerMedia.mediaBytes(ctx,m.copy(deleted=false))
}

@Composable
internal fun SavePermanent(m:Message,label:String="Save to device") {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember(m.id){mutableStateOf(false)}
    val save=rememberDeviceSave(
        if(m.kind=="text")"text/plain" else "application/octet-stream"
    ){uri->
        if(uri!=null)scope.launch {
            busy=true
            try {
                withContext(Dispatchers.IO){
                    check(permanentEligible(m))
                    val file=if(m.kind=="text")null else StickerMedia.mediaFile(ctx,m.copy(deleted=false))
                    uri.write(ctx) {out->
                        if(file!=null)file.inputStream().use{it.copyTo(out,65536)}else out.write(m.body.toByteArray())
                    }
                }
                ctx.notice(uri.result+". Deleting the chat won’t remove this copy.")
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Couldn’t save. Check file availability and free space.")}
            finally {busy=false}
        }
    }
    MessageMenuRow(Icons.Filled.Download,if(busy)"Saving…" else label){
        if(busy)return@MessageMenuRow
        val suffix=if(m.kind=="text") "txt" else mediaSuffix(m)
        save.launch((if(m.kind=="sticker")"sticker-" else if(m.kind=="ptt")"voice." else "exwa-")+m.ts+"."+suffix)
    }
}
