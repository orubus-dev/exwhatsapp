package app.orubus.exwa.ui.screens

import app.orubus.exwa.ui.theme.LocalPal
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

internal data class GalleryEntry(val uri:Uri,val video:Boolean,val seconds:Long,val date:Long,val id:Long)
internal data class Album(val key:String,val name:String,val cover:Uri,val count:Int=1)
internal const val PAGE_SIZE=90
internal fun galleryUri(id:Long,video:Boolean):Uri=ContentUris.withAppendedId(
    if(video)MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,id)

// Stable keyset pagination. Tied timestamps from bulk imports are ordered by _id.
internal suspend fun galleryPage(ctx:Context,album:String?,after:GalleryEntry?):List<GalleryEntry> = withContext(Dispatchers.IO){
    val filters=mutableListOf("media_type IN (1,3)")
    val args=mutableListOf<String>()
    if(after!=null){
        filters.add("(date_added < ? OR (date_added = ? AND _id < ?))")
        args.addAll(listOf(after.date.toString(),after.date.toString(),after.id.toString()))
    }
    when(album){
        null->Unit
        "videos"->filters.add("media_type=3")
        "favorites"->filters.add("is_favorite=1")
        else->{filters.add("bucket_id=?");args.add(album)}
    }
    val rows=ArrayList<GalleryEntry>(PAGE_SIZE)
    requireNotNull(ctx.contentResolver.query(MediaStore.Files.getContentUri("external"),
        arrayOf("_id","media_type","duration","date_added"),filters.joinToString(" AND "),
        args.toTypedArray(),"date_added DESC, _id DESC")).use{c->
        while(rows.size<PAGE_SIZE && c.moveToNext()){
            ensureActive()
            val id=c.getLong(0)
            val video=c.getInt(1)==3
            rows+=GalleryEntry(galleryUri(id,video),video,c.getLong(2)/1000,c.getLong(3),id)
        }
    }
    rows
}

internal class PhotoPage(val album:Album?=null){
    val grid=LazyGridState()
    val rail=LazyListState()
    val items=mutableStateListOf<GalleryEntry>()
    var more by mutableStateOf(true)
    var failure by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
    fun reset(){items.clear();more=true;failure=false;retry++}
}
internal class GalleryState {
    val all=PhotoPage()
    val albumsScroll=LazyListState()
    var albums by mutableStateOf(false)
    var directory by mutableStateOf<List<Album>?>(null)
    var folder by mutableStateOf<PhotoPage?>(null)
    val current get()=folder?:all
    fun show(chooseAlbums:Boolean){albums=chooseAlbums;folder=null}
    fun invalidate(){all.reset();directory=null;folder?.reset()}
}
private suspend fun albumList(ctx:Context)=withContext(Dispatchers.IO){
    val grouped=linkedMapOf<String,Album>()
    val favorites=android.os.Build.VERSION.SDK_INT>=30
    val columns=mutableListOf("_id","media_type","bucket_id","bucket_display_name")
    if(favorites)columns.add("is_favorite")
    requireNotNull(ctx.contentResolver.query(MediaStore.Files.getContentUri("external"),columns.toTypedArray(),
        "media_type IN (1,3)",null,"date_added DESC, _id DESC")).use{cursor->
        while(cursor.moveToNext()){
            ensureActive()
            val video=cursor.getInt(1)==3
            fun add(id:String,label:String){
                val prior=grouped[id]
                grouped[id]=if(prior==null)Album(id,label,galleryUri(cursor.getLong(0),video))
                    else prior.copy(count=prior.count+1)
            }
            if(video)add("videos","Videos")
            if(favorites && cursor.getInt(4)==1)add("favorites","Favorites")
            cursor.getString(2)?.let{add(it,cursor.getString(3)?.takeIf(String::isNotBlank)?:"Other")}
        }
    }
    grouped.values.sortedBy{when(it.key){"favorites"->0;"videos"->1;else->2}}
}

@Composable
internal fun AlbumBrowser(state:GalleryState,modifier:Modifier,themed:Boolean=false){
    val ctx=LocalContext.current
    val pal=LocalPal.current
    val secondary=if(themed)pal.textDim else Color.LightGray
    var failed by remember{mutableStateOf(false)}
    LaunchedEffect(failed){
        if(!failed && state.directory==null)try{state.directory=albumList(ctx)}
        catch(e:CancellationException){throw e}catch(_:Exception){failed=true}
    }
    LazyColumn(modifier,state=state.albumsScroll,contentPadding=PaddingValues(14.dp)){
        item{
            if(failed)TextButton(onClick={failed=false}){Text("Retry albums")}
            else if(state.directory==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            else if(state.directory.isNullOrEmpty())Text("No albums available",color=secondary)
        }
        items(state.directory.orEmpty(),key={it.key}){entry->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if(themed)pal.pill else Color(0xff242426))
                .clickable{state.folder=PhotoPage(entry)}.padding(10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(54.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xff373739)),contentAlignment=Alignment.Center){
                    Icon(Icons.Default.PhotoLibrary,null,tint=secondary)
                    val image by produceState<Any?>(null,entry.cover){
                        value=withContext(Dispatchers.IO){
                            if(android.os.Build.VERSION.SDK_INT>=29)runCatching{
                                ctx.contentResolver.loadThumbnail(entry.cover,android.util.Size(160,160),null)
                            }.getOrNull() else entry.cover
                        }
                    }
                    if(image!=null)coil.compose.AsyncImage(image,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                }
                Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                    Text(entry.name,color=if(themed)pal.text else Color.White,fontSize=16.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(entry.count.toString(),color=secondary,fontSize=13.sp)
                }
                Icon(Icons.Default.ChevronRight,null,tint=secondary)
            }
            Spacer(Modifier.height(3.dp))
        }
    }
}
