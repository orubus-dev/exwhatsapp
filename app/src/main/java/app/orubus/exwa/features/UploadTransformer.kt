package app.orubus.exwa.features

import android.content.Context
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.SingleColorLut
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

// Keeping HDR can make Media3 substitute HEVC even when AVC was requested.
// Use the decoder first on recent Android, then the GPU. Never retry an I/O
// error, cancellation, or an unrelated SDR export as a color conversion.
@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun exportUpload(
    ctx:Context, source:Uri, output:File, sequences:List<EditedMediaItemSequence>,
    settings:UploadEncoding, progress:(Int)->Unit, alreadyEncoded:Boolean=false, video:Boolean=true
) = withContext(Dispatchers.Main) {
    suspend fun attempt(composition:Composition, softwareFirst:Boolean=false) {
        val done=CompletableDeferred<Unit>()
        val engine=Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
            .apply { if(!alreadyEncoded)setEncoderFactory(settings.encoder(ctx)) }
            .apply {
                if(softwareFirst) {
                    val decoder=DefaultDecoderFactory.Builder(ctx)
                        .setEnableDecoderFallback(true)
                        .setMediaCodecSelector { mime, secure, tunneling ->
                            MediaCodecSelector.DEFAULT.getDecoderInfos(mime,secure,tunneling)
                                .sortedByDescending { it.softwareOnly }
                        }.build()
                    setAssetLoaderFactory(DefaultAssetLoaderFactory(ctx,decoder,Clock.DEFAULT))
                }
            }
            .addListener(object:Transformer.Listener {
                override fun onCompleted(composition:Composition,exportResult:ExportResult) {
                    if(exportResult.videoFrameCount>0) done.complete(Unit)
                    else done.completeExceptionally(IllegalArgumentException("No video frames"))
                }
                override fun onError(composition:Composition,exportResult:ExportResult,exportException:ExportException) {
                    done.completeExceptionally(exportException)
                }
            }).build()
        try {
            engine.start(composition,output.path)
            val holder=ProgressHolder()
            while(!done.isCompleted) {
                if(engine.getProgress(holder)==Transformer.PROGRESS_STATE_AVAILABLE)progress(holder.progress)
                check(output.length()<=512L*1024*1024)
                delay(250)
            }
            done.await()
            check(output.length() in 1L..512L*1024*1024)
        } finally {
            if(!done.isCompleted)engine.cancel()
        }
    }
    withTimeout(900000L) {
        if(alreadyEncoded || !video) {
            attempt(Composition.Builder(sequences).setTransmuxVideo(alreadyEncoded).build())
            return@withTimeout
        }
        val modes=buildList {
            if(Build.VERSION.SDK_INT>=33)add(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC)
            add(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }
        var transfer:Int?=null
        for(mode in modes) {
            try {
                attempt(Composition.Builder(sequences).setHdrMode(mode).build())
                return@withTimeout
            } catch(e:ExportException) {
                ensureActive()
                if(e.errorCode !in setOf(ExportException.ERROR_CODE_DECODER_INIT_FAILED,
                    ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    ExportException.ERROR_CODE_DECODING_FAILED,
                    ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED))throw e
                transfer=transfer ?: withContext(Dispatchers.IO){hdrTransfer(ctx,source)} ?: throw e
                // Only the private staging file is discarded, never the source.
                check(!output.exists() || output.delete())
                progress(0)
            }
        }
        // Old graphics stacks may have neither decoder tone mapping nor
        // GL_EXT_YUV_target. Decode to a regular texture and map the HDR
        // samples with a lookup table before drawing captions or stickers.
        val lut=withContext(Dispatchers.Default){hdrLut(requireNotNull(transfer))}
        val clip=sequences.first().editedMediaItems.single()
        val effects=Effects(clip.effects.audioProcessors,listOf(lut)+clip.effects.videoEffects)
        val mapped=clip.buildUpon().setEffects(effects).build()
        val tracks=listOf(EditedMediaItemSequence.Builder(mapped).build())+sequences.drop(1)
        attempt(Composition.Builder(tracks)
            .setHdrMode(Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR).build(),softwareFirst=true)
    }
}

private fun hdrTransfer(ctx:Context,source:Uri):Int? {
    val reader=MediaExtractor()
    return try {
        reader.setDataSource(ctx,source,null)
        val track=(0 until reader.trackCount).map(reader::getTrackFormat)
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true } ?:return null
        if(!track.containsKey(MediaFormat.KEY_COLOR_TRANSFER))return null
        track.getInteger(MediaFormat.KEY_COLOR_TRANSFER).takeIf {
            it==MediaFormat.COLOR_TRANSFER_HLG || it==MediaFormat.COLOR_TRANSFER_ST2084
        }
    } finally {reader.release()}
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun hdrLut(transfer:Int):SingleColorLut {
    // BT.2100 HLG or PQ to display light (nits). Compress the highlights
    // and transform BT.2020 primaries to BT.709, preserving neutral grays.
    val n=33
    val light=DoubleArray(n){ i ->
        val x=i.toDouble()/(n-1)
        if(transfer==MediaFormat.COLOR_TRANSFER_HLG) {
            val linear=if(x<=0.5)x*x/3 else (exp((x-0.55991073)/0.17883277)+0.28466892)/12
            1000*linear.pow(1.2)
        } else {
            val p=x.pow(1/78.84375)
            10000*((p-0.8359375).coerceAtLeast(0.0)/(18.8515625-18.6875*p)).pow(1/0.1593017578125)
        }
    }
    fun rgb(r:Double,g:Double,b:Double):Int {
        val scale=1/(70.0+maxOf(r,g,b))
        fun encode(value:Double)=((value*scale).coerceIn(0.0,1.0).pow(1/2.2)*255).roundToInt()
        return Color.rgb(encode(1.6605*r-0.5876*g-0.0729*b),
            encode(-0.1246*r+1.1329*g-0.0083*b),encode(-0.0182*r-0.1006*g+1.1188*b))
    }
    return SingleColorLut.createFromCube(Array(n){r->Array(n){g->IntArray(n){b->rgb(light[r],light[g],light[b])}}})
}
