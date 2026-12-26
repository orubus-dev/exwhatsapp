package app.orubus.exwa

import android.app.Instrumentation
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import app.orubus.exwa.data.VideoUpload
import app.orubus.exwa.ui.screens.UploadEdit
import app.orubus.exwa.ui.screens.renderMovie
import java.io.File
import org.json.JSONObject

// Synthetic 10-bit HLG color bars with motion and an audio test tone.
internal suspend fun Instrumentation.checkVideoUpload(out:Bundle) {
    val ctx=targetContext
    val input=File.createTempFile("hlg-source-", ".mp4",ctx.cacheDir)
    val output=File.createTempFile("hlg-output-", ".mp4",ctx.cacheDir)
    fun inspect(file:File,video:String,sound:Boolean) {
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val formats=(0 until extractor.trackCount).map(extractor::getTrackFormat)
            val track=formats.first { it.getString(MediaFormat.KEY_MIME)==video }
            val transfer=if(track.containsKey(MediaFormat.KEY_COLOR_TRANSFER))track.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else null
            if(video==MediaFormat.MIMETYPE_VIDEO_HEVC) check(transfer==MediaFormat.COLOR_TRANSFER_HLG)
            else check(transfer!=MediaFormat.COLOR_TRANSFER_HLG && transfer!=MediaFormat.COLOR_TRANSFER_ST2084)
            check(formats.any { it.getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_AUDIO_AAC }==sound)
        } finally { extractor.release() }
    }
    try {
        context.assets.open(if(android.os.Build.HARDWARE.startsWith("ranchu")) "hlg8.mp4" else "hlg83.mp4").use { src->input.outputStream().use { src.copyTo(it) } }
        inspect(input,MediaFormat.MIMETYPE_VIDEO_HEVC,true)
        input.copyTo(output,overwrite=true)
        val info=JSONObject().put("mime","video/mp4")
        VideoUpload.prepare(ctx,output,info,true)
        inspect(output,MediaFormat.MIMETYPE_VIDEO_AVC,true)
        check(info.getBoolean("converted") && info.getInt("height")>info.getInt("width"))
        check(info.getString("thumbnail").isNotEmpty() && info.getString("stagedHash").length==64)
        out.putString("hlgVideoAndAudio","passed")
        output.delete()
        renderMovie(ctx,Uri.fromFile(input),true,UploadEdit(muted=true,turns=1),output,false)
        VideoUpload.prepare(ctx,output,info,false,rendered=true)
        inspect(output,MediaFormat.MIMETYPE_VIDEO_AVC,false)
        check(info.getInt("width")>info.getInt("height"))
        out.putString("hlgEditedAndMuted","passed")
        context.assets.open("gradient.mp4").use { src->input.outputStream().use { src.copyTo(it) } }
        val original=input.readBytes()
        VideoUpload.prepare(ctx,input,JSONObject().put("mime","video/mp4"),false)
        check(input.readBytes().contentEquals(original) || input.length()<=original.size)
        out.putString("sdrUpload","passed")
    } finally {
        input.delete()
        output.delete()
    }
}
