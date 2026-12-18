package app.orubus.exwa.ui.screens

import app.orubus.exwa.Accounts

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Base64
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.orubus.exwa.data.Message
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Match the core image pipeline. Authenticate the entire media ciphertext before decoding. */
internal object StickerMedia {
    private const val MAX = 12 * 1024 * 1024
    private val slots = Semaphore(3)
    private val client = OkHttpClient.Builder().followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(20,TimeUnit.SECONDS).build()
    private fun mac(key: ByteArray, vararg pieces: ByteArray): ByteArray {
        val h = Mac.getInstance("HmacSHA256")
        h.init(SecretKeySpec(key, "HmacSHA256"))
        pieces.forEach { h.update(it) }
        return h.doFinal()
    }

    internal fun open(key: ByteArray, bytes: ByteArray, audio: Boolean = false,video:Boolean=false,document:Boolean=false): ByteArray {
        require(key.size == 32 && bytes.size in 26..MAX && (bytes.size - 10) % 16 == 0)
        val prk = mac(ByteArray(32),key)
        val info = (if(document) "WhatsApp Document Keys" else if (audio) "WhatsApp Audio Keys" else if(video) "WhatsApp Video Keys" else "WhatsApp Image Keys").toByteArray()
        val first = mac(prk,info,byteArrayOf(1))
        val second = mac(prk,first,info,byteArrayOf(2))
        val material = first + second + mac(prk,second,info,byteArrayOf(3))
        val iv = material.copyOfRange(0,16)
        val encrypted = bytes.copyOfRange(0,bytes.size-10)
        val expected = mac(material.copyOfRange(48,80),iv,encrypted).copyOf(10)
        require(MessageDigest.isEqual(expected,bytes.copyOfRange(bytes.size-10,bytes.size)))
        return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE,SecretKeySpec(material,16,32,"AES"),IvParameterSpec(iv))
            doFinal(encrypted)
        }
    }

    private fun decode(ctx: Context, bytes: ByteArray): Drawable {
        require(bytes.size in 12..MAX)
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d,meta,_ ->
                require(meta.size.width in 1..2048 && meta.size.height in 1..2048)
                if (maxOf(meta.size.width,meta.size.height)>1024) d.setTargetSampleSize(2)
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
        return BitmapDrawable(ctx.resources,requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)))
    }

    suspend fun load(ctx: Context, msg: Message): Drawable = withContext(Dispatchers.IO) {
        require(msg.kind=="sticker")
        decode(ctx, mediaBytes(ctx, msg))
    }

    suspend fun mediaBytes(ctx: Context, msg: Message): ByteArray = withContext(Dispatchers.IO) {
        val audio = msg.kind == "audio" || msg.kind == "ptt"
        val video=msg.kind=="video"
        val document=msg.kind=="document"
        require((msg.kind in setOf("sticker","image") || video || audio || document) && !msg.deleted && !msg.viewOnce)
        slots.withPermit {
            val meta = JSONObject(msg.meta)
            val root = Accounts.files(ctx).resolve("media").canonicalFile
            val path = meta.optString("localPath").ifBlank { meta.optString("path") }
            if (path.isNotBlank()) {
                val local = File(path).canonicalFile
                if (local.path.startsWith(root.path + File.separator) && local.isFile && local.length() in 1L..MAX.toLong())
                    return@withPermit local.readBytes()
            }
            val direct = meta.getString("directPath")
            val key = Base64.decode(meta.getString("mediaKey"),Base64.DEFAULT)
            require(key.size==32 && direct.startsWith("/") && !direct.startsWith("//") && !direct.contains('\\'))
            val id = MessageDigest.getInstance("SHA-256").digest(key + direct.toByteArray())
            val disk = ctx.cacheDir.resolve(Accounts.scoped("sticker-cipher")).apply { mkdirs() }
            val cache = disk.resolve(Base64.encodeToString(id,Base64.NO_WRAP or Base64.URL_SAFE))
            if (cache.isFile && cache.length() in 26L..MAX.toLong()) {
                val prior = runCatching { open(key,cache.readBytes(),audio,video,document) }.getOrNull()
                if (prior != null) return@withPermit prior
            }
            val request = Request.Builder().url("https://mmg.whatsapp.net$direct")
                .header("Origin","https://web.whatsapp.com").build()
            require(request.url.host=="mmg.whatsapp.net" && request.url.port==443)
            val data = client.newCall(request).execute().use { response ->
                check(response.isSuccessful)
                val source = requireNotNull(response.body)
                require(source.contentLength() <= MAX)
                val buffer = okio.Buffer()
                source.source().use { input ->
                    while (input.read(buffer,8192) != -1L) require(buffer.size<=MAX)
                }
                buffer.readByteArray()
            }
            val plain = open(key,data,audio,video,document)
            // Cache ciphertext only. Old entries may also be evicted by Android.
            runCatching {
                synchronized(this@StickerMedia) {
                    cache.writeBytes(data)
                    val entries = disk.listFiles().orEmpty()
                    var total = entries.sumOf { it.length() }
                    if (total>48L*1024*1024) {
                        for (entry in entries.sortedBy { it.lastModified() }) {
                            val size = entry.length()
                            if (entry.delete()) total-=size
                            if (total<=40L*1024*1024) break
                        }
                    }
                }
            }
            plain
        }
    }
}

@Composable
internal fun StickerView(message: Message) {
    val ctx = LocalContext.current.applicationContext
    var retry by remember(message.id) { mutableIntStateOf(0) }
    var failed by remember(message.id,message.meta,retry) { mutableStateOf(false) }
    var drawable by remember(message.id,message.meta,retry) { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(message.id,message.meta,retry) {
        try { drawable = StickerMedia.load(ctx,message) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val current = drawable
    DisposableEffect(current) {
        (current as? Animatable)?.start()
        onDispose { (current as? Animatable)?.stop() }
    }
    Box(Modifier.size(152.dp),contentAlignment=Alignment.Center) {
        when {
            current != null -> AndroidView(
                factory = { ImageView(it).apply { contentDescription = "Sticker"; scaleType=ImageView.ScaleType.FIT_CENTER } },
                update = { it.setImageDrawable(current) }, modifier=Modifier.size(152.dp))
            failed -> TextButton(onClick={retry++}) { Text("Sticker unavailable · Retry") }
            else -> CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
        }
    }
}
