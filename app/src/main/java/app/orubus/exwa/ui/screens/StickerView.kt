package app.orubus.exwa.ui.screens

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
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
    // Allocation budget for legacy in-memory decoders only. File transfers bypass it.
    private val MAX=(Runtime.getRuntime().maxMemory()/10).coerceIn(4L*1024*1024,48L*1024*1024).toInt()
    private val slots = Semaphore(3)
    private val client = OkHttpClient.Builder().followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(20,TimeUnit.SECONDS).build()
    private fun mac(key: ByteArray, vararg pieces: ByteArray): ByteArray {
        val h = Mac.getInstance("HmacSHA256")
        h.init(SecretKeySpec(key, "HmacSHA256"))
        pieces.forEach { h.update(it) }
        return h.doFinal()
    }

    private fun keyMaterial(key:ByteArray,audio:Boolean,video:Boolean,document:Boolean):ByteArray{
        val prk = mac(ByteArray(32),key)
        val info = (if(document) "WhatsApp Document Keys" else if (audio) "WhatsApp Audio Keys" else if(video) "WhatsApp Video Keys" else "WhatsApp Image Keys").toByteArray()
        val first = mac(prk,info,byteArrayOf(1))
        val second = mac(prk,first,info,byteArrayOf(2))
        return first + second + mac(prk,second,info,byteArrayOf(3))
    }

    // User-initiated downloads. Never return a plaintext file before checking
    // the complete authenticated envelope. Use only private, per-slot storage.
    internal fun unpackFile(key:ByteArray,encrypted:File,dest:File,kind:String){
        val n=encrypted.length()-10
        require(key.size==32 && n>=16 && n%16==0L)
        val material=keyMaterial(key,kind=="audio" || kind=="ptt",kind=="video",kind=="document")
        val iv=material.copyOfRange(0,16)
        val tag=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(material,48,32,"HmacSHA256"));update(iv)}
        val buffer=ByteArray(65536)
        encrypted.inputStream().use{input->
            var left=n
            while(left>0){
                val count=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(count>0)
                tag.update(buffer,0,count)
                left-=count
            }
            val sent=ByteArray(10)
            java.io.DataInputStream(input).readFully(sent)
            require(MessageDigest.isEqual(tag.doFinal().copyOf(10),sent))
            input.channel.position(0)
            val cipher=Cipher.getInstance("AES/CBC/PKCS5Padding").apply{
                init(Cipher.DECRYPT_MODE,SecretKeySpec(material,16,32,"AES"),IvParameterSpec(iv))
            }
            left=n
            dest.outputStream().use{out->
                while(left>0){
                    val count=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                    require(count>0)
                    cipher.update(buffer,0,count)?.let{out.write(it)}
                    left-=count
                }
                out.write(cipher.doFinal())
            }
        }
    }

    private val pendingDownloads=Array(32){kotlinx.coroutines.sync.Mutex()}
    internal fun statusPrefix(m:Message)="story-"+m.ts+"-"+
        java.util.UUID.nameUUIDFromBytes(m.storyKey().toByteArray()).toString()+"-"

    // Original files in the user's library and ordinary chat downloads are never touched.
    // Trim only our own completed status cache entries. The cap is an eviction policy.
    internal fun pruneStories(folder:File,rows:List<Message>,now:Long,maxBytes:Long=256L*1024*1024){
        val forbidden=rows.filter{it.deleted || it.viewOnce}.mapTo(hashSetOf()){statusPrefix(it)}
        val files=folder.listFiles()?.filter{it.isFile && it.name.startsWith("story-")}?:return
        var size=0L
        for(file in files.sortedByDescending{it.lastModified()}){
            val stamp=file.name.substringAfter("story-").substringBefore('-').toLongOrNull()?:continue
            val expired=now-stamp>=86400000L
            val length=file.length()
            if(expired || forbidden.any{file.name.startsWith(it)} || (size>0L && length>maxBytes-size))file.delete()
            else size+=length
        }
    }

    private fun cacheTarget(ctx:Context,m:Message,direct:String,key:ByteArray):File {
        val dir=ctx.cacheDir.resolve(Accounts.scoped("playback")).apply{mkdirs()}
        val id=MessageDigest.getInstance("SHA-256").digest(key+direct.toByteArray())
        val prefix=if(m.chatId=="status@broadcast")statusPrefix(m) else ""
        return dir.resolve(prefix+Base64.encodeToString(id,Base64.NO_WRAP or Base64.URL_SAFE)+"."+cachedMediaSuffix(m))
    }

    // Only completed, authenticated downloads can have this name. Never inspect partial files.
    internal fun cached(ctx:Context,m:Message,meta:JSONObject):File? {
        if(m.deleted || m.viewOnce)return null
        localMedia(ctx,meta.optString("localPath"))?.let{return it}
        localMedia(ctx,meta.optString("path"))?.let{return it}
        val direct=meta.optString("directPath").takeIf{it.startsWith("/")}?:return null
        val key=runCatching{Base64.decode(meta.optString("mediaKey"),Base64.DEFAULT)}.getOrNull()?:return null
        if(key.size!=32)return null
        return localMedia(ctx,cacheTarget(ctx,m,direct,key).path)
    }

    internal suspend fun mediaFile(ctx:Context,m:Message,previewOnly:Boolean=false,
        previewBudget:Long=AUTO_PREVIEW_BYTES,preload:StatusPreload?=null,
        stream:((VerifiedVideo)->Unit)?=null):File=withContext(Dispatchers.IO){
        if(preload!=null)require(previewOnly && m.chatId=="status@broadcast" && previewBudget<=STATUS_PRELOAD_BYTES)
        if(previewOnly)require(previewBudget in 1L..(16L*1024*1024))
        require(!m.viewOnce && !m.deleted && m.kind in setOf("image","video","audio","ptt","sticker","document"))
        val meta=JSONObject(m.meta)
        val local=localMedia(ctx,meta.optString("localPath").ifBlank{meta.optString("path")})
        if(local!=null)return@withContext local
        val direct=meta.getString("directPath")
        val key=Base64.decode(meta.getString("mediaKey"),Base64.DEFAULT)
        require(key.size==32 && direct.startsWith("/") && !direct.startsWith("//") && !direct.contains(92.toChar()))
        val request=Request.Builder().url("https://mmg.whatsapp.net"+direct).header("Origin","https://web.whatsapp.com").build()
        require(request.url.host=="mmg.whatsapp.net" && request.url.port==443)
        val cached=cacheTarget(ctx,m,direct,key)
        val dir=requireNotNull(cached.parentFile)
        pendingDownloads[Math.floorMod(cached.name.hashCode(),pendingDownloads.size)].withLock {
        slots.withPermit{
            if(cached.isFile && cached.length()>0){
                if(m.chatId=="status@broadcast")cached.setLastModified(System.currentTimeMillis())
                return@withPermit cached
            }
            val encrypted=File.createTempFile("in-",".part",dir)
            val plain=File.createTempFile("out-",".part",dir)
            var progressive:VerifiedVideo?=null
            var complete=false
            try{
                if(!previewOnly && m.kind=="video" && stream!=null){
                    progressive=VerifiedVideo.create(meta,encrypted,cached,keyMaterial(key,false,true,false))
                    progressive?.let(stream)
                }
                if(preload!=null)check(preload.stillEligible())
                val http=preload?.client(client) ?: client.newBuilder().callTimeout(1,TimeUnit.HOURS).readTimeout(90,TimeUnit.SECONDS).build()
                http.newCall(request).execute().use{res->
                    check(res.isSuccessful)
                    val body=requireNotNull(res.body)
                    val reserve=16L*1024*1024
                    if(previewOnly)require(body.contentLength()<=previewBudget+32)
                    require(body.contentLength()<=0 || body.contentLength()<(dir.usableSpace-reserve)/2)
                    body.byteStream().use{input->
                        encrypted.outputStream().use{out->
                            val buf=ByteArray(65536)
                            var total=0L
                            while(true){
                                currentCoroutineContext().ensureActive()
                                val size=input.read(buf)
                                if(size<0)break
                                total+=size
                                if(previewOnly)require(total<=previewBudget+32)
                                if(preload!=null && total%1048576<size)preload.checkNetwork()
                                if(total%4194304<size)require(dir.usableSpace>total+reserve)
                                out.write(buf,0,size)
                                if(progressive!=null && total%VerifiedVideo.CHUNK<size)progressive.advanced(total)
                            }
                        }
                    }
                }
                unpackFile(key,encrypted,plain,m.kind)
                if(preload!=null){
                    preload.checkNetwork()
                    check(preload.stillEligible())
                }
                currentCoroutineContext().ensureActive()
                require(plain.length()>0 && plain.renameTo(cached))
                complete=true
                cached
            }finally{progressive?.finish(complete);encrypted.delete();plain.delete()}
        }
        }
    }

    internal fun open(key: ByteArray, bytes: ByteArray, audio: Boolean = false,video:Boolean=false,document:Boolean=false): ByteArray {
        require(key.size == 32 && bytes.size in 26..MAX && (bytes.size - 10) % 16 == 0)
        val material=keyMaterial(key,audio,video,document)
        val iv = material.copyOfRange(0,16)
        val encrypted = bytes.copyOfRange(0,bytes.size-10)
        val expected = mac(material.copyOfRange(48,80),iv,encrypted).copyOf(10)
        require(MessageDigest.isEqual(expected,bytes.copyOfRange(bytes.size-10,bytes.size)))
        return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE,SecretKeySpec(material,16,32,"AES"),IvParameterSpec(iv))
            doFinal(encrypted)
        }
    }

    internal fun decode(ctx: Context, bytes: ByteArray): Drawable {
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

@Composable
internal fun StickerPreview(bytes:ByteArray?,modifier:Modifier){
    if(bytes==null)return
    if(!AnimatedSticker.animated(bytes) || Build.VERSION.SDK_INT<28){
        coil.compose.AsyncImage(bytes,"Sticker preview",modifier)
        return
    }
    val ctx=LocalContext.current
    val drawable by produceState<Drawable?>(null,bytes){
        value=withContext(Dispatchers.Default){runCatching{StickerMedia.decode(ctx,bytes)}.getOrNull()}
    }
    val current=drawable
    val motion=app.orubus.exwa.features.LocalMotion.current
    androidx.lifecycle.compose.LifecycleStartEffect(current,motion){
        if(motion)(current as? Animatable)?.start()
        onStopOrDispose{(current as? Animatable)?.stop()}
    }
    AndroidView(factory={ImageView(it).apply{
        contentDescription="Animated sticker preview"
        scaleType=ImageView.ScaleType.FIT_CENTER
    }},update={it.setImageDrawable(current)},modifier=modifier)
}
