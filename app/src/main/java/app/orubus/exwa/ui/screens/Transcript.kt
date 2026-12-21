package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.Message
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal object OfflineSpeech {
    private val gate=Mutex()
    private const val MODEL="vosk-model-small-en-us-0.15"
    private const val SHA="30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"

    private suspend fun modelDir(ctx:Context):File {
        val dir=ctx.noBackupFilesDir.resolve(MODEL)
        if(dir.resolve(".ready").isFile)return dir
        val hash=MessageDigest.getInstance("SHA-256")
        ctx.assets.open(MODEL+".zip").buffered().use {raw->
            val buf=ByteArray(65536)
            while(true) {
                currentCoroutineContext().ensureActive()
                val n=raw.read(buf)
                if(n<0)break
                hash.update(buf,0,n)
            }
        }
        check(hash.digest().joinToString(""){"%02x".format(it)}==SHA)
        ZipInputStream(ctx.assets.open(MODEL+".zip").buffered()).use {zip->
            while(true) {
                currentCoroutineContext().ensureActive()
                val entry=zip.nextEntry ?: break
                if(entry.isDirectory)continue
                val f=dir.resolve(entry.name.removePrefix(MODEL+"/")).canonicalFile
                require(f.path.startsWith(dir.canonicalPath+File.separator))
                f.parentFile?.mkdirs()
                f.outputStream().use {zip.copyTo(it)}
            }
        }
        dir.resolve(".ready").writeText(SHA)
        return dir
    }

    // writeWave emits canonical 16-bit little-endian PCM. Downmix before Vosk.
    internal suspend fun transcribe(ctx:Context,wav:File):String=withContext(Dispatchers.IO) {
        gate.withLock {
            RandomAccessFile(wav,"r").use { input->
                input.seek(22)
                val channels=java.lang.Short.reverseBytes(input.readShort()).toInt()
                val rate=Integer.reverseBytes(input.readInt())
                require(channels in 1..2 && rate in 16000..48000 && wav.length()-44 in 1L..rate*channels*2L*300)
                input.seek(44)
                val text=StringBuilder()
                fun append(json:String) {
                    val words=JSONObject(json).optString("text").trim()
                    if(words.isNotEmpty())text.append(words).append(' ')
                }
                Model(modelDir(ctx).absolutePath).use {model->
                    Recognizer(model,rate.toFloat()).use {r->
                        val buffer=ByteArray(8192*channels)
                        while(true){
                            currentCoroutineContext().ensureActive()
                            val size=input.read(buffer)
                            if(size<0)break
                            require(size%(2*channels)==0)
                            if(channels==2) {
                                val shorts=java.nio.ByteBuffer.wrap(buffer).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                for(i in 0 until size/4)shorts.put(i,((shorts.get(i*2)+shorts.get(i*2+1))/2).toShort())
                            }
                            if(r.acceptWaveForm(buffer,size/channels))append(r.result)
                        }
                        append(r.finalResult)
                    }
                }
                text.toString().trim()
            }
        }
    }
}

@Composable
internal fun TranscriptButton(msg:Message,review:((String)->Unit)?=null) {
    if(msg.deleted || msg.viewOnce || msg.kind !in listOf("audio","ptt"))return
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var recognized by remember(msg.id){mutableStateOf(false)}
    var result by remember(msg.id){mutableStateOf<String?>(null)}
    var job by remember(msg.id){mutableStateOf<Job?>(null)}
    TextButton(onClick={
        if(job!=null)job?.cancel()
        else job=scope.launch {
            recognized=false
            try {
                val text=withContext(Dispatchers.IO) {
                    val wav=File.createTempFile("speech-",".wav",ctx.cacheDir)
                    try {
                        writeWave(StickerMedia.mediaBytes(ctx,msg),wav)
                        OfflineSpeech.transcribe(ctx,wav)
                    } finally {wav.delete()}
                }
                recognized=text.isNotBlank()
                result=text.ifEmpty{"No clear English speech found."}
            } catch(e:CancellationException){throw e}
            catch(_:LinkageError){result="Offline speech model unavailable on this device."}
            catch(_:Exception){result="Audio unavailable or unsupported. Try a voice note up to five minutes."}
            finally {job=null}
        }
    }) {Text(if(job==null)"Transcribe offline · English" else "Transcribing… Tap to cancel")}
    result?.let {text->
        AlertDialog(onDismissRequest={result=null},title={Text("On-device transcript")},
            text={Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {Text(text)}
                Text("Automatic transcripts may contain mistakes.",style=MaterialTheme.typography.labelSmall)
                if(recognized && review!=null)TextButton(onClick={result=null;review(text)}) {
                    Text("Review in Orubus before sending")
                }
            }},confirmButton={TextButton(onClick={result=null}){Text("Done")}})
    }
}
