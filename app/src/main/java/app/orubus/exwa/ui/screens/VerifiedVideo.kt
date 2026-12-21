package app.orubus.exwa.ui.screens

import android.net.Uri
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

// Only ordinary videos with sender-supplied segment tags enter this path.
// No partial plaintext file is created. The last block and any unverified
// range always wait for normal full-file verification and atomic promotion.
internal class VerifiedVideo private constructor(
    private val encrypted: File,
    val target: File,
    val length: Long,
    private val keys: ByteArray,
    private val tags: ByteArray
) {
    companion object {
        const val CHUNK=65536
        fun create(meta: JSONObject, encrypted: File, target: File, keys: ByteArray): VerifiedVideo? {
            val length=meta.optLong("fileLength")
            if(length !in (CHUNK+1L)..2147483648L || keys.size<80) return null
            val encoded=meta.optString("streamingSidecar")
            if(encoded.isBlank() || encoded.length>450000) return null
            val tags=runCatching{Base64.decode(encoded,Base64.DEFAULT)}.getOrNull() ?: return null
            if(tags.size%10!=0 || tags.size/10L !in (length/CHUNK)..(length/CHUNK+1))return null
            return VerifiedVideo(encrypted,target,length,keys,tags)
        }
    }
    private val lock=java.lang.Object()
    private var received=0L
    private var finished=false
    private var failed=false
    private var waitForFile=false
    fun advanced(bytes:Long)=synchronized(lock){
        received=bytes
        lock.notifyAll()
    }
    fun finish(success:Boolean)=synchronized(lock){
        finished=true
        failed=!success || target.length()!=length
        keys.fill(0)
        lock.notifyAll()
    }

    // A seek requests the containing chunk without exposing any earlier
    // unauthenticated bytes. The network producer runs on an independent IO job.
    fun block(index: Int): ByteArray {
        val start=index.toLong()*CHUNK
        require(start in 0 until length)
        val end=start+CHUNK
        synchronized(lock){
            while(!finished) {
                if(!waitForFile && end<length && received>=end){
                    try {
                        val iv=keys.copyOfRange(0,16)
                        val buf=ByteArray(CHUNK)
                        RandomAccessFile(encrypted,"r").use {
                            if(start>0){it.seek(start-16);it.readFully(iv)}
                            it.readFully(buf)
                        }
                        val mac=Mac.getInstance("HmacSHA256")
                        mac.init(SecretKeySpec(keys,48,32,"HmacSHA256"))
                        mac.update(iv)
                        if(MessageDigest.isEqual(mac.doFinal(buf).copyOf(10),tags.copyOfRange(index*10,index*10+10))){
                            val cipher=Cipher.getInstance("AES/CBC/NoPadding")
                            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(keys,16,32,"AES"),IvParameterSpec(iv))
                            return cipher.doFinal(buf)
                        }
                    }catch(_:java.security.GeneralSecurityException){
                        // The full-file verifier is the fallback for vendor codec errors.
                    }
                    waitForFile=true
                }
                try {lock.wait()} catch(_:InterruptedException){throw InterruptedIOException()}
            }
            if(failed)throw IOException("Video transfer interrupted")
            val bytes=ByteArray(minOf(CHUNK.toLong(),length-start).toInt())
            RandomAccessFile(target,"r").use{it.seek(start);it.readFully(bytes)}
            return bytes
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun source(): ProgressiveMediaSource = ProgressiveMediaSource.Factory { Reader(this) }
        .createMediaSource(MediaItem.fromUri("memory:///stream.mp4"))

    @androidx.annotation.OptIn(UnstableApi::class)
    private class Reader(val video:VerifiedVideo): BaseDataSource(false) {
        private var position=0L
        private var end=0L
        private var blockIndex=-1
        private var buffer=ByteArray(0)
        private var uri:Uri?=null
        override fun getUri():Uri?=uri
        override fun open(spec:DataSpec):Long {
            transferInitializing(spec)
            if(spec.position !in 0..video.length)throw IOException("Invalid video position")
            position=spec.position
            end=if(spec.length==C.LENGTH_UNSET.toLong())video.length
                else position+minOf(spec.length,video.length-position)
            uri=spec.uri
            transferStarted(spec)
            return end-position
        }
        override fun read(dst:ByteArray,offset:Int,length:Int):Int {
            if(length==0)return 0
            if(position>=end)return C.RESULT_END_OF_INPUT
            val index=(position/CHUNK).toInt()
            if(index!=blockIndex){
                buffer.fill(0)
                buffer=video.block(index)
                blockIndex=index
            }
            val from=(position%CHUNK).toInt()
            val count=minOf(length,buffer.size-from,(end-position).coerceAtMost(CHUNK.toLong()).toInt())
            buffer.copyInto(dst,offset,from,from+count)
            position+=count
            bytesTransferred(count)
            return count
        }
        override fun close(){
            buffer.fill(0)
            blockIndex=-1
            if(uri!=null){uri=null;transferEnded()}
        }
    }
}
