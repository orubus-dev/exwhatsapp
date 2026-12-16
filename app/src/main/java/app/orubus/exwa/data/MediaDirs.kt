package app.orubus.exwa.data

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Auto-creates the exwa media folders the moment the app starts:
 *   Pictures/exwa images · Documents/exwa documents · Movies/exwa videos
 * Downloads and camera captures land in them — visible in every gallery
 * and file manager, exactly like WhatsApp's own folders.
 */
object MediaDirs {

    val FOLDERS = listOf(
        Environment.DIRECTORY_PICTURES to "exwa images",
        Environment.DIRECTORY_DOCUMENTS to "exwa documents",
        Environment.DIRECTORY_MOVIES to "exwa videos"
    )

    fun ensure(ctx: Context): List<Pair<String, Boolean>> = FOLDERS.map { (type, leaf) ->
        runCatching {
            val public = Environment.getExternalStoragePublicDirectory(type)
            File(public, leaf).let { it.mkdirs() || it.isDirectory }
        }.getOrDefault(false) to leaf
    }.map { (ok, leaf) -> leaf to ok }

    /** Absolute path for saving a received media file of the given kind. */
    fun dirFor(kind: String): File {
        val (type, leaf) = when (kind) {
            "image", "sticker" -> Environment.DIRECTORY_PICTURES to "exwa images"
            "video" -> Environment.DIRECTORY_MOVIES to "exwa videos"
            else -> Environment.DIRECTORY_DOCUMENTS to "exwa documents"
        }
        return File(Environment.getExternalStoragePublicDirectory(type), leaf)
    }
}
