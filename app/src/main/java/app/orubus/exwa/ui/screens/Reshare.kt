package app.orubus.exwa.ui.screens

import android.content.Context
import android.net.Uri
import app.orubus.exwa.data.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray

internal data class StatusSeed(val mode:String,val source:Message?=null,val file:File?=null,
    val uri:Uri?=null,val audio:OpusNote.Clip?=null,val initialText:String="",val extraUris:List<Uri> = emptyList())

internal fun Message.canReshare(opts:ExwaPrefs.Options,now:Long)=
    kind=="status" && !deleted && !viewOnce && now-ts in 0 until 86400000L &&
    !opts.concealed(ownerKey()) && !opts.concealed(sender) && !opts.on("private",ownerKey()) &&
    (fromMe || sender.isNotBlank())

internal suspend fun allowedReshare(ctx:Context,prefs:ExwaPrefs,m:Message):Boolean{
    val time=System.currentTimeMillis()
    val opts=prefs.options.first()
    val hidden=JSONArray(prefs.vaultChats.first())
    return m.canReshare(opts,time) &&
        (0 until hidden.length()).none{HistoryReader.base(hidden.getString(it))==m.ownerKey()} &&
        HistoryReader(ctx).statusFeed(time).any{it.storyKey()==m.storyKey() && it.canReshare(opts,time)}
}

internal suspend fun prepareReshare(ctx:Context,m:Message,kind:String,data:File?):StatusSeed=withContext(Dispatchers.IO){
    if(data==null){
        require(m.body.isNotBlank())
        return@withContext StatusSeed("text",m)
    }
    if(kind=="audio"){
        require(data.length() in 1L..(8L*1024*1024))
        val bytes=data.readBytes()
        require(String(bytes,0,minOf(bytes.size,4),Charsets.US_ASCII)=="OggS")
        val seconds=org.json.JSONObject(m.meta).optInt("seconds").coerceAtLeast(1)
        return@withContext StatusSeed("voice",m,audio=OpusNote.Clip(bytes,seconds))
    }
    require(kind=="image" || kind=="video")
    val dir=File(ctx.cacheDir,"captures").apply{mkdirs()}
    val dest=File.createTempFile("status-repost-",if(kind=="video")".mp4" else ".jpg",dir)
    try{
        data.inputStream().use{input->dest.outputStream().use{out->input.copyTo(out,65536)}}
        val uri=androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".fileprovider",dest)
        StatusSeed("media",m,dest,uri)
    }catch(e:Throwable){dest.delete();throw e}
}
