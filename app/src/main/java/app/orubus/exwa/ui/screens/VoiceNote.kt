package app.orubus.exwa.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Message
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

internal class VoiceSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
    override fun close() = Unit
}

private fun elapsed(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
internal fun VoicePlayer(color: Color, seconds: Int, onPlay:()->Unit={},source: suspend () -> ByteArray) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var busy by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(seconds.coerceIn(0,86400)*1000) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    fun release() {
        job?.cancel()
        player?.release()
        player = null
        busy = false
        playing = false
        position = 0
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { release() }
    DisposableEffect(Unit) { onDispose { release() } }
    LaunchedEffect(playing) {
        while (playing) {
            position = player?.currentPosition ?: 0
            delay(200)
        }
    }
    Row(Modifier.widthIn(max=236.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = !busy, onClick = {
            val active = player
            if (active != null) {
                if (playing) active.pause() else active.start()
                playing = !playing
            } else {
                busy = true
                failed = false
                job = scope.launch {
                    try {
                        val bytes = source()
                        ensureActive()
                        val audio = MediaPlayer()
                        player = audio
                        audio.setDataSource(VoiceSource(bytes))
                        audio.setOnPreparedListener {
                            duration = it.duration
                            busy = false
                            it.start()
                            onPlay()
                            playing = true
                        }
                        audio.setOnCompletionListener { playing = false; position = 0; it.seekTo(0) }
                        audio.setOnErrorListener { _,_,_ -> release(); failed = true; true }
                        audio.prepareAsync()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { release(); failed = true }
                }
            }
        }) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp),color=color,strokeWidth=2.dp)
            else Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playing) "Pause voice note" else "Play voice note",tint=color)
        }
        Column(Modifier.weight(1f)) {
            LinearProgressIndicator(progress={position.toFloat()/duration.coerceAtLeast(1)}, color=color,
                trackColor=color.copy(alpha=.22f),modifier=Modifier.fillMaxWidth())
            Text(if (failed) "Unavailable · Tap play to retry" else elapsed(if (position>0) position else duration),
                color=color,fontSize=12.sp)
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun VoiceRecorder(chat: String, color: Color, shareRecording:Boolean, onSent: () -> Unit, onError: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var started by remember { mutableLongStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun discard() {
        recorder?.release()
        recorder = null
        file?.delete()
        file = null
        duration = 0
        error = ""
    }
    fun finish() {
        val recording = recorder ?: return
        duration = (SystemClock.elapsedRealtime()-started).toInt()
        try {
            recording.stop()
            recording.release()
            recorder = null
            if (duration < 500 || (file?.length() ?: 0) < 64) throw IllegalStateException()
        } catch (_: Exception) { discard(); onError("Voice note too short or recording interrupted.") }
    }
    fun start() {
        if (Build.VERSION.SDK_INT < 29) {
            onError("Recording Opus voice notes requires Android 10 or later.")
            return
        }
        try {
            val temp = File.createTempFile("voice-", ".ogg",ctx.cacheDir)
            file = temp
            val mic = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            recorder = mic
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            mic.setAudioChannels(1)
            mic.setAudioSamplingRate(48000)
            mic.setAudioEncodingBitRate(32000)
            mic.setOutputFile(temp)
            mic.setMaxDuration(300000)
            mic.prepare()
            mic.start()
            started = SystemClock.elapsedRealtime()
        } catch (_: Exception) { discard(); onError("Can’t access the microphone. Check microphone permission.") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) start() else onError("Allow microphone access to record a voice note.")
    }
    DisposableEffect(chat) { onDispose { discard() } }
    LaunchedEffect(recorder,shareRecording) {
        if(recorder!=null && shareRecording) {
            try {
                while(isActive) {
                    sendActivity(chat,"recording")
                    delay(5000)
                }
            } finally { withContext(NonCancellable) { sendActivity(chat,"paused") } }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (recorder != null) discard() }
    LaunchedEffect(started,recorder) {
        while (recorder != null) {
            duration = (SystemClock.elapsedRealtime()-started).toInt()
            if (duration >= 299000) finish()
            delay(250)
        }
    }
    IconButton(onClick = {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }, modifier=Modifier.size(44.dp).background(color,CircleShape)) {
        Icon(Icons.Filled.Mic,"Record voice note",tint=Color.White)
    }
    val note = file ?: return
    AlertDialog(
        onDismissRequest = { if (!sending) discard() },
        title = { Text(if (recorder != null) "Recording " + elapsed(duration) else "Review voice note") },
        text = {
            Column {
                if (recorder == null && !sending) VoicePlayer(MaterialTheme.colorScheme.primary, (duration+999)/1000) {
                    withContext(Dispatchers.IO) { OpusNote.normalize(note.readBytes()).data }
                }
                if (sending) Text("Sending…")
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !sending,onClick={
                if (recorder != null) finish()
                else {
                    sending = true
                    error = ""
                    scope.launch {
                        try {
                            val response = withContext(Dispatchers.IO) {
                                val clip=try { OpusNote.normalize(note.readBytes()) } catch (_:Exception) {
                                    return@withContext JSONObject().put("error","Invalid recording")
                                }
                                val data = Base64.encodeToString(clip.data,Base64.NO_WRAP)
                                CoreBus.request("messages.voice",JSONObject().put("to",chat)
                                    .put("recording",data).put("seconds",clip.seconds))
                            }
                            if (response.optBoolean("ok") && response.optJSONObject("result")?.has("id")==true) {
                                discard()
                                onSent()
                            } else error = when(response.optString("error")) {
                                "Invalid recording","Invalid voice note","Expected Opus audio" -> "The recording is damaged. Please record again."
                                "Repair link" -> "Not sent. Reopen exwa to repair the link."
                                "Offline" -> "Offline. Reconnect to send this recording."
                                "Media service timed out","Media service unavailable","No WhatsApp media host","Media upload failed",
                                "Invalid media URL","Invalid media response","Missing uploaded media" -> "Voice upload failed before sending. You can retry."
                                "Message rejected" -> "WhatsApp declined this voice message."
                                else -> "Send unconfirmed. Check the conversation before retrying."
                            }
                        } catch (e:kotlinx.coroutines.TimeoutCancellationException) { error="Timed out. Check before retrying." }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "Send unconfirmed. Check the chat before retrying." }
                        finally { sending = false }
                    }
                }
            }) { Text(if (recorder != null) "Stop" else "Send") }
        },
        dismissButton = { TextButton(onClick={ discard() }, enabled = !sending) { Text("Discard") } }
    )
}

internal suspend fun sendActivity(chat:String,state:String) {
    if(!CoreBus.connected) return
    withTimeoutOrNull(1500) {
        runCatching { CoreBus.request("chat.activity",JSONObject().put("chatId",chat).put("state",state)) }
    }
}
