package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidModalBottomSheet as ModalBottomSheet

import android.net.Uri
import android.content.Context
import android.media.MediaMetadataRetriever as Metadata
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.ExwaPrefs
import kotlinx.coroutines.*
import java.io.File

private fun trackInfo(ctx:Context,uri:Uri):TrackPick?=runCatching{
    require(uri.scheme=="content")
    val m=Metadata()
    try{
        m.setDataSource(ctx,uri)
        fun field(i:Int)=m.extractMetadata(i).orEmpty().trim().take(110)
        require(field(Metadata.METADATA_KEY_HAS_AUDIO)=="yes")
        val duration=field(Metadata.METADATA_KEY_DURATION).toLong()
        require(duration>=1000)
        val title=field(Metadata.METADATA_KEY_TITLE).ifBlank{
            ctx.contentResolver.query(uri,arrayOf("_display_name"),null,null,null)?.use{
                if(it.moveToFirst())it.getString(0) else null
            }?:"Audio"
        }
        TrackPick(uri,title,field(Metadata.METADATA_KEY_ARTIST),field(Metadata.METADATA_KEY_GENRE).ifBlank{"Other"},duration)
    }finally{m.release()}
}.getOrNull()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicLibrary(current:TrackPick?,duration:Long,photo:Boolean,close:()->Unit,apply:(TrackPick?,Long)->Unit){
    val ctx=LocalContext.current
    val store=remember{ctx.getSharedPreferences(Accounts.scoped("sound-library"),Context.MODE_PRIVATE)}
    val songs=remember{mutableStateListOf<TrackPick>()}
    var stars by remember{mutableStateOf(store.getStringSet("stars",emptySet()).orEmpty().toSet())}
    val moods=remember{mutableStateMapOf<String,String>()}
    var search by remember{mutableStateOf("")}
    var filter by remember{mutableStateOf("Suggested")}
    var focus by remember{mutableStateOf(current)}
    var length by remember{mutableLongStateOf(duration)}
    var playing by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val player=remember{androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build()}
    DisposableEffect(player){onDispose{player.release()}}
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE){playing=false;player.pause()}
    LaunchedEffect(playing,focus,length){
        val song=focus
        if(playing && song!=null){
            player.setMediaItem(androidx.media3.common.MediaItem.fromUri(song.uri),song.offset)
            player.prepare();player.play()
            delay(minOf(length,song.length-song.offset));playing=false
        }else player.pause()
    }
    fun include(t:TrackPick){
        if(songs.none{it.uri==t.uri})songs.add(t)
        moods[t.uri.toString()]=store.getString("mood."+t.uri,"Unsorted").orEmpty()
    }
    LaunchedEffect(Unit){
        current?.let{include(it)}
        val saved=store.getStringSet("selected",emptySet()).orEmpty().toList()
        for(u in saved){withContext(Dispatchers.IO){trackInfo(ctx,Uri.parse(u))}?.let{include(it)}}
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        scope.launch{
            for(uri in uris){
                val t=withContext(Dispatchers.IO){trackInfo(ctx,uri)}
                if(t==null){ctx.notice("Choose a playable audio file.");continue}
                runCatching{
                    ctx.contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    store.edit().putStringSet("selected",store.getStringSet("selected",emptySet()).orEmpty()+uri.toString()).apply()
                }
                include(t)
                if(uri==uris.first()){focus=t;search="";filter="Suggested"}
            }
        }
    }
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.87f).imePadding().padding(horizontal=14.dp)){
            OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),singleLine=true,shape=CircleShape,
                leadingIcon={Icon(Icons.Default.Search,null)},placeholder={Text("Search songs or artists")})
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(f in listOf("Suggested","Mood","Genre","Starred"))FilterChip(selected=filter==f,onClick={filter=f},label={Text(f,fontSize=12.sp)},shape=CircleShape,
                    colors=FilterChipDefaults.filterChipColors(selectedContainerColor=Color(0xff12573c),selectedLabelColor=Color.White))
            }
            TextButton(onClick={playing=false;pick.launch(arrayOf("audio/*"))}){
                Icon(Icons.Default.LibraryMusic,null);Text("  Add music from this phone")
            }
            val matches=songs.filter{(filter!="Starred" || it.uri.toString() in stars) &&
                (it.title+" "+it.artist+" "+it.genre+" "+moods[it.uri.toString()]).contains(search,true)}
            val groups=matches.groupBy{when(filter){"Genre"->it.genre;"Mood"->moods[it.uri.toString()].orEmpty();else->""}}
            LazyColumn(Modifier.weight(1f).fillMaxWidth()){
                if(matches.isEmpty())item{Text(if(songs.isEmpty())"Choose songs you can share to build your music library." else "No matching songs",Modifier.padding(vertical=14.dp))}
                groups.forEach{(group,tracks)->
                    if(group.isNotEmpty())item{Text(group,style=MaterialTheme.typography.titleMedium)}
                    items(tracks,key={it.uri.toString()}){song->
                        val key=song.uri.toString()
                        Row(Modifier.fillMaxWidth().clickable{focus=song;playing=true}.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                            Icon(if(song.uri==focus?.uri)Icons.Default.GraphicEq else Icons.Default.MusicNote,null)
                            Column(Modifier.weight(1f).padding(start=10.dp)){
                                Text(song.title,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text(song.artist.ifBlank{song.genre},style=MaterialTheme.typography.bodySmall)
                            }
                            if(filter=="Mood")TextButton(onClick={
                                val values=listOf("Unsorted","Calm","Happy","Energy","Romantic","Sad")
                                moods[key]=values[(values.indexOf(moods[key])+1)%values.size]
                                store.edit().putString("mood."+key,moods[key]).apply()
                            }){Text("Change mood")}
                            IconButton(onClick={stars=if(key in stars)stars-key else stars+key;store.edit().putStringSet("stars",stars).apply()}){
                                Icon(if(key in stars)Icons.Default.Star else Icons.Default.StarBorder,"Star")
                            }
                        }
                    }
                }
            }
            focus?.let{t->
                Text(t.title,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text("Start "+clipClock(t.offset)+"   •   "+clipClock(length)+if(t.offset+length>t.length)"   •   Loops" else "")
                Slider(t.offset.toFloat(),{playing=false;focus=t.copy(offset=it.toLong())},valueRange=0f..(t.length-500).toFloat())
                if(photo)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    for(sec in listOf(5,10,15,30))FilterChip(length==sec*1000L,{length=sec*1000L},label={Text("$sec s")})
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick={playing=!playing}){Icon(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,"Preview music")}
                    if(current!=null)TextButton(onClick={apply(null,length)}){Text("Remove")}
                    Spacer(Modifier.weight(1f))
                    Button(onClick={apply(t,length)}){Text("Use song")}
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtLibrary(close:()->Unit,insert:(Decal)->Unit,allowMusic:Boolean=true,tool:(String)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val options by remember{ExwaPrefs(ctx)}.options.collectAsState(initial=null)
    val files by produceState<Map<String,File>>(emptyMap()){value=withContext(Dispatchers.IO){StickerPack.index(folder(ctx))}}
    var search by remember{mutableStateOf("")}
    var tab by remember{mutableStateOf("Stickers")}
    fun photo(uri:Uri){
        scope.launch{
            val b=withContext(Dispatchers.IO){runCatching{readPhoto(ctx,uri,768)}.getOrNull()}
            if(b!=null)insert(Decal(sticker=b)) else ctx.notice("Unable to open that photo.")
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->uri?.let{photo(it)}}
    val emojis="😀 😂 🥹 😍 😭 🤣 🫶 🥰 😘 ✨ 💚 ❤️ 👑 🧡 🔥 💫 🌅 🥳 🤍 😎 💯 🥲 🥺 😅 🤩 👀 🦋 💕 🤗 👍".split(" ")
    val now=remember{System.currentTimeMillis()}
    val tools=listOf("Add yours",clockText(now),"🕒","Location","Photo","Music","Question","Reaction").filter{allowMusic || it!="Music"}
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxHeight(.89f).padding(horizontal=12.dp).imePadding()){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                listOf("Emoji","Stickers").forEach{t->FilterChip(tab==t,{tab=t},label={Text(t)},shape=CircleShape)}
            }
            OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),placeholder={Text("Search stickers or packs")},singleLine=true,shape=CircleShape)
            LazyColumn(Modifier.fillMaxWidth().weight(1f)){
                if(tab=="Emoji"){
                    items(emojis.filter{it.contains(search)}.chunked(5)){row->
                        Row{for(e in row)Text(e,Modifier.weight(1f).clickable{insert(Decal(e,scale=2.6f))}.padding(vertical=12.dp),fontSize=30.sp)}
                    }
                }else{
                    items(tools.filter{it.contains(search,true)}.chunked(3)){row->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterHorizontally)){
                            for(t in row)AssistChip(onClick={when(t){
                                "Photo"->pick.launch(arrayOf("image/*"))
                                "Music"->tool("Music")
                                "🕒"->{
                                    val cal=java.util.Calendar.getInstance()
                                    val hour=(cal.get(java.util.Calendar.HOUR)+11)%12
                                    val offset=if(cal.get(java.util.Calendar.MINUTE)>=30)12 else 0
                                    insert(Decal(String(Character.toChars(0x1f550+hour+offset)),scale=3f))
                                }
                                clockText(now)->insert(Decal(t,color=android.graphics.Color.BLACK,backing=2))
                                else->tool(t)
                            }},label={Text(t,fontSize=13.sp)},shape=RoundedCornerShape(13.dp),
                                colors=AssistChipDefaults.assistChipColors(containerColor=Color.White,labelColor=Color(0xff171918)))
                        }
                    }
                    item{Text("Labels and stickers are added to the picture.",style=MaterialTheme.typography.bodySmall)}
                    val groups=linkedMapOf("Recent" to files.keys.take(5),"Favorites" to files.keys.filter{options?.on("star","sticker:"+it)==true})
                    files.keys.groupBy{options?.get("pack","sticker:"+it).orEmpty().ifBlank{"My stickers"}}.forEach{(name,ids)->groups[name]=ids}
                    groups.forEach{(name,ids)->
                        if(ids.isNotEmpty() && name.contains(search,true)){
                            item{Text(name,Modifier.padding(vertical=10.dp))}
                            items(ids.chunked(5)){row->
                                Row(Modifier.fillMaxWidth()){
                                    for(id in row){
                                        val f=files.getValue(id)
                                        coil.compose.AsyncImage(f,"Sticker",Modifier.fillParentMaxWidth(.2f).aspectRatio(1f).padding(3.dp)
                                            .clickable{photo(Uri.fromFile(f))})
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
