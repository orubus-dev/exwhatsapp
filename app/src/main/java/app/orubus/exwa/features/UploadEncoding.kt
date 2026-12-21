package app.orubus.exwa.features

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import kotlin.math.sqrt

/** Dimensions are upright and already cropped. Both editor and plain sends use one encode. */
internal data class UploadEncoding(val width:Int,val height:Int,val bitrate:Int) {
    // Budget for AAC passthrough and muxing overhead. The actual output is checked too.
    fun worthEncoding(bytes:Long,durationMs:Long,sound:Boolean):Boolean {
        val estimated=durationMs.toDouble()*(bitrate+if(sound)192_000 else 0)/8_000
        return estimated<=bytes*.80
    }

    // Hardware VBR can overshoot. Keep the playable source if savings are negligible.
    fun keepResult(original:Long,encoded:Long)=encoded>0 && encoded<=original*.90

    @androidx.annotation.OptIn(UnstableApi::class)
    fun encoder(ctx:Context)=DefaultEncoderFactory.Builder(ctx)
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build()).build()

    companion object {
        fun forUpload(w:Int,h:Int,hd:Boolean,software:Boolean=false):UploadEncoding {
            require(w>0 && h>0)
            val longest=when{software->864;hd->1920;else->1280}
            val pixels=when{software->864*480;hd->1920*1080;else->1280*720}
            val scale=minOf(1.0,longest.toDouble()/maxOf(w,h),sqrt(pixels.toDouble()/w/h))
            val step=if(software)16 else 2
            fun align(n:Int)=((n*scale).toInt()/step*step).coerceAtLeast(64)
            val width=align(w)
            val height=align(h)
            // Preserve detail on small clips without spending a full 1080p budget on them.
            val rate=if(hd)4_500_000 else 2_400_000
            val relativePixels=width.toDouble()*height/(if(hd)1920*1080 else 1280*720)
            return UploadEncoding(width,height,(rate*sqrt(relativePixels)).toInt().coerceAtLeast(450_000))
        }
    }
}
