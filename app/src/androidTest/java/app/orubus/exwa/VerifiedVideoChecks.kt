package app.orubus.exwa

import android.os.Bundle
import android.util.Base64
import app.orubus.exwa.ui.screens.VerifiedVideo
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

// Synthetic fixture only. No network, user keys or media involved.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun android.app.Instrumentation.verifiedVideoChecks(root:File,out:Bundle){
    val input=File.createTempFile("seg",".enc",root)
    val output=File.createTempFile("seg",".mp4",root)
    val workers=java.util.concurrent.Executors.newSingleThreadExecutor()
    try {
        val n=VerifiedVideo.CHUNK
        val data=ByteArray(n*2+1000)
        val sample=context.assets.open("gradient.mp4").use{it.readBytes()}
        check(sample.size<n-8)
        // The MP4 has complete playable samples and a trailing free-space box.
        // The second and last chunks are deliberately absent at first render.
        java.nio.ByteBuffer.wrap(data).put(sample).putInt(data.size-sample.size).put("free".toByteArray())
        val keys=ByteArray(96){it.toByte()}
        val cipher=Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(keys,16,32,"AES"),IvParameterSpec(keys,0,16))
        val encrypted=cipher.doFinal(data)
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keys,48,32,"HmacSHA256"))
        fun tag(index:Int):ByteArray {
            if(index==0)mac.update(keys,0,16) else mac.update(encrypted,index*n-16,16)
            mac.update(encrypted,index*n,minOf(n,encrypted.size-index*n))
            return mac.doFinal().copyOf(10)
        }
        val meta=JSONObject().put("fileLength",data.size)
            .put("streamingSidecar",Base64.encodeToString(tag(0)+tag(1)+tag(2),Base64.NO_WRAP))
        check(VerifiedVideo.create(JSONObject(),input,output,keys)==null)
        val video=requireNotNull(VerifiedVideo.create(meta,input,output,keys.copyOf()))
        input.writeBytes(encrypted.copyOf(n))
        video.advanced(n.toLong())
        check(workers.submit<ByteArray>{video.block(0)}.get(3,TimeUnit.SECONDS).contentEquals(data.copyOf(n)))
        val frame=java.util.concurrent.CountDownLatch(1)
        lateinit var player:androidx.media3.exoplayer.ExoPlayer
        lateinit var texture:android.graphics.SurfaceTexture
        lateinit var surface:android.view.Surface
        runOnMainSync {
            texture=android.graphics.SurfaceTexture(false)
            surface=android.view.Surface(texture)
            player=androidx.media3.exoplayer.ExoPlayer.Builder(targetContext).build()
            player.addListener(object:androidx.media3.common.Player.Listener{
                override fun onRenderedFirstFrame(){frame.countDown()}
            })
            player.setVideoSurface(surface)
            player.volume=0f
            player.setMediaSource(video.source())
            player.prepare()
            player.play()
        }
        val early=frame.await(7,TimeUnit.SECONDS)
        check(input.length()==n.toLong() && output.length()==0L)
        try {check(early){"No video frame before the rest of the transfer"}}
        finally {
            if(!early)video.finish(false)
            runOnMainSync {player.release();surface.release();texture.release()}
        }
        out.putString("earlyVideoFrame","passed")
        val second=workers.submit<ByteArray>{video.block(1)}
        Thread.sleep(60)
        check(!second.isDone)
        input.appendBytes(encrypted.copyOfRange(n,n*2))
        video.advanced(2L*n)
        check(second.get(3,TimeUnit.SECONDS).contentEquals(data.copyOfRange(n,n*2)))
        val last=workers.submit<ByteArray>{video.block(2)}
        output.writeBytes(data)
        video.finish(true)
        check(last.get(3,TimeUnit.SECONDS).contentEquals(data.copyOfRange(n*2,data.size)))
        val bad=requireNotNull(VerifiedVideo.create(meta,input,output,keys.copyOf()))
        encrypted[200]=0
        encrypted[201]=(encrypted[201].toInt() xor 1).toByte()
        input.writeBytes(encrypted)
        bad.advanced(encrypted.size.toLong())
        val rejected=workers.submit<Boolean>{try{bad.block(0);false}catch(_:java.io.IOException){true}}
        Thread.sleep(60)
        check(!rejected.isDone)
        bad.finish(false)
        check(rejected.get(3,TimeUnit.SECONDS))
        out.putString("progressiveVideo","passed")
    }finally{
        workers.shutdownNow()
        input.delete()
        output.delete()
    }
}
