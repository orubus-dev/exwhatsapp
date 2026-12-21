package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidModalBottomSheet as ModalBottomSheet

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.components.*
import app.orubus.exwa.ui.theme.LocalPal
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import java.io.File

@Composable
internal fun ChatPattern(){
    val color=LocalPal.current.text.copy(alpha=if(LocalPal.current.dark).078f else .084f)
    Canvas(Modifier.fillMaxSize()) {
        val step=36.dp.toPx()
        val pen=Stroke(1.dp.toPx())
        for(i in 0..(size.width/step).toInt()+1) for(j in 0..(size.height/step).toInt()+1) {
            val center=Offset((i+if(j%2==0).15f else .65f)*step,(j+.3f)*step)
            val r=step*(.21f+((i*3+j*7)%4)*.034f)
            rotate((i*71+j*37)%90-45f,center) {
                when((i*i+3*j+i*j+2*i)%8){
                    0 -> {
                        drawCircle(color,r,center,style=pen)
                        drawArc(color,20f,140f,false,center-Offset(r*.55f,r*.5f),Size(r*1.1f,r*1.1f),style=pen)
                        for(x in listOf(-.38f,.38f))drawCircle(color,r*.12f,center+Offset(r*x,-r*.28f))
                    }
                    1 -> {
                        drawRoundRect(color,center-Offset(r,r*.7f),Size(r*2,r*1.4f),androidx.compose.ui.geometry.CornerRadius(r*.27f),style=pen)
                        for(x in listOf(-1f,1f))drawLine(color,center+Offset(x*r,-.6f*r),center+Offset(0f,r*.15f),pen.width)
                    }
                    2 -> {
                        drawCircle(color,r*.76f,center,style=pen)
                        drawOval(color,center-Offset(r*1.35f,r*.31f),Size(r*2.7f,r*.62f),style=pen)
                    }
                    3 -> {
                        for(x in 0..2)rotate(60f*x,center){drawLine(color,center-Offset(0f,r),center+Offset(0f,r),pen.width)}
                    }
                    4 -> {
                        drawRoundRect(color,center-Offset(r,.77f*r),Size(2*r,r*1.54f),androidx.compose.ui.geometry.CornerRadius(r*.24f),style=pen)
                        drawCircle(color,r*.44f,center,style=pen)
                        drawCircle(color,r*.10f,center+Offset(.68f*r,-.46f*r))
                    }
                    5 -> {
                        for(x in listOf(-.43f,.43f))drawCircle(color,.29f*r,center+Offset(x*r,r*.5f))
                        for(x in listOf(-.19f,.67f))drawLine(color,center+Offset(x*r,r*.5f),center+Offset(x*r,-r*.8f),pen.width)
                        drawLine(color,center-Offset(r*.19f,r*.8f),center+Offset(r*.67f,-r*.8f),pen.width)
                    }
                    6 -> {
                        drawArc(color,-35f,260f,false,center-Offset(r,r),Size(2*r,2*r),style=pen)
                        drawCircle(color,r*.45f,center,style=pen)
                    }
                    else->{
                        drawCircle(color,r*.78f,center,style=pen)
                        drawLine(color,center,center+Offset(r*.48f,0f),pen.width)
                        drawLine(color,center,center-Offset(0f,r*.51f),pen.width)
                    }
                }
                drawCircle(color,1.6.dp.toPx(),center+Offset(step*.37f,step*.26f))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Attachments(to:String,pasted:Uri?,camera:Boolean,draft:String,close:()->Unit,poll:(()->Unit)?){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val ios=LocalIos.current
    var browse by remember{mutableStateOf(camera)}
    var hd by remember{mutableStateOf(false)}
    val gallery=remember{GalleryState()}
    var film by remember{mutableStateOf(false)}
    var once by remember {mutableStateOf(false)}
    var original by remember{mutableStateOf(false)}
    var copied by remember{mutableStateOf(0L)}
    var document by remember {mutableStateOf(false)}
    var file by remember {mutableStateOf<File?>(null)}
    var selected by remember {mutableStateOf(listOfNotNull(pasted))}
    var index by remember {mutableIntStateOf(0)}
    var caption by remember {mutableStateOf(draft)}
    var busy by remember {mutableStateOf(false)}
    val batch=remember{mutableStateOf(emptyList<Uri>())}
    val edits=remember{mutableStateMapOf<Uri,UploadEdit>()}
    var tools by remember{mutableStateOf(false)}
    val captions=remember{mutableStateMapOf<Uri,String>()}
    fun changeBatch(next:List<Uri>){
        if(next.isNotEmpty() && batch.value.isEmpty() && caption.isNotEmpty()){
            captions[next.first()]=caption
            caption=""
        }
        captions.keys.retainAll(next.toHashSet())
        edits.keys.retainAll(next.toHashSet())
        batch.value=next
    }
    fun cancel(){file?.delete();close()}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){
        busy=false
        val files=it.distinct().filter{u->u.scheme=="content"}
        if(files.isEmpty()){if(!browse)cancel()} else {selected=files;index=0}
    }
    val take=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){
        busy=false
        if(!it){file?.delete();file=null;selected=emptyList();if(!browse)cancel()}
    }
    val record=rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()){
        busy=false
        if(!it){file?.delete();file=null;selected=emptyList();if(!browse)cancel()}
    }
    fun takePhoto(){
        busy=true
        runCatching {
            val dir=File(ctx.cacheDir,"captures").apply{mkdirs()}
            dir.listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}
            val temp=File.createTempFile("capture-",if(film)".mp4" else ".jpg",dir)
            file=temp
            val dest=androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".fileprovider",temp)
            selected=listOf(dest)
            if(film)record.launch(dest) else take.launch(dest)
        }.onFailure {ctx.notice("No camera available.");cancel()}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it)takePhoto() else {ctx.notice("Allow camera access to take a photo.");cancel()}
    }
    fun capture(video:Boolean=false){
        film=video
        busy=true
        if(ctx.checkSelfPermission(android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED) takePhoto()
        else permission.launch(android.Manifest.permission.CAMERA)
    }
    fun returnToGallery(){
        if(!browse){cancel();return}
        // A partial send must never put already staged items back in the picker.
        changeBatch(if(batch.value.isNotEmpty() && !once && !original)selected else emptyList())
        file?.delete();file=null;selected=emptyList();index=0
        caption="";original=false;once=false;document=false
    }
    fun dismiss(){
        if(busy)return
        if(browse && selected.isNotEmpty())returnToGallery()
        else if(browse && !camera){changeBatch(emptyList());browse=false} else cancel()
    }
    fun submit(visual:Boolean){
        if(busy || selected.isEmpty())return
        busy=true
        scope.launch{
            try {
                while(selected.isNotEmpty()){
                    copied=0L
                    val item=stageEdited(ctx,selected.first(),edits[selected.first()],if(visual && !original)captions[selected.first()] ?: caption else "",
                        once && visual && !original,if(document || original)"document" else "",hd=hd){copied=it}
                    if(item.optBoolean("converted"))ctx.notice("Video converted for playback. Send as a document to keep the original.")
                    Uploads.queue(ctx,to,item)
                    edits.remove(selected.first());captions.remove(selected.first())
                    selected=selected.drop(1);index=0
                    caption=""
                }
                ctx.notice("Added to outbox")
                cancel()
            }catch(e:Exception){
                ctx.notice(if(e is IllegalArgumentException && (e.message?.startsWith("Choose")==true || e.message?.startsWith("Free up")==true))e.message!! else "Couldn’t attach this file. Check its format and size.")
            }finally{busy=false}
        }

    }
    val current=selected.getOrNull(index)
    val typeNow=remember(current){current?.let{runCatching{ctx.contentResolver.getType(it)}.getOrNull()}.orEmpty()}
    if(!document && current!=null && (typeNow.startsWith("image/") || typeNow.startsWith("video/"))){
        fun leave(){
            if(!busy)returnToGallery()
        }
        MediaWindow({leave()}){
            val controls=Color.White.copy(.16f)
            val note=captions[current]?:if(index==0)caption else ""
            val short=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480
            Column(Modifier.fillMaxSize().background(Color(0xff141920)).safeDrawingPadding().imePadding()){
                if(!tools)Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(enabled=!busy,onClick={leave()}){Icon(Icons.Filled.Close,"Back",tint=Color.White)}
                    Text(if(selected.size==1)if(typeNow.startsWith("image"))"Photo" else "Video" else (index+1).toString()+" of "+selected.size,
                        Modifier.weight(1f),color=Color.White,fontSize=14.sp,maxLines=1)
                    if(!original)IconButton(enabled=!busy,onClick={hd=!hd;ctx.notice(if(hd)"HD photos and videos" else "Standard photos and videos")}){
                        Icon(Icons.Filled.Hd,"HD photos and videos",tint=if(hd)MaterialTheme.colorScheme.primary else Color.White)
                    }
                    if(selected.size>1)IconButton(enabled=!busy,onClick={
                        edits.remove(current);captions.remove(current);selected=selected.filterNot{it==current};index=index.coerceAtMost(selected.lastIndex)
                    }){Icon(Icons.Filled.DeleteOutline,"Remove from selection",tint=Color.White)}
                    Box{
                        var more by remember{mutableStateOf(false)}
                        IconButton(enabled=!busy,onClick={more=true}){Icon(Icons.Filled.MoreHoriz,"Quality and sending options",tint=Color.White)}
                        DropdownMenu(expanded=more,onDismissRequest={more=false}){
                            DropdownMenuItem(enabled=captions.values.all{it.isBlank()} && caption.isBlank(),text={
                                Text(if(original)"Send as media" else "Send original as document")
                            },onClick={original=!original;once=false;more=false})
                            if(!original && selected.size==1)DropdownMenuItem(text={Text(if(once)"Turn off view once" else "View once")},
                                onClick={once=!once;more=false})
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    if(!original && !busy)key(current){UploadStudio(current,typeNow.startsWith("video/"),edits[current]?:UploadEdit(),
                        {edits[current]=it},{tools=it},caption=note)}
                    else if(busy)CircularProgressIndicator()
                    else if(typeNow.startsWith("image/"))coil.compose.AsyncImage(current,"Photo preview",Modifier.fillMaxSize(),
                        contentScale=androidx.compose.ui.layout.ContentScale.Fit)
                    else key(current){PickedVideo(current,Modifier.fillMaxSize())}
                }
                if(busy){
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Preparing · "+android.text.format.Formatter.formatFileSize(ctx,copied),Modifier.padding(16.dp),color=Color.White)
                }else if(!tools){
                    if(selected.size>1)LazyRow(Modifier.fillMaxWidth().padding(6.dp),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        items(selected.size){n->
                            Box(Modifier.size(if(short)34.dp else 54.dp).clip(RoundedCornerShape(7.dp))
                                .border(if(n==index)2.dp else 0.dp,if(n==index)Color.White else Color.Transparent,RoundedCornerShape(7.dp))
                                .clickable{index=n},contentAlignment=Alignment.BottomEnd){
                                SelectionThumbnail(selected[n])
                                Text((n+1).toString(),Modifier.background(Color.Black.copy(.7f),CircleShape).padding(horizontal=5.dp),
                                    color=Color.White,fontSize=10.sp)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                        if(original)Text("Original as document",Modifier.weight(1f),color=Color.White,fontSize=14.sp)
                        else Row(Modifier.weight(1f).background(controls,RoundedCornerShape(22.dp)).padding(start=14.dp,end=4.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            androidx.compose.foundation.text.BasicTextField(note,{captions[current]=it.take(4096)},
                                Modifier.weight(1f).heightIn(min=42.dp).padding(vertical=9.dp),maxLines=if(short)1 else 3,
                                textStyle=LocalTextStyle.current.copy(color=Color.White,fontSize=14.sp,lineHeight=18.sp),
                                cursorBrush=androidx.compose.ui.graphics.SolidColor(Color.White),
                                decorationBox={edit->Box(contentAlignment=Alignment.CenterStart){
                                    if(note.isEmpty())Text("Add a caption…",color=Color.White.copy(.72f),fontSize=14.sp,maxLines=1)
                                    edit()
                                }})
                            if(selected.size==1)IconButton(onClick={once=!once}){
                                Icon(Icons.Filled.LooksOne,if(once)"Turn off view once" else "View once",
                                    tint=if(once)MaterialTheme.colorScheme.primary else Color.White)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Box{
                            IconButton(modifier=Modifier.size(44.dp).background(MaterialTheme.colorScheme.primary,CircleShape),
                                onClick={submit(true)}){Icon(Icons.Filled.Send,"Send",tint=MaterialTheme.colorScheme.onPrimary)}
                            if(selected.size>1)Text(selected.size.toString(),Modifier.align(Alignment.TopEnd).offset(x=3.dp,y=(-6).dp)
                                .background(Color(0xff162329),CircleShape).padding(horizontal=5.dp),fontSize=10.sp,lineHeight=14.sp,color=Color.White)
                        }
                    }
                }
            }
        }
        return
    }
    val gridSheet=browse && selected.isEmpty() && !busy
    fun openMediaFiles(){
        busy=true
        runCatching{picker.launch(arrayOf("image/*","video/*"))}.onFailure{
            busy=false
            ctx.notice("File picker unavailable.")
        }
    }
    val galleryContent:@Composable ()->Unit={
        ChatGallery(gallery,batch,::changeBatch,captions,hd,{
            hd=!hd
            ctx.notice(if(hd)"HD photos and videos" else "Standard photos and videos")
        },::dismiss,::capture,::openMediaFiles){items,quick->
            selected=items;index=0;document=false
            if(quick)submit(true)
        }
    }
    if(gridSheet && !ios){
        MediaWindow(::dismiss,lightSurface=!LocalPal.current.dark){galleryContent()}
        return
    }
    // An overscroll at the top of the library must not discard a caption or
    // a multi-selection. Back and the header still clear the selection explicitly.
    val sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={next->
        next!=SheetValue.Hidden || (!busy && batch.value.isEmpty())
    })
    ModalBottomSheet(onDismissRequest={if(!busy && batch.value.isEmpty())cancel()},sheetState=sheetState,
        dragHandle=if(gridSheet)null else ({BottomSheetDefaults.DragHandle()}),
        containerColor=if(ios && LocalPal.current.dark)Color(0xff161618) else MaterialTheme.colorScheme.surface,
        shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp)) {
        val sheetView=androidx.compose.ui.platform.LocalView.current
        val immersive=LocalImmersive.current
        LaunchedEffect(sheetView,immersive){
            var view:android.view.View?=sheetView
            while(view!=null){
                val dialog=view as? androidx.compose.ui.window.DialogWindowProvider
                if(dialog!=null){edgeWindow(dialog.window,immersive);break}
                view=view.parent as? android.view.View
            }
        }
        if(gridSheet){
            galleryContent()
            return@ModalBottomSheet
        }
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=if(ios && selected.isEmpty())8.dp else 20.dp).padding(bottom=24.dp)) {
            if(selected.isNotEmpty()) Text("Preview",fontSize=21.sp,fontWeight=FontWeight.Bold)
            val picked=selected.getOrNull(index)
            if(busy) {
                if(copied>0L)Text("Preparing file · "+android.text.format.Formatter.formatFileSize(ctx,copied))
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=20.dp))
            }
            else if(picked==null){
                if(!ios)RecentPhotos{selected=it;index=0;document=false}
                val buttons=listOf("Photos" to Icons.Filled.PhotoLibrary,"Camera" to Icons.Filled.PhotoCamera,"Paste" to Icons.Filled.ContentPaste,
                    "Video" to Icons.Filled.Videocam,"Document" to Icons.Filled.Description,"Audio" to Icons.Filled.Headphones)+
                    if(poll==null)emptyList() else listOf("Reply poll" to Icons.Filled.Poll)
                val columns=if(ios)4 else 3
                val actions=if(ios)buttons+("Albums" to Icons.Filled.PhotoAlbum) else buttons
                actions.chunked(columns).forEach { line->
                    Row(Modifier.fillMaxWidth()) {
                        line.forEach{(label,icon)->
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable{
                                when(label){
                                    "Camera"->capture()
                                    "Albums"->{gallery.show(true);browse=true}
                                    "Photos"->{gallery.show(false);browse=true}
                                    "Paste"->{
                                        val clip=ctx.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                                        val uri=clip?.takeIf{it.itemCount>0 && it.description.hasMimeType("image/*")}?.getItemAt(0)?.uri
                                        if(uri?.scheme=="content") selected=listOf(uri) else ctx.notice("Copy an image first.")
                                    }
                                    "Reply poll"->{close();poll?.invoke()}
                                    else->{
                                        document=label=="Document";busy=true
                                        runCatching{picker.launch(arrayOf(when(label){"Video"->"video/*";"Audio"->"audio/*";else->"*/*"}))}
                                            .onFailure{ctx.notice("File picker unavailable.");cancel()}
                                    }
                                }
                            }.padding(vertical=if(ios)9.dp else 16.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                val hue=androidx.compose.ui.graphics.Color(when(label){
                                    "Photos"->0xFF287BF5;"Camera"->0xFF555A65;"Paste"->0xFF00A675
                                    "Video"->0xFFE14E72;"Document"->0xFF7464D9;"Audio"->0xFFED8429
                                    else->0xFF1498BA
                                })
                                if(ios)Icon(icon,null,Modifier.size(50.dp,34.dp).background(LocalPal.current.text.copy(.09f),CircleShape)
                                    .padding(5.dp),tint=if(label=="Camera")LocalPal.current.text else hue)
                                else Icon(icon,null,Modifier.size(50.dp).background(hue,CircleShape).padding(12.dp),tint=Color.White)
                                Spacer(Modifier.height(6.dp))
                                Text(when{ios && label=="Reply poll"->"Poll";!ios && label=="Document" && LocalDensity.current.fontScale>1.25f->"File";else->label},fontSize=if(ios)10.sp else 14.sp,
                                    lineHeight=if(ios)13.sp else 18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                        }
                        repeat(columns-line.size){Spacer(Modifier.weight(1f))}
                    }
                }
                if(ios)Box(Modifier.fillMaxWidth().height(240.dp)){RecentPhotos(true,chatGrid=true){selected=it;index=0;document=false}}
            }else{
                if(selected.size>1) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                        IconButton(enabled=index>0,onClick={index--}){Icon(Icons.Filled.ChevronLeft,"Previous file")}
                        Text("File "+(index+1)+" of "+selected.size)
                        IconButton(enabled=index<selected.lastIndex,onClick={index++}){Icon(Icons.Filled.ChevronRight,"Next file")}
                        IconButton(onClick={
                            selected=selected.filterNot{it==picked}
                            index=index.coerceAtMost(selected.lastIndex)
                        }){Icon(Icons.Filled.DeleteOutline,"Remove from selection")}
                    }
                }
                val type=remember(picked){runCatching{ctx.contentResolver.getType(picked)}.getOrNull()?:"application/octet-stream"}
                if(type.startsWith("image/"))coil.compose.AsyncImage(picked,"Photo preview",Modifier.fillMaxWidth().height(215.dp))
                else if(type.startsWith("video/") && !document)PickedVideo(picked)
                else {
                    val name by produceState(type,picked) {
                        value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching{ctx.contentResolver.query(picked,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                                null,null,null)?.use {if(it.moveToFirst())it.getString(0) else null}}.getOrNull()?:type
                        }
                    }
                    Text(name,Modifier.padding(vertical=14.dp),maxLines=2,overflow=TextOverflow.Ellipsis)
                }
                val visual=!document && (type.startsWith("image/") || type.startsWith("video/"))
                if(visual && !once && caption.isBlank())Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(original,{original=it})
                    Text(if(selected.size==1)"Send original as a document" else "Send originals as documents")
                }
                if(visual && !original && selected.size==1)Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(once,{once=it});Text("View once")
                }
                if(visual && !original)OutlinedTextField(caption,{caption=it},Modifier.fillMaxWidth(),label={Text("Caption")},maxLines=4)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={returnToGallery()}){Text(if(browse)"Back" else "Cancel")}
                    Button(onClick={
                        submit(visual)
                    }){Text(if(selected.size>1)"Send "+selected.size else "Send")}
                }
            }
        }
    }
}

@Composable
private fun ChatGallery(
    gallery:GalleryState,batch:State<List<Uri>>,changeBatch:(List<Uri>)->Unit,
    captions:MutableMap<Uri,String>,hd:Boolean,toggleHd:()->Unit,dismiss:()->Unit,
    capture:(Boolean)->Unit,openFiles:()->Unit,preview:(List<Uri>,Boolean)->Unit
){
    val ios=LocalIos.current
    // The dialog can keep the previous Activity configuration over rotation.
    // Size against the constraints the sheet actually has after rotation.
    val ime=WindowInsets.ime
    val density=LocalDensity.current
    val keyboard by remember(ime,density){derivedStateOf{ime.getBottom(density)>0}}
    val fraction=if(keyboard)1f else .61f
    val panel=if(ios)Modifier.fillMaxWidth().heightIn(min=450.dp).fillMaxHeight(fraction).navigationBarsPadding()
        else Modifier.fillMaxSize().background(LocalPal.current.surface).safeDrawingPadding()
    Column(panel.imePadding()){
        if(ios)Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.SpaceBetween){
            IconButton(onClick={when{
                gallery.folder!=null->gallery.folder=null
                batch.value.isNotEmpty()->changeBatch(emptyList())
                else->dismiss()
            }},modifier=if(ios)Modifier.padding(4.dp).size(40.dp).background(LocalPal.current.pill,CircleShape) else Modifier){
                Icon(if(gallery.folder!=null)Icons.Filled.ChevronLeft else Icons.Filled.Close,if(gallery.folder==null && batch.value.isNotEmpty())"Clear selection" else "Back",tint=LocalPal.current.text)
            }
            val folder=gallery.folder
            if(folder!=null)Text(folder.album?.name.orEmpty(),Modifier.weight(1f),color=LocalPal.current.text,maxLines=1,overflow=TextOverflow.Ellipsis)
            else if(!ios){
                val label=if(gallery.albums)"Albums" else "Recents"
                Row(Modifier.weight(1f,fill=false).clip(CircleShape)
                    .clickable(onClickLabel=if(gallery.albums)"Show recent media" else "Show albums"){gallery.show(!gallery.albums)}
                    .padding(horizontal=10.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(label,Modifier.weight(1f,fill=false),fontSize=19.sp,lineHeight=24.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=LocalPal.current.text)
                    Icon(if(gallery.albums)Icons.Filled.ArrowDropUp else Icons.Filled.ArrowDropDown,null,tint=LocalPal.current.text)
                }
            }
            else Row(Modifier.weight(1f,fill=false).background(LocalPal.current.pill,CircleShape).padding(3.dp)){
                listOf("Photos","Albums").forEachIndexed{i,label->
                    val active=gallery.albums==(i==1)
                    Text(label,Modifier.weight(1f,fill=false).clip(CircleShape).background(if(active)LocalPal.current.text.copy(.14f) else Color.Transparent)
                        .clickable{gallery.show(i==1)}.padding(horizontal=10.dp,vertical=6.dp),
                        maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=12.sp,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal)
                }
            }
            IconToggleButton(checked=hd,onCheckedChange={toggleHd()},
                modifier=if(ios)Modifier.padding(4.dp).size(40.dp).background(LocalPal.current.pill,CircleShape) else Modifier){
                Icon(Icons.Filled.Hd,"HD photos and videos",tint=if(hd)MaterialTheme.colorScheme.primary else LocalPal.current.text)
            }
        }
        if(ios)Spacer(Modifier.height(6.dp))
        Box(Modifier.weight(1f).fillMaxWidth()){
            RecentPhotos(true,state=gallery,chatGrid=true,batch=batch,change=changeBatch,
                selectionBar={items->
                    GalleryCaption(items,captions[items.first()].orEmpty(),
                        {captions[items.first()]=it.take(4096)},
                        {preview(items,false)},{preview(items,true)})
                },select={preview(it,false)})
        }
        if(batch.value.isEmpty())Row(Modifier.fillMaxWidth().heightIn(min=62.dp).padding(horizontal=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly){
            TextButton(onClick={capture(false)}){LineSymbol("camera",LocalPal.current.text,modifier=Modifier.size(20.dp));Text(" Photo",fontSize=12.sp)}
            TextButton(onClick={capture(true)}){LineSymbol("video",LocalPal.current.text,modifier=Modifier.size(20.dp));Text(" Video",fontSize=12.sp)}
            TextButton(onClick=openFiles){Text("Files",fontSize=12.sp)}
        }
    }
}

internal fun sharedType(types:List<String>):String {
    if(types.isEmpty() || types.any{ !it.contains('/') })return "*/*"
    if(types.distinct().size==1)return types.first()
    val main=types.map{it.substringBefore('/')}.distinct()
    return if(main.size==1)main.first()+"/*" else "*/*"
}

internal fun <T> toggleMedia(items:List<T>,entry:T):List<T> =
    if(entry in items)items-entry else items+entry

internal fun <T> mediaOrder(items:List<T>):Map<T,Int> =
    items.withIndex().associate{it.value to it.index+1}

@Composable
internal fun SelectionThumbnail(uri:Uri){
    val ctx=LocalContext.current
    key(uri){
        val preview by produceState<Any?>(null,uri){
            value=withContext(Dispatchers.IO){
                runCatching {
                    if(android.os.Build.VERSION.SDK_INT>=29)
                        ctx.contentResolver.loadThumbnail(uri,android.util.Size(180,180),null)
                    else if(ctx.contentResolver.getType(uri)?.startsWith("video/")==true){
                        val reader=android.media.MediaMetadataRetriever()
                        try{reader.setDataSource(ctx,uri);reader.previewFrame(180)}finally{reader.release()}
                    }else uri
                }.getOrNull()?:uri
            }
        }
        coil.compose.AsyncImage(preview,null,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
    }
}

@Composable
private fun GalleryCaption(items:List<Uri>,note:String,onNote:(String)->Unit,edit:()->Unit,send:()->Unit){
    val pal=LocalPal.current
    val scheme=MaterialTheme.colorScheme
    val density=LocalDensity.current
    Row(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=7.dp),
        horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(11.dp)).background(pal.pill).clickable(onClick=edit),
            contentAlignment=Alignment.Center){
            SelectionThumbnail(items.first())
            Box(Modifier.fillMaxSize().background(Color.Black.copy(.55f)))
            Icon(Icons.Filled.Edit,"Preview and edit selection",tint=Color.White)
        }
        key(items.first()){
            BasicTextField(note,onNote,Modifier.weight(1f).background(pal.pill,RoundedCornerShape(24.dp))
                .heightIn(min=46.dp).padding(horizontal=14.dp,vertical=10.dp),singleLine=true,
                textStyle=LocalTextStyle.current.copy(color=pal.text,fontSize=15.sp,lineHeight=20.sp),
                cursorBrush=SolidColor(scheme.primary),
                decorationBox={field->Box(contentAlignment=Alignment.CenterStart){
                    if(note.isEmpty())Text("Add a caption…",maxLines=1,overflow=TextOverflow.Ellipsis,color=pal.textDim,fontSize=15.sp)
                    field()
                }})
        }
        Box{
            IconButton(modifier=Modifier.size(48.dp).background(scheme.primary,CircleShape),onClick=send){
                Icon(Icons.Filled.Send,"Send "+items.size+" selected",tint=scheme.onPrimary)
            }
            Text(items.size.toString(),Modifier.align(Alignment.TopEnd).offset(x=4.dp,y=(-5).dp)
                .background(pal.text,CircleShape).border(1.5.dp,scheme.surface,CircleShape)
                .padding(horizontal=7.dp,vertical=3.dp),fontWeight=FontWeight.Bold,color=pal.bg,
                fontSize=with(density){12.dp.toSp()},lineHeight=with(density){15.dp.toSp()})
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun RecentPhotos(gallery:Boolean=false,existing:List<Uri> = emptyList(),state:GalleryState=remember{GalleryState()},chatGrid:Boolean=false,
    batch:State<List<Uri>>?=null,change:((List<Uri>)->Unit)?=null,
    selectionBar:(@Composable (List<Uri>)->Unit)?=null,select:(List<Uri>)->Unit){
    val local=remember{mutableStateOf(existing)}
    val chosen by (batch?:local)
    fun choose(next:List<Uri>){if(batch!=null && change!=null)change(next) else local.value=next}
    val iosPicker=chatGrid && LocalIos.current
    val orderByUri=remember(chosen){mediaOrder(chosen)}
    val haptic=androidx.compose.ui.platform.LocalHapticFeedback.current
    androidx.activity.compose.BackHandler(enabled=chosen.isNotEmpty()){choose(emptyList())}
    val ctx=LocalContext.current
    val level=android.os.Build.VERSION.SDK_INT
    val perms=when{
        level>=34->arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO,android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        level>=33->arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO)
        else->arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    fun allowed()=perms.any{ctx.checkSelfPermission(it)==android.content.pm.PackageManager.PERMISSION_GRANTED}
    var access by remember{mutableStateOf(allowed())}
    var resumed by remember{mutableStateOf(false)}
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){access=allowed();state.invalidate()}
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME){access=allowed();if(resumed)state.invalidate();resumed=true}
    if(!access){
        if(gallery && chatGrid && batch!=null){
            LaunchedEffect(access){if(batch.value.isNotEmpty())choose(emptyList())}
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Icon(Icons.Default.PhotoLibrary,null,Modifier.size(36.dp),tint=LocalPal.current.textDim)
                Text("Allow photo access to see your library here, or choose individual photos and videos from Files.",
                    Modifier.padding(vertical=10.dp),color=LocalPal.current.text,fontSize=14.sp,lineHeight=19.sp,
                    textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                Button(onClick={ask.launch(perms)}){Text("Allow access")}
            }
        }else TextButton(onClick={ask.launch(perms)}){Text("Show recent photos and videos")}
        return
    }
    val page=state.current
    val data=page.items
    val browsing=gallery && state.albums && state.folder==null
    if(gallery && state.albums)androidx.activity.compose.BackHandler{
        if(state.folder!=null)state.folder=null else state.show(false)
    }
    val nearEnd by remember(page){derivedStateOf{
        val last=if(gallery)page.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            else page.rail.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        data.isEmpty() || (last?:0)>=data.size-24
    }}
    LaunchedEffect(page,page.retry,nearEnd,data.size,browsing){
        if(!nearEnd || browsing || !page.more || page.failure)return@LaunchedEffect
        try{
            val entries=galleryPage(ctx,page.album?.key,data.lastOrNull())
            page.more=entries.size==PAGE_SIZE
            data.addAll(entries)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
         catch(_:Exception){page.failure=true}
    }
    @Composable fun cell(item:GalleryEntry){
        val (uri,video)=item
        val order=orderByUri[uri]?:0
        val green=Color(0xff00855a)
        // The square grid already crops its thumbnails. Only round the attachment rail.
        val tile=if(gallery)Modifier.fillMaxWidth().aspectRatio(1f)
            else Modifier.size(100.dp).clip(RoundedCornerShape(10.dp))
        Box(tile.background(LocalPal.current.pill)
            .semantics{stateDescription=if(order>0)"Selected "+order+" of "+chosen.size else "Not selected"}
            .combinedClickable(onLongClickLabel="Select multiple",onLongClick={
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                choose(toggleMedia(chosen,uri))
            },onClick={if(chosen.isEmpty())select(listOf(uri)) else choose(toggleMedia(chosen,uri))})){
            if(video){
                val thumbnail by produceState<android.graphics.Bitmap?>(null,uri){
                    value=withContext(Dispatchers.IO){runCatching{
                        if(android.os.Build.VERSION.SDK_INT>=29)ctx.contentResolver.loadThumbnail(uri,android.util.Size(300,300),null)
                        else android.provider.MediaStore.Video.Thumbnails.getThumbnail(ctx.contentResolver,
                            android.content.ContentUris.parseId(uri),android.provider.MediaStore.Video.Thumbnails.MINI_KIND,null)
                    }.getOrNull()}
                }
                coil.compose.AsyncImage(thumbnail,"Video",Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                Row(Modifier.align(if(iosPicker)Alignment.TopStart else Alignment.BottomStart).padding(4.dp).background(Color.Black.copy(.55f),RoundedCornerShape(5.dp))
                    .padding(horizontal=4.dp,vertical=1.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Filled.Videocam,"Select video",Modifier.size(16.dp),tint=Color.White)
                    item.seconds.takeIf{it>0}?.let{sec->Text(" %d:%02d".format(sec/60,sec%60),color=Color.White,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=with(LocalDensity.current){12.dp.toSp()},lineHeight=with(LocalDensity.current){15.dp.toSp()})}
                }
            }else coil.compose.AsyncImage(uri,"Select photo",Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
            if(order>0 && !iosPicker)Box(Modifier.fillMaxSize().background(Color.White.copy(.47f)))
            if(order>0)Box(Modifier.align(if(iosPicker)Alignment.BottomEnd else Alignment.TopEnd)
                .padding(if(iosPicker)4.dp else 7.dp).height(if(iosPicker)23.dp else 27.dp).widthIn(min=if(iosPicker)23.dp else 27.dp)
                .background(green,CircleShape).border(1.5.dp,Color.White,CircleShape),
                contentAlignment=Alignment.Center){
                with(LocalDensity.current){
                    Text(order.toString(),Modifier.padding(horizontal=4.dp),color=Color.White,
                        fontSize=if(order<100)13.dp.toSp() else 10.dp.toSp(),lineHeight=15.dp.toSp(),fontWeight=FontWeight.Bold)
                }
            }
        }
    }
    Column(if(gallery)Modifier.fillMaxSize() else Modifier.fillMaxWidth()){
        if(!browsing && gallery && !page.more && data.isEmpty() && !page.failure){
            Text("No photos or videos here",Modifier.fillMaxWidth().padding(14.dp),
                color=if(chatGrid)LocalPal.current.textDim else Color.LightGray,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
        if(!browsing && page.failure)TextButton(onClick={page.failure=false;page.retry++}){Text("Retry loading media")}
        if(browsing)AlbumBrowser(state,Modifier.fillMaxWidth().weight(1f),chatGrid)
        else if(gallery)LazyVerticalGrid(state=page.grid,columns=GridCells.Fixed(if(chatGrid && LocalIos.current)4 else 3),horizontalArrangement=Arrangement.spacedBy(2.dp),
            verticalArrangement=Arrangement.spacedBy(2.dp),modifier=Modifier.fillMaxWidth().weight(1f)){
            items(data,key={it.id},contentType={it.video}){cell(it)}
        }else if(data.isNotEmpty())LazyRow(state=page.rail,horizontalArrangement=Arrangement.spacedBy(4.dp),modifier=Modifier.fillMaxWidth().height(104.dp)){
            items(data,key={it.id},contentType={it.video}){cell(it)}
        }
        if(chosen.isNotEmpty() && selectionBar!=null)selectionBar(chosen)
        else if(chosen.isNotEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={choose(emptyList())}){Text("Clear")}
                Text(chosen.size.toString()+" selected",Modifier.weight(1f),textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                    color=if(gallery && !chatGrid)Color.White else LocalPal.current.text,fontSize=14.sp)
                Button(onClick={select(chosen)}){Text("Next")}
            }
        }
    }
}

@Composable
internal fun PickedVideo(uri:Uri,modifier:Modifier=Modifier.fillMaxWidth().height(208.dp)){
    val ctx=LocalContext.current
    val still by produceState<android.graphics.Bitmap?>(null,uri){
        value=withContext(Dispatchers.IO){runCatching{
            val reader=android.media.MediaMetadataRetriever()
            try{
                reader.setDataSource(ctx,uri)
                reader.previewFrame(720)
            }finally{reader.release()}
        }.getOrNull()}
    }
    Box(modifier.background(LocalPal.current.pill,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){
        if(still!=null)coil.compose.AsyncImage(still,"Video preview",Modifier.fillMaxSize())
        else Text("MP4 video selected")
    }
}
