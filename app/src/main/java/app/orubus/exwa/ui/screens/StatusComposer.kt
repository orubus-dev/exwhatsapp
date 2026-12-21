package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.border
import app.orubus.exwa.data.StatusPrivacy
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.draw.clipToBounds
import app.orubus.exwa.data.StatusDirectory
import app.orubus.exwa.data.statusDirectory
import app.orubus.exwa.Accounts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import app.orubus.exwa.data.Uploads
import app.orubus.exwa.data.Outbox
import app.orubus.exwa.data.CoreBus
import org.json.JSONObject
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.ui.glass.glassPanel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

@Composable
internal fun StatusComposer(onDismiss: () -> Unit, prefs: ExwaPrefs, seed:StatusSeed) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val initialMode=seed.mode
    val gallery=remember{GalleryState()}
    var handedOff by remember{mutableStateOf(false)}
    DisposableEffect(seed){onDispose{if(!handedOff)seed.file?.delete()}}
    var draft by remember { mutableStateOf(if(seed.mode=="text")seed.source?.body.orEmpty() else "") }
    var selection by remember{mutableStateOf(listOfNotNull(seed.uri))}
    var index by remember{mutableIntStateOf(0)}
    var editing by remember{mutableStateOf(seed.uri!=null)}
    val edits=remember{mutableStateMapOf<android.net.Uri,UploadEdit>()}
    var tools by remember{mutableStateOf(false)}
    var friends by remember{mutableStateOf(false)}
    var editFriends by remember{mutableStateOf(false)}
    var mention by remember{mutableStateOf(false)}
    val captions=remember{mutableStateMapOf<android.net.Uri,String>().apply{seed.uri?.let{put(it,seed.source?.body.orEmpty())}}}
    fun start(items:List<android.net.Uri>){
        if(items.isEmpty())return
        edits.keys.retainAll(items.toSet())
        captions.keys.retainAll(items.toSet())
        selection=items.distinct()
        index=0
        editing=true
    }
    var mode by remember {mutableStateOf(initialMode)}
    val attachment=if(editing && mode=="media")selection.getOrNull(index) else null
    val text=when(mode){"media"->attachment?.let{captions[it]}.orEmpty();"voice"->"";else->draft}
    val options=prefs.options.collectAsStateWithLifecycle(initialValue=null).value
    val enabled=seed.source==null && options?.on("drafts",default=true)==true
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if(enabled && draft.isEmpty()) draft=prefs.draftStatus.first()
        ready=enabled
    }
    LaunchedEffect(draft,ready) {
        if(ready && enabled) prefs.setStatusDraft(draft)
    }
    val chunks=remember(text,mode,options?.on("split",default=true)){
        if(mode=="text" && options?.on("split",default=true)==true) statusChunks(text) else listOf(text)
    }
    var part by remember(chunks) {mutableStateOf(0)}
    var voice by remember{mutableStateOf<OpusNote.Clip?>(seed.audio)}
    var recording by remember{mutableStateOf(false)}
    var hd by remember{mutableStateOf(false)}
    var capture by remember{mutableStateOf<android.net.Uri?>(null)}
    val camera=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()){
        if(it)start(listOfNotNull(capture)) else capture?.let{uri->runCatching{context.contentResolver.delete(uri,null,null)}}
        capture=null
    }
    fun photograph(){
        runCatching{
            val dir=java.io.File(context.cacheDir,"captures").apply{mkdirs()}
            dir.listFiles()?.filter{it.name.startsWith("status-") && System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}
            val dest=androidx.core.content.FileProvider.getUriForFile(context,context.packageName+".fileprovider",java.io.File.createTempFile("status-",".jpg",dir))
            capture=dest
            camera.launch(dest)
        }.onFailure{context.notice("Camera unavailable.")}
    }
    val ask=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){
        if(it)photograph() else context.notice("Camera access is off.")
    }
    val pick=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) {
        start(it.filter{u->u.scheme=="content"})
    }
    var result by remember { mutableStateOf<String?>(null) }
    val owner by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    var style by remember {mutableStateOf(-1)}
    val canStyle=options?.on("statusMedia",default=true)==true && mode=="text"
    val design=if(canStyle)cardColors.getOrNull(style) else null
    val content=if(mode=="voice")"" else chunks.getOrElse(part){""}
    var picture by remember(content,design) {mutableStateOf<android.graphics.Bitmap?>(null)}
    var tooLong by remember {mutableStateOf(false)}
    LaunchedEffect(content,design) {
        picture=null
        tooLong=false
        if(design!=null && content.isNotBlank()) {
            kotlinx.coroutines.delay(200)
            picture=withContext(Dispatchers.Default){renderStatusCard(content,design.second)}
            tooLong=picture==null
        }
    }

    var privacy by remember {mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    val slot=remember{Accounts.slot}
    var directory by remember{mutableStateOf<StatusDirectory?>(null)}
    var unavailable by remember{mutableStateOf(false)}
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME){refresh++}
    LaunchedEffect(refresh,friends,options?.get("statusAudience"),options?.get("statusCloseFriends")){
        directory=null
        unavailable=false
        try{directory=prefs.statusDirectory(context,friends)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){unavailable=true}
    }
    if(editFriends)StatusPrivacySheet(prefs,true){editFriends=false;directory=null;refresh++}
    if(mention && attachment!=null){
        var query by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={mention=false},title={Text("Add a name to the caption")},text={
            Column{
                Text("This adds text only. It won’t notify the contact.")
                OutlinedTextField(query,{query=it},placeholder={Text("Search")},singleLine=true)
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=310.dp)){
                    val people=directory?.people.orEmpty().filter{it.name.contains(query,true)}
                    items(people.size){i->Text(people[i].name,Modifier.fillMaxWidth().clickable{
                        captions[attachment]=(text.trimEnd()+" @"+people[i].name+" ").trimStart().take(4096)
                        mention=false
                    }.padding(12.dp))}
                }
            }
        },confirmButton={TextButton(onClick={mention=false}){Text("Close")}})
    }
    if(privacy)StatusPrivacySheet(prefs){privacy=false;refresh++}
    val media=mode=="media"
    val audioMode=mode=="voice"
    val valid=when {
        recording || handedOff -> false
        audioMode -> voice!=null
        media -> attachment!=null
        design!=null -> picture!=null
        else -> content.isNotBlank()
    }
    fun publish(){
        if(!valid || handedOff || slot!=Accounts.slot)return
        val preview=directory ?: return
        if(preview.targets.isEmpty()){if(friends)editFriends=true else privacy=true;return}
        val account=app.orubus.exwa.data.statusOwner(owner)
        if(account.length !in 7..15){result="Waiting for your linked account.";return}
        val batch:List<android.net.Uri?> = if(media)selection.toList() else listOf(null)
        val card=if(design!=null)picture else null
        val data=PendingDraft(account,seed,preview.privacy,preview.targets.toList(),batch,captions.toMap(),
            hd,card,voice,content,if(mode=="text" && seed.source==null && chunks.size==1)draft else null,edits.toMap(),friends)
        if(!StatusStaging.submit(context.applicationContext,data)){
            result="Couldn’t prepare the queue. Please try again."
            return
        }
        if(mode=="text" && part<chunks.lastIndex){part++;return}
        handedOff=true
        onDismiss()
    }

    var fullPreview by remember{mutableStateOf(false)}
    if(fullPreview && picture!=null)FullPage({fullPreview=false},dark=true){
        Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()){
            androidx.compose.foundation.Image(requireNotNull(picture).asImageBitmap(),"Full status card",Modifier.fillMaxSize())
            StatusTool(Icons.Default.Close,"Close preview"){fullPreview=false}
        }
    }
    val background by androidx.compose.animation.animateColorAsState(
        if(media)Color.Black else Color(design?.second ?: 0xff36596b.toInt()),animationSpec=androidx.compose.animation.core.tween(if(app.orubus.exwa.features.LocalMotion.current)185 else 0),label="Canvas")
    val green=if(LocalIos.current)Color(0xff1db657) else Color(0xff25d366)
    val choosingMedia=media && attachment==null
    fun chooseFile(){
        runCatching{pick.launch(arrayOf("image/*","video/*"))}.onFailure{result="No file picker available."}
    }
    fun returnToGrid(){
        if(seed.source!=null || attachment==null){onDismiss();return}
        if(selection.size==1){edits.clear();selection=emptyList()}
        editing=false
        result=null
    }
    if(attachment!=null && seed.source==null)androidx.activity.compose.BackHandler(enabled=!handedOff && !privacy){returnToGrid()}
    if(result!=null)AlertDialog(onDismissRequest={result=null},text={Text(result.orEmpty())},
        confirmButton={TextButton(onClick={result=null}){Text("OK")}})
    if(choosingMedia){
        Column(Modifier.fillMaxSize().background(Color(0xff101011)).windowInsetsPadding(WindowInsets.safeDrawing)){
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp).height(58.dp),verticalAlignment=Alignment.CenterVertically){
                val folder=gallery.folder
                if(folder==null)StatusTool(Icons.Default.Close,"Close",onDismiss)
                else StatusTool(Icons.Default.ChevronLeft,"Back to albums"){gallery.folder=null}
                Spacer(Modifier.weight(1f))
                if(folder!=null)Text(folder.album?.name.orEmpty(),Modifier.widthIn(max=185.dp),maxLines=1,
                    color=Color.White,fontWeight=FontWeight.SemiBold,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                else Row(Modifier.background(Color(0xff262629),CircleShape).padding(3.dp),verticalAlignment=Alignment.CenterVertically){
                    listOf("Photos","Albums").forEachIndexed{i,label->
                        val selected=gallery.albums==(i==1)
                        Text(label,Modifier.clip(CircleShape).background(if(selected)Color(0xff49494d)else Color.Transparent)
                            .clickable{gallery.show(i==1)}.padding(horizontal=12.dp,vertical=7.dp),
                            fontSize=14.sp,color=Color.White,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick={hd=!hd;context.notice(if(hd)"HD photos" else "Standard photos")}){
                    Icon(Icons.Default.Hd,"HD photos",tint=if(hd)green else Color.White)
                }
            }
            if(!gallery.albums)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=10.dp),horizontalArrangement=Arrangement.SpaceEvenly){
                for((key,label,icon) in listOf(Triple("text","Text",Icons.Default.TextFields),Triple("voice","Voice",Icons.Default.Mic),
                    Triple("camera","Camera",Icons.Default.PhotoCamera),Triple("files","Files",Icons.Default.Folder))){
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable{
                        when(key){
                            "files"->chooseFile()
                            "camera"->if(context.checkSelfPermission(android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED)photograph()
                                else ask.launch(android.Manifest.permission.CAMERA)
                            else->mode=key
                        }
                    },horizontalAlignment=Alignment.CenterHorizontally){
                        Icon(icon,null,Modifier.size(46.dp).background(Color(0xff242427),CircleShape).padding(12.dp),tint=Color.White)
                        Text(label,Modifier.padding(vertical=6.dp),fontSize=13.sp,color=Color.White)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)){
                RecentPhotos(true,selection,gallery){start(it);style=-1}
            }
        }
        return
    }
    Box(Modifier.fillMaxSize().background(background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
        .padding(bottom=8.dp)){
    Column(Modifier.fillMaxSize().padding(bottom=if(tools)0.dp else 56.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        if(attachment==null)Row(Modifier.fillMaxWidth().height(54.dp),verticalAlignment=Alignment.CenterVertically){
            StatusTool(Icons.Default.Close,if(attachment!=null && seed.source==null)"Back to gallery" else "Close"){returnToGrid()}
            Spacer(Modifier.weight(1f))
            if(!recording && text.isNotBlank() && !audioMode && options?.on("calendar",default=true)==true)
                StatusTool(Icons.Default.Schedule,"Remind me to post"){calendar(context,"Publish status · "+text)}
            if(design!=null && picture!=null)StatusTool(Icons.Default.Visibility,"Preview status card"){fullPreview=true}
            if(canStyle){
                StatusTool(Icons.Default.Palette,"Change background"){style=if(style==cardColors.lastIndex)-1 else style+1}
            }
            if(seed.source!=null)Text("Reshare",color=Color.White,fontWeight=FontWeight.SemiBold)
            if(voice!=null && seed.source==null)StatusTool(Icons.Default.Delete,"Remove recording"){voice=null}
        }
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            when{
                media->{
                    val uri=requireNotNull(attachment)
                    val video=remember(uri){runCatching{context.contentResolver.getType(uri)?.startsWith("video")==true}.getOrDefault(false)}
                    key(uri){
                        UploadStudio(uri,video,edits[uri]?:UploadEdit(),{edits[uri]=it},{tools=it},::returnToGrid,caption=text){
                            var menu by remember{mutableStateOf(false)}
                            Box{
                                IconButton(onClick={menu=true},modifier=Modifier.size(40.dp)){
                                    Icon(Icons.Default.MoreHoriz,"Media options",tint=Color.White)
                                }
                                DropdownMenu(menu,{menu=false}){
                                    DropdownMenuItem(text={Text(if(hd)"Use standard quality" else "Use HD quality")},onClick={hd=!hd;menu=false})
                                    if(options?.on("calendar",default=true)==true)DropdownMenuItem(text={Text("Remind me to post")},onClick={menu=false;calendar(context,"Publish status · "+text)})
                                    if(seed.source==null)DropdownMenuItem(text={Text("Remove media")},onClick={
                                        menu=false;captions.remove(uri);edits.remove(uri);selection=selection-uri
                                        index=index.coerceAtMost(selection.lastIndex.coerceAtLeast(0))
                                        if(selection.isEmpty())editing=false
                                    })
                                }
                            }
                        }
                    }
                }
                audioMode->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    if(voice==null && !recording)Text("Hold to record · up to 60 seconds",color=Color.White,modifier=Modifier.padding(bottom=16.dp))
                    Surface(shape=RoundedCornerShape(26.dp)){
                        Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                            val clip=voice
                            if(clip!=null)VoicePlayer(MaterialTheme.colorScheme.primary,clip.seconds){clip.data}
                            else VoiceRecorder("status@broadcast",MaterialTheme.colorScheme.primary,{recording=it},false,
                                onClip={voice=it},onSent={},onError={result=it})
                        }
                    }
                }
                else->StatusEntry(text,false){draft=it;result=null}
            }
        }
        if(!tools && media && attachment!=null && selection.size>1){
            val thumbnails=androidx.compose.foundation.lazy.rememberLazyListState()
            LaunchedEffect(index,selection.size){
                if(thumbnails.layoutInfo.visibleItemsInfo.none{it.index==index})thumbnails.scrollToItem(index)
            }
            androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(),state=thumbnails,
                contentPadding=PaddingValues(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                items(selection.size,key={selection[it].toString()}){i->
                    val uri=selection[i]
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(11.dp)).background(Color(0xff303033))
                        .then(if(index==i)Modifier.border(2.dp,green,RoundedCornerShape(11.dp)) else Modifier)
                        .clickable{index=i},contentAlignment=Alignment.BottomEnd){
                        SelectionThumbnail(uri)
                        Text((i+1).toString(),Modifier.padding(3.dp).background(if(index==i)green else Color.Black.copy(.78f),CircleShape)
                            .padding(horizontal=5.dp),fontSize=12.sp,fontWeight=FontWeight.Bold,color=if(index==i)Color.Black else Color.White)
                    }
                }
            }
        }
        if(!tools && media && attachment!=null)Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp)
            .background(Color(0xff101011),CircleShape).border(.7.dp,Color.White.copy(.35f),CircleShape),
            verticalAlignment=Alignment.CenterVertically){
            if(seed.source==null)StatusTool(Icons.Default.AddPhotoAlternate,"Change selection"){editing=false}
            Box(Modifier.weight(1f)){key(attachment){StatusEntry(text,true){captions[attachment]=it.take(4096);result=null}}}
            StatusTool(Icons.Default.AlternateEmail,"Add contact name"){mention=true}
        }
        if(!audioMode && chunks.size>1){
            Row(verticalAlignment=Alignment.CenterVertically){
                IconButton(enabled=part>0,onClick={part--}){Icon(Icons.Default.ChevronLeft,"Previous part",tint=Color.White)}
                Text("Part "+(part+1)+" of "+chunks.size,color=Color.White)
                IconButton(enabled=part<chunks.lastIndex,onClick={part++}){Icon(Icons.Default.ChevronRight,"Next part",tint=Color.White)}
            }
            Text(content,color=Color.White,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if(design!=null)Text(if(tooLong)"Shorten this part or use plain text" else "Shared as a photo",color=Color.White,fontSize=13.sp)

        if(seed.source==null && attachment==null && voice==null && !recording){
            Row(Modifier.padding(vertical=8.dp).background(Color.Black.copy(.35f),CircleShape).horizontalScroll(rememberScrollState()).padding(3.dp)){
                listOf("text" to "Text","media" to "Photo & video","voice" to "Voice").forEach{(key,label)->
                    if(key!="media" || options?.on("statusMedia",default=true)==true)
                        Text(label,fontWeight=FontWeight.SemiBold,fontSize=14.sp,color=Color.White,
                            modifier=Modifier.clip(CircleShape).background(if(mode==key)Color.White.copy(.23f) else Color.Transparent)
                                .clickable{mode=key;result=null}.padding(horizontal=14.dp,vertical=10.dp))
                }
            }
        }
    }
        val book=directory
        val compact=androidx.compose.ui.platform.LocalDensity.current.fontScale>1.1f || androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<380
        if(!tools)Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp).padding(horizontal=12.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f,fill=false).clip(CircleShape).background(if(media && !friends)Color(0xff0c392c) else Color.Black.copy(.48f))
                .clickable(enabled=!recording){if(unavailable)refresh++ else if(friends){directory=null;friends=false}else privacy=true}.padding(horizontal=if(compact)7.dp else 10.dp,vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Default.People,"Status privacy",Modifier.size(19.dp),tint=Color.White)
                Text(when{
                    friends->"Status"
                    unavailable->"Retry"
                    book==null->"Loading…"
                    book.targets.isEmpty()->"Choose"
                    media && book.privacy.mode=="except"->if(compact)"Except "+book.privacy.ids.size else "Status ("+book.privacy.ids.size+" excluded)"
                    media && book.privacy.mode=="only"->"Only "+book.targets.size
                    media->"Status"
                    else->book.privacy.label+" · "+book.targets.size
                },
                    Modifier.padding(horizontal=5.dp).weight(1f,false),fontSize=if(compact)12.sp else 14.sp,color=Color.White,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Icon(Icons.Default.KeyboardArrowDown,null,Modifier.size(18.dp),tint=Color.White)
            }
            Spacer(Modifier.width(8.dp))
            if(media){
                Text("💜 Close friends",Modifier.clip(CircleShape).background(if(friends)Color(0xff0c392c) else Color(0xff1b1b1b))
                    .clickable{
                        if(friends)editFriends=true
                        else{
                            directory=null;friends=true
                            if(StatusPrivacy.parse(options?.get("statusCloseFriends").orEmpty()).ids.isEmpty())editFriends=true
                        }
                    }.padding(horizontal=if(compact)6.dp else 8.dp,vertical=10.dp),fontSize=if(compact)11.sp else 12.sp,color=Color.White,maxLines=1)
                Spacer(Modifier.width(6.dp))
            }
            val active=valid && book!=null && book.targets.isNotEmpty()
            IconButton(onClick={publish()},enabled=active,modifier=Modifier.size(48.dp)
                .background(if(active)green else Color.White.copy(.18f),CircleShape)){
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                    Icon(Icons.Default.Send,"Post status",tint=if(active)Color.Black else Color.White.copy(.65f))
                    if(media && selection.size>1)Text(selection.size.toString(),Modifier.align(Alignment.TopEnd).padding(top=4.dp,end=4.dp)
                        .background(Color.Black,CircleShape).padding(horizontal=5.dp),color=Color.White,fontSize=11.sp,lineHeight=14.sp)
                }
            }
        }
    }
}

@Composable
private fun StatusEntry(text:String,caption:Boolean,change:(String)->Unit){
    val align=if(caption)TextAlign.Start else TextAlign.Center
    val size=when{caption->17;text.length<70->32;text.length<170->25;else->19}
    val style=TextStyle(fontSize=size.sp,lineHeight=(size+6).sp,textAlign=align,
        color=Color.White,fontWeight=if(caption)FontWeight.Normal else FontWeight.SemiBold)
    BasicTextField(text,{change(it.take(20000))},textStyle=style,cursorBrush=SolidColor(Color.White),
        maxLines=if(caption)4 else 12,modifier=Modifier.fillMaxWidth().heightIn(max=if(caption)112.dp else 430.dp)
            .background(if(caption)Color.Transparent else Color.Transparent,RoundedCornerShape(24.dp)).padding(12.dp),
        decorationBox={inner->
            Box(contentAlignment=if(caption)Alignment.CenterStart else Alignment.Center){
                if(text.isEmpty())Text(if(caption)"Add a caption…" else "Type a status",style=style,color=Color.White.copy(.72f))
                inner()
            }
        })
}

@Composable
private fun StatusTool(icon:ImageVector,label:String,act:()->Unit){
    IconButton(onClick=act){Icon(icon,label,Modifier.size(36.dp).background(Color.White.copy(.14f),CircleShape).padding(7.dp),tint=Color.White)}
}

internal fun statusConfirmation(skipped:Int)=when(skipped){
    0->"Status posted."
    1->"Status posted. Skipped 1 unavailable contact."
    else->"Status posted. Skipped "+skipped+" unavailable contacts."
}

internal fun statusFailure(reason:String)=when(reason){
    "Status lookup timeout","Timed out","Status lookup failed","Missing devices"->"Couldn’t reach the WhatsApp device directory. Nothing was sent. Try again."
    "Missing primary device","Repair link"->"Couldn’t verify your own linked account. Nothing was sent. Check your connection."
    "No reachable contacts"->"None of the selected contacts could be reached. Nothing was sent."
    "Missing group keys","Invalid group key","Group key verification failed","Missing recipient key"->"Couldn’t establish a secure connection. Nothing was sent."
    "Offline"->"Offline. Reconnect to post."
    "Check audience","No recipients","Confirm audience"->"No valid audience. Check Status privacy."
    "Incomplete device list"->"Device lookup incomplete. Nothing was sent."
    "Media upload failed","Upload interrupted","Invalid media response","Missing uploaded media","No WhatsApp media host","Missing upload authorization"->
        "Media upload failed before posting. Check your connection."
    "Message rejected"->"WhatsApp rejected this status."
    "Check storage space"->"Free some space to prepare the status."
    "Unsupported file","Unsupported media"->"Choose a photo, MP4 video or recorded voice note."
    "Caption too long"->"Shorten the caption before posting."
    else->"Post unconfirmed. Check My status before retrying."
}

internal fun statusChunks(text:String):List<String> {
    if(text.length<=650) return listOf(text)
    val breaks=java.text.BreakIterator.getCharacterInstance().apply{setText(text)}
    val parts=mutableListOf<String>()
    var start=0
    while(start<text.length){
        val limit=minOf(text.length,start+650)
        val end=if(breaks.isBoundary(limit)) limit else breaks.preceding(limit).takeIf { it>start } ?: breaks.following(limit)
        parts.add(text.substring(start,end))
        start=end
    }
    return parts
}

private val cardColors=listOf("Lagoon" to 0xff194e51.toInt(),"Violet" to 0xff584270.toInt(),
    "Rose" to 0xff873b4b.toInt(),"Ocean" to 0xff2e5078.toInt(),"Forest" to 0xff18553e.toInt())

// Preview and share the very same bitmap. Reject text that would be clipped.
internal fun renderStatusCard(content:String,color:Int):android.graphics.Bitmap? {
    if(content.isBlank() || content.length>650)return null
    val ink=android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color=android.graphics.Color.WHITE
        typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
    }
    for(size in 84 downTo 32 step 4){
        ink.textSize=size.toFloat()
        val lines=android.text.StaticLayout.Builder.obtain(content,0,content.length,ink,900)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f,1.08f).build()
        if(lines.height>1440)continue
        val bitmap=android.graphics.Bitmap.createBitmap(1080,1920,android.graphics.Bitmap.Config.ARGB_8888)
        val canvas=android.graphics.Canvas(bitmap)
        canvas.drawColor(color)
        canvas.translate(90f,(1920-lines.height)/2f)
        lines.draw(canvas)
        return bitmap
    }
    return null
}

internal fun writeCard(ctx:android.content.Context,bitmap:android.graphics.Bitmap):android.net.Uri {
    val folder=java.io.File(ctx.cacheDir,"captures").apply{mkdirs()}
    folder.listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}
    val target=java.io.File.createTempFile("status-",".png",folder)
    target.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}
    return androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".fileprovider",target)
}
