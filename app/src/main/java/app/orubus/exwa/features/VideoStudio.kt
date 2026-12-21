package app.orubus.exwa.features

import app.orubus.exwa.data.rememberDeviceSave
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import androidx.media3.transformer.Composition
import app.orubus.exwa.ui.screens.notice
import java.io.File
import kotlinx.coroutines.*

@androidx.annotation.OptIn(UnstableApi::class)
internal fun usesSoftwareVideo()=android.os.Build.VERSION.SDK_INT==29 &&
    EncoderSelector.DEFAULT.selectEncoderInfos(MimeTypes.VIDEO_H264).firstOrNull()?.name=="c2.android.avc.encoder"

@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun convertVideo(ctx:Context,source:Uri,output:File,hd:Boolean,upload:UploadEncoding?=null,
                                  progress:(Int)->Unit) = withContext(Dispatchers.Main) {
    require(source.scheme=="content" || (source.scheme=="file" &&
        File(requireNotNull(source.path)).canonicalFile.parentFile==ctx.cacheDir.canonicalFile))
    val settings=upload ?: withContext(Dispatchers.IO){
        val meta=android.media.MediaMetadataRetriever()
        try {
            meta.setDataSource(ctx,source)
            val w=meta.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h=meta.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            val angle=meta.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0
            require(w>0 && h>0)
            val scale=minOf(1.0,(if(hd)720.0 else 480.0)/minOf(w,h),(if(hd)1280.0 else 864.0)/maxOf(w,h))
            fun align(x:Int)=((kotlin.math.ceil(x*scale/16).toInt())*16).coerceAtLeast(64)
            val (width,height)=if(angle%180==0)align(w) to align(h) else align(h) to align(w)
            UploadEncoding(width,height,if(hd)2_500_000 else 1_100_000)
        } finally {meta.release()}
    }
    val (width,height,bitrate)=settings
    if(usesSoftwareVideo()) {
        withTimeout(15*60_000L){softwareVideo(ctx,source,output,width,height,bitrate,progress=progress)}
        return@withContext
    }
    val encoder=settings.encoder(ctx)
    val outcome=CompletableDeferred<Unit>()
    val transformer=Transformer.Builder(ctx)
        .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
        .setEncoderFactory(encoder)
        .addListener(object:Transformer.Listener {
            override fun onCompleted(composition:Composition,exportResult:ExportResult) {
                if(exportResult.videoFrameCount>0) outcome.complete(Unit)
                else outcome.completeExceptionally(IllegalArgumentException("No video"))
            }
            override fun onError(composition:Composition,exportResult:ExportResult,exportException:ExportException){
                outcome.completeExceptionally(exportException)
            }
        }).build()
    val edit=EditedMediaItem.Builder(MediaItem.fromUri(source))
        .setEffects(Effects(emptyList(),listOf(Presentation.createForWidthAndHeight(width,height,Presentation.LAYOUT_SCALE_TO_FIT)))).build()
    try {
        transformer.start(edit,output.path)
        val holder=ProgressHolder()
        withTimeout(15*60_000L) {
            while(!outcome.isCompleted) {
                if(transformer.getProgress(holder)==Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress)
                check(output.length()<=512L*1024*1024)
                delay(250)
            }
            outcome.await()
        }
        check(output.length() in 1L..512L*1024*1024)
    } finally {
        if(!outcome.isCompleted)transformer.cancel()
    }
}

@Composable
fun VideoStudio() {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var source by remember {mutableStateOf<Uri?>(null)}
    var hd by remember {mutableStateOf(false)}
    var task by remember {mutableStateOf<Job?>(null)}
    var status by remember {mutableStateOf("")}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri?.scheme=="content"){source=uri;status="Video selected"}
    }
    val save=rememberDeviceSave("video/mp4") {dest->
        val input=source
        if(dest==null || input==null || task!=null)return@rememberDeviceSave
        if(input==dest.picked){ctx.notice("Choose a new file");return@rememberDeviceSave}
        task=scope.launch {
            status="Starting video conversion…"
            try {
                val tmp=File.createTempFile("video-",".mp4",ctx.cacheDir)
                try {
                    convertVideo(ctx,input,tmp,hd){status="Compressing · "+it+"%"}
                    status="Saving…"
                    val size=withContext(Dispatchers.IO){
                        tmp.inputStream().use {src->dest.write(ctx) {src.copyTo(it)}}
                    }
                    status=dest.result+" · "+size/1024+" KB"
                } finally {tmp.delete()}
            } catch(_:TimeoutCancellationException){status="Conversion timed out. Try a shorter clip."}
            catch(e:CancellationException){status="Conversion stopped";throw e}
            catch(_:Exception){status="Conversion failed. Check the video format and available space."}
            finally {task=null}
        }
    }
    Section("Video compressor")
    Text("Convert a video on this device. The MP4 can be up to 512 MB. A smaller source may grow.")
    if(task==null) {
        GlassRow("Higher quality","720p at 2.5 Mbps. Turn off for 480p at 1.1 Mbps.",hd){hd=it}
        Button(onClick={pick.launch(arrayOf("video/*"))}){Text(if(source==null)"Choose video" else "Change video")}
        if(source!=null)Button(onClick={save.launch("exwa-clip.mp4")}){Text("Convert and save")}
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick={task?.cancel()}){Text("Cancel")}
    }
    if(status.isNotEmpty())Text(status)
}
