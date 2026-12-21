package app.orubus.exwa.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Done
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.orubus.exwa.data.DeviceFile
import app.orubus.exwa.glass.LiquidAlertDialog
import kotlinx.coroutines.*

internal fun exportType(bytes: ByteArray, image: Boolean): Pair<String, String>? {
    if (bytes.size < 12) return null
    fun tag(start: Int) = String(bytes, start, 4, Charsets.US_ASCII)
    if (!image) return when {
        tag(4)=="ftyp" -> "mp4" to "video/mp4"
        bytes[0]==0x1a.toByte() && bytes[1]==0x45.toByte() -> "webm" to "video/webm"
        else -> null
    }
    return when {
        bytes[0]==(-1).toByte() && bytes[1]==0xd8.toByte() -> "jpg" to "image/jpeg"
        tag(0)=="RIFF" && tag(8)=="WEBP" -> "webp" to "image/webp"
        tag(0).endsWith("PNG") -> "png" to "image/png"
        tag(4)=="ftyp" && tag(8) in setOf("avif","avis") -> "avif" to "image/avif"
        tag(4)=="ftyp" -> "heic" to "image/heic"
        else -> null
    }
}

// Only the viewer holding a live attachment can request an explicit export.
// Never add it to bulk saves, fetch it again, or cache the permission choice.
@Composable
internal fun AuthorizedDownload(bytes: ByteArray, image: Boolean, player: Player?, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirming by remember(bytes) { mutableStateOf(false) }
    var writing by remember(bytes) { mutableStateOf(false) }
    var saved by remember(bytes) { mutableStateOf(false) }
    var resume by remember(bytes) { mutableStateOf(false) }
    fun resumeVideo() {
        if (resume && player?.playbackState!=Player.STATE_ENDED) player?.play()
        resume=false
    }
    TextButton(
        modifier=modifier.background(Color.Black.copy(.58f),CircleShape),
        enabled=!writing && !saved,
        colors=ButtonDefaults.textButtonColors(contentColor=Color.White,disabledContentColor=Color.White),
        onClick={
            if (Build.VERSION.SDK_INT<29) {
                ctx.notice("Saving from this secure window requires Android 10 or newer.")
            } else {
                resume=player?.playWhenReady==true
                player?.pause()
                confirming=true
            }
        }
    ) {
        Icon(if(saved) Icons.Filled.Done else Icons.Filled.Download,null)
        Spacer(Modifier.width(6.dp))
        Text(if(saved) "Saved" else if(writing) "Saving…" else "Download")
    }
    if (confirming) {
        fun cancel() { confirming=false;resumeVideo() }
        LiquidAlertDialog(
            onDismissRequest=::cancel,
            title={Text("Keep a copy?")},
            text={Text("This is a view-once attachment. Only save your own media or a copy the sender has given you permission to keep. It will remain in Downloads/EXWA after you close the viewer.")},
            confirmButton={TextButton(onClick={
                confirming=false
                writing=true
                scope.launch {
                    try {
                        val (extension,mime)=requireNotNull(exportType(bytes,image))
                        val file=DeviceFile("EXWA-${System.currentTimeMillis()}.$extension",mime)
                        withContext(Dispatchers.IO) {
                            file.write(ctx) { stream -> stream.write(bytes) }
                        }
                        saved=true
                        ctx.notice(file.result)
                    } catch(cancelled: CancellationException) {
                        throw cancelled
                    } catch(_: Exception) {
                        ctx.notice("Couldn’t save this file. Check storage and try again.")
                    } finally {
                        writing=false
                        if (isActive) resumeVideo()
                    }
                }
            }){Text("I have permission · Save")}},
            dismissButton={TextButton(onClick=::cancel){Text("Cancel")}}
        )
    }
}
