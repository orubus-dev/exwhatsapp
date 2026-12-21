package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.glass.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult

@Composable
internal fun DocumentTile(title:String,details:String,file:File?,type:String,thumbnail:ByteArray?,
                          busy:Boolean,failed:Boolean,action:String,tap:Modifier,ink:Color){
    val preview by produceState<Any?>(thumbnail,file,thumbnail,type){
        value=thumbnail
        if(thumbnail==null && file!=null){
            value=when{
                type=="pdf"->withContext(Dispatchers.IO){runCatching{pdfPage(file,0,420)}.getOrNull()}
                type in setOf("jpg","jpeg","png","gif","webp","avif","heif","heic","bmp")->file
                else->null
            }
        }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.copy(.08f)).then(tap)){
        preview?.let{coil.compose.AsyncImage(it,null,Modifier.fillMaxWidth().height(90.dp),
            alignment=Alignment.TopCenter,contentScale=ContentScale.Crop)}
        Row(Modifier.padding(horizontal=10.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(if(type=="pdf")Icons.Default.PictureAsPdf else Icons.AutoMirrored.Filled.InsertDriveFile,null,
                Modifier.size(30.dp),tint=ink)
            Column(Modifier.weight(1f).padding(horizontal=9.dp)){
                Text(title,color=ink,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(if(failed)"Couldn’t open · Tap to retry" else details,color=ink.copy(.8f),fontSize=12.sp)
            }
            if(busy)CircularProgressIndicator(Modifier.size(22.dp),color=ink,strokeWidth=2.dp)
            else Icon(when{failed->Icons.Default.Refresh;file==null->Icons.Default.Download
                else->Icons.Default.ChevronRight},action,tint=ink)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetImage(image:Any,ratio:Float?,label:String,zoom:DocumentZoom){
    BoxWithConstraints(Modifier.fillMaxWidth().then(if(ratio==null)Modifier.fillMaxHeight() else Modifier.aspectRatio(ratio))
        .clipToBounds().pointerInput(image){
            detectTapGestures(onDoubleTap={point->
                if(zoom.scale>1f)zoom.update(1f)
                else zoom.update(2f,Offset(.5f-point.x/size.width,.5f-point.y/size.height))
            })
        }){
        val width=constraints.maxWidth.coerceAtLeast(1).toFloat()
        val height=constraints.maxHeight.coerceAtLeast(1).toFloat()
        val transform=rememberTransformableState{factor,pan,_->
            zoom.update(zoom.scale*factor,Offset(pan.x/width,pan.y/height))
        }
        val modifier=Modifier.fillMaxSize().transformable(state=transform,canPan={zoom.scale>1f}).graphicsLayer{
            scaleX=zoom.scale;scaleY=zoom.scale
            translationX=zoom.offset.x*size.width;translationY=zoom.offset.y*size.height
        }
        if(image is android.graphics.Bitmap)Image(image.asImageBitmap(),label,modifier)
        else coil.compose.SubcomposeAsyncImage(image,label,modifier,error={Text("Image preview unavailable")})
    }
}

@Composable
private fun DocumentBody(content:DocumentPreview?,file:File,state:LazyListState,modifier:Modifier,
                         zoom:DocumentZoom,reader:DocumentReading,padding:PaddingValues){
    Box(modifier,contentAlignment=Alignment.Center){
        when{
            content==null->CircularProgressIndicator()
            content.picture->SheetImage(file,null,"Image attachment",zoom)
            content.pages>0->LazyColumn(Modifier.fillMaxSize(),state,contentPadding=padding,verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(content.pages){n->
                    val bitmap by produceState<android.graphics.Bitmap?>(null,file,n){
                        value=withContext(Dispatchers.IO){runCatching{pdfPage(file,n,2048)}.getOrNull()}
                    }
                    val page=bitmap
                    if(page!=null) SheetImage(page,page.width.toFloat()/page.height,"Page "+(n+1),zoom)
                    else Box(Modifier.fillMaxWidth().aspectRatio(.76f),contentAlignment=Alignment.Center){
                        var error by remember(file,n){mutableStateOf(false)}
                        LaunchedEffect(file,n){kotlinx.coroutines.delay(8000);error=true}
                        if(error)Text("Page unavailable") else CircularProgressIndicator()
                    }
                }
            }
            content.rows.isNotEmpty()->SelectionContainer {
                LazyColumn(Modifier.fillMaxSize().documentPinch(zoom).padding(horizontal=20.dp),state,contentPadding=padding){
                    if(content.note.isNotBlank())item{Text(content.note,Modifier.padding(vertical=10.dp),fontSize=13.sp)}
                    itemsIndexed(content.rows){i,text->
                        val row=i+if(content.note.isNotBlank())1 else 0
                        val active=reader.mode==DocumentMode.Listen && reader.index==row
                        val accent=MaterialTheme.colorScheme.primary
                        val annotated=buildAnnotatedString{
                            append(text)
                            if(active && reader.start in 0 until reader.end && reader.end<=text.length)
                                addStyle(SpanStyle(background=accent.copy(.3f)),reader.start,reader.end)
                        }
                        var layout by remember{mutableStateOf<TextLayoutResult?>(null)}
                        Text(annotated,style=MaterialTheme.typography.bodyLarge,fontSize=(16f*zoom.scale).sp,
                            lineHeight=(23f*zoom.scale).sp,onTextLayout={layout=it})
                        if(active && reader.playing){
                            LaunchedEffect(reader.start,layout){
                                val lines=layout ?: return@LaunchedEffect
                                if(reader.start !in lines.layoutInput.text.indices)return@LaunchedEffect
                                val top=lines.getLineTop(lines.getLineForOffset(reader.start)).toInt()
                                val info=state.layoutInfo
                                val item=info.visibleItemsInfo.firstOrNull{it.index==row} ?: return@LaunchedEffect
                                val height=(info.viewportEndOffset-info.afterContentPadding).coerceAtLeast(1)
                                if(top+item.offset !in 0..(height*4/5))
                                    state.scrollToItem(row,(top-height/3).coerceAtLeast(0))
                            }
                        }
                    }
                }
            }
            else->Column(Modifier.padding(30.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Icon(Icons.Default.Description,null,Modifier.size(48.dp))
                Text(content.note,Modifier.padding(top=12.dp))
            }
        }
    }
}

@Composable
internal fun DocumentViewer(m:Message,file:File,options:ExwaPrefs.Options,title:String,details:String,
                            save:()->Unit,close:()->Unit){
    if(!eligibleMedia(m))return
    val dark=MaterialTheme.colorScheme.surface.luminance()<.5f
    MediaWindow(close,lightSurface=!dark){DocumentContent(m,file,options,title,details,save,close)}
}

@Composable
internal fun DocumentContent(m:Message,file:File,options:ExwaPrefs.Options,title:String,details:String,
                             save:()->Unit,close:()->Unit){
    if(!eligibleMedia(m))return
    val type=mediaSuffix(m)
    val context=LocalContext.current
    val canExport=options.on("export",default=true)
    val content by produceState<DocumentPreview?>(null,file,type){
        value=null
        value=withContext(Dispatchers.IO){runCatching{documentPreview(file,type)}
            .getOrElse{DocumentPreview(note="This document is damaged, protected or unsupported.")}}
    }
    val state=key(file){rememberLazyListState()}
    val reader=rememberDocumentReading(file,content,state,canExport)
    val clear=options.on("clear_display")
    var visible by remember(file){mutableStateOf(true)}
    val view=androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view,visible){
        val original=ViewCompat.getRootWindowInsets(view)
        val bars=if(!visible && original!=null)ViewCompat.getWindowInsetsController(view) else null
        val status=WindowInsetsCompat.Type.statusBars()
        val navigation=WindowInsetsCompat.Type.navigationBars()
        bars?.hide(status or navigation)
        onDispose{
            if(original?.isVisible(status)==true)bars?.show(status)
            if(original?.isVisible(navigation)==true)bars?.show(navigation)
        }
    }
    var lastTap by remember(file){mutableLongStateOf(0L)}
    val toggle={visible=!visible}
    // Observe a short, stationary single tap without consuming a scroll, selection,
    // pinch or double-tap zoom. The controls are siblings outside this hit area.
    val observer=Modifier.pointerInput(file){
        awaitEachGesture{
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            var tap=down.position.x in (size.width*.18f)..(size.width*.82f) &&
                down.position.y in (size.height*.2f)..(size.height*.8f)
            do{
                val event=awaitPointerEvent(PointerEventPass.Initial)
                val p=event.changes.singleOrNull()
                if(p==null || p.id!=down.id || (p.position-down.position).getDistance()>viewConfiguration.touchSlop ||
                    p.uptimeMillis-down.uptimeMillis>=viewConfiguration.longPressTimeoutMillis)tap=false
                if(tap && p!=null && !p.pressed){
                    lastTap=if(lastTap!=0L && p.uptimeMillis-lastTap<=viewConfiguration.doubleTapTimeoutMillis)0L else p.uptimeMillis
                }
            }while(event.changes.any{it.pressed})
        }
    }.semantics{
        customActions=listOf(CustomAccessibilityAction(if(visible)"Hide controls" else "Show controls"){toggle();true})
    }
    val timeout=androidx.compose.ui.platform.LocalViewConfiguration.current.doubleTapTimeoutMillis
    LaunchedEffect(lastTap){
        if(lastTap!=0L){
            kotlinx.coroutines.delay(timeout)
            toggle()
            lastTap=0L
        }
    }
    var panelHeight by remember(file){mutableStateOf(64.dp)}
    val density=LocalDensity.current
    val reflow=content?.rows?.isNotEmpty()==true
    val zoom=remember(file,reflow){DocumentZoom(reflow)}
    var video by remember(file){mutableStateOf(false)}
    var forward by remember(file){mutableStateOf(false)}
    val dark=MaterialTheme.colorScheme.surface.luminance()<.5f
    val liquid=LocalLiquidMode.current
    val ink=MaterialTheme.colorScheme.onSurface
    val surface=MaterialTheme.colorScheme.surfaceContainer
    var problem by remember(file){mutableStateOf<ClipProblem?>(null)}
    val currentPage by remember(state){derivedStateOf{state.firstVisibleItemIndex+1}}
    val body:@Composable BoxScope.()->Unit={
        CompositionLocalProvider(LocalContentColor provides ink){
            val base=if(dark)Color(0xff19191b) else Color(0xfff6f6f6)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(base,if(liquid)lerp(base,ink,.045f) else surface,base))))
            Box(Modifier.fillMaxSize().safeDrawingPadding()){
                val insets=if(visible)PaddingValues(top=82.dp,bottom=panelHeight+8.dp) else PaddingValues(0.dp)
                if(content?.playable==true && problem==null){
                    Box(Modifier.fillMaxSize().padding(insets).documentPinch(zoom)){
                        InlineClip(file,false,{video=it>0f},{problem=it},zoom)
                    }
                }else DocumentBody(problem?.let{DocumentPreview(note=it.description)}?:content,file,state,
                    Modifier.fillMaxSize().then(observer),zoom,reader,insets)
                if(visible){
                    Row(Modifier.padding(horizontal=10.dp,vertical=8.dp).fillMaxWidth()
                        .then(if(clear)Modifier else Modifier.readerSurface(dark)).padding(vertical=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        val button=if(clear)Modifier.readerSurface(dark) else Modifier
                        IconButton(close,modifier=button){Icon(Icons.Default.Close,"Close")}
                        Column(Modifier.weight(1f).padding(horizontal=3.dp).then(if(clear)button.padding(8.dp) else Modifier)){
                            Text(title,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            val count=content?.pages?:0
                            Text(if(count>0)"Page "+currentPage+" of "+count else details,
                                fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink.copy(.75f))
                        }
                        if(options.on("forward",default=true))IconButton({reader.pause();forward=true},modifier=button){Icon(Icons.AutoMirrored.Filled.Forward,"Forward")}
                        if(canExport){
                            IconButton(modifier=button,onClick={
                                reader.pause()
                                runCatching{
                                    val intent=documentIntent(context,m,file)
                                    context.startActivity(android.content.Intent.createChooser(intent,"Open with"))
                                }.onFailure{context.notice("Couldn’t open this attachment. Try saving it first.")}
                            }){ Icon(Icons.AutoMirrored.Filled.OpenInNew,"Open with another app") }
                            IconButton({reader.pause();save()},modifier=button){Icon(Icons.Default.Download,"Save to device")}
                        }
                    }
                    if(problem==null && (reflow || content?.picture==true || (content?.pages?:0)>0 || video)){
                        DocumentControls(reader,zoom,dark,clear,Modifier.align(Alignment.BottomCenter)
                            .heightIn(max=(androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp*.47f).dp).onSizeChanged{panelHeight=with(density){it.height.toDp()}})
                    }
                }
            }
        }
    }
    if(liquid)ExwaGlassRoot(Modifier.fillMaxSize(),content=body) else Box(Modifier.fillMaxSize(),content=body)
    ReaderSettings(reader)
    if(forward)ForwardMessage(m){forward=false}
}
