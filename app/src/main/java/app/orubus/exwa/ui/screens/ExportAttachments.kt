package app.orubus.exwa.ui.screens

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import app.orubus.exwa.Accounts
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal fun displayFile(ctx:Context,uri:Uri)=runCatching {
    ctx.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
        if(it.moveToFirst())it.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

// Only match file names explicitly referenced by the transcript. No extraction
// paths come from the archive, and the content stays in this account's storage.
internal object ExportAttachments {
    private const val LIMIT=128L*1024*1024
    private const val TOTAL=640L*1024*1024
    data class Report(val files:Map<String,JSONObject>,val requested:Int)
    fun recover(ctx:Context,uri:Uri,extras:List<Uri>,lines:List<ExportTranscript.Line>):Report {
        val names=lines.mapNotNullTo(hashSetOf()){it.attachment}
        val files=mutableMapOf<String,JSONObject>()
        if(names.isEmpty())return Report(files,0)
        val dir=Accounts.files(ctx).resolve("media/recovered")
        check(dir.mkdirs()||dir.isDirectory)
        var total=0L
        val bytes=ByteArray(65536)
        fun copy(name:String,input:InputStream){
            val ext=name.substringAfterLast('.', "").lowercase()
            val wanted=name in names && name !in files && ext.matches(Regex("[a-z0-9]{1,10}")) &&
                name.length<=180 && ext !in setOf("apk","dex","so","exe","sh")
            val tmp=if(wanted)File.createTempFile("recover-",".tmp",dir)else null
            try{
                val digest=MessageDigest.getInstance("SHA-256")
                var copied=0L
                tmp?.outputStream().use{out->
                    while(true){
                        val n=input.read(bytes)
                        if(n<0)break
                        copied+=n
                        total+=n
                        require(total<=TOTAL && copied<=LIMIT && dir.usableSpace>80L*1024*1024)
                        if(out!=null){out.write(bytes,0,n);digest.update(bytes,0,n)}
                    }
                    out?.fd?.sync()
                }
                if(tmp==null || copied==0L)return
                val key=digest.digest().joinToString(""){"%02x".format(it)}
                val dest=dir.resolve("$key.$ext")
                if(!dest.exists())check(tmp.renameTo(dest))
                check(dest.length()==copied)
                val mime=when(ext){
                    "opus","ogg"->"audio/ogg"
                    "m4a"->"audio/mp4"
                    else->MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?:"application/octet-stream"
                }
                val kind=when{
                    name.startsWith("PTT-",true) || ext=="opus"->"ptt"
                    ext=="webp" && name.startsWith("STK-",true)->"sticker"
                    mime.startsWith("image/")->"image"
                    mime.startsWith("video/")->"video"
                    mime.startsWith("audio/")->"audio"
                    else->"document"
                }
                val meta=JSONObject().put("name",name).put("digest",key).put("ext",ext)
                    .put("kind",kind).put("mime",mime)
                if(kind in setOf("ptt","audio","video"))runCatching{
                    val reader=MediaMetadataRetriever()
                    try{
                        reader.setDataSource(dest.path)
                        val ms=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        if(ms!=null)meta.put("seconds",(ms+999)/1000)
                    }finally{reader.release()}
                }
                files[name]=meta
            }finally{tmp?.delete()}
        }
        val resolver=ctx.contentResolver
        resolver.openInputStream(uri)?.buffered()?.use{stream->
            stream.mark(4)
            val zip=stream.read()==80 && stream.read()==75
            stream.reset()
            if(zip)ZipInputStream(stream).use{entries->
                var count=0
                while(files.size<names.size){
                    val item=entries.nextEntry ?: break
                    require(++count<=5000)
                    copy(item.name.substringAfterLast('/'),entries)
                }
            }
        }
        for(file in extras){
            val name=displayFile(ctx,file)
            if(name in names)resolver.openInputStream(file)?.use{copy(name,it)}
        }
        return Report(files,names.size)
    }
}
