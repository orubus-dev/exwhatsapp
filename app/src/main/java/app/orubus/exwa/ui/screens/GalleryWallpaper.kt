package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import app.orubus.exwa.Accounts
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The photo picker only grants temporary read access. Persist an account-private,
// orientation-correct copy with a new identifier so previews never use stale pixels.
internal object GalleryWallpaper {
    private val token=Regex("gallery-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    fun isPhoto(name:String)=token.matches(name)
    fun file(context:Context,name:String,slot:Int=Accounts.slot):File? {
        if(!isPhoto(name))return null
        return Accounts.root(context.filesDir,slot).resolve("wallpapers/$name.jpg")
    }
    suspend fun importPhoto(context:Context,uri:Uri,slot:Int):String=withContext(Dispatchers.IO) {
        require(uri.scheme=="content")
        val request=ImageRequest.Builder(context)
            .data(uri).size(2048,2048).scale(Scale.FIT).allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED).build()
        val image=(context.imageLoader.execute(request) as SuccessResult).drawable.toBitmap()
        require(image.width in 1..4096 && image.height in 1..4096)
        val key="gallery-"+UUID.randomUUID()
        val dest=requireNotNull(file(context,key,slot))
        val directory=requireNotNull(dest.parentFile)
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val pending=File.createTempFile("wall-",".part",directory)
        try{
            pending.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG,95,it)) }
            check(pending.renameTo(dest))
            key
        }finally{pending.delete()}
    }
}
