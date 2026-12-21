package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
            Icon(if(type=="pdf")Icons.Default.PictureAsPdf else Icons.Default.InsertDriveFile,null,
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
private fun DocumentBody(content:DocumentPreview?,file:File,state:LazyListState,modifier:Modifier,zoom:DocumentZoom){
    Box(modifier,contentAlignment=Alignment.Center){
        when{
            content==null->CircularProgressIndicator()
            content.picture->SheetImage(file,null,"Image attachment",zoom)
            content.pages>0->LazyColumn(Modifier.fillMaxSize(),state,verticalArrangement=Arrangement.spacedBy(8.dp)){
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
                LazyColumn(Modifier.fillMaxSize().documentPinch(zoom).padding(horizontal=20.dp),state){
                    if(content.note.isNotBlank())item{Text(content.note,Modifier.padding(vertical=10.dp),fontSize=13.sp)}
                    items(content.rows){
                        Text(it,style=MaterialTheme.typography.bodyLarge,fontSize=(16f*zoom.scale).sp,
                            lineHeight=(23f*zoom.scale).sp)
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
    val state=rememberLazyListState()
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
            Column(Modifier.fillMaxSize().safeDrawingPadding()){
                val shape=RoundedCornerShape(26.dp)
                Row(Modifier.padding(horizontal=10.dp,vertical=8.dp).fillMaxWidth()
                    .then(if(liquid)Modifier.glassForeground().glassPanel(shape,dark) else Modifier.background(surface,shape))
                    .padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(close){Icon(Icons.Default.Close,"Close")}
                    Column(Modifier.weight(1f)){
                        Text(title,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        val count=content?.pages?:0
                        Text(if(count>0)"Page "+currentPage+" of "+count else details,
                            fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink.copy(.75f))
                    }
                    if(options.on("forward",default=true))IconButton({forward=true}){Icon(Icons.Default.Forward,"Forward")}
                    if(canExport){
                        IconButton(onClick={
                            runCatching{
                                val intent=documentIntent(context,m,file)
                                context.startActivity(android.content.Intent.createChooser(intent,"Open with"))
                            }.onFailure{context.notice("Couldn’t open this attachment. Try saving it first.")}
                        }){ Icon(Icons.Default.OpenInNew,"Open with another app") }
                        IconButton(save){Icon(Icons.Default.Download,"Save to device")}
                    }
                }
                if(content?.playable==true && problem==null){
                    Box(Modifier.weight(1f).fillMaxWidth().documentPinch(zoom)){
                        InlineClip(file,false,{video=it>0f},{problem=it},zoom)
                    }
                }else DocumentBody(problem?.let{DocumentPreview(note=it.description)}?:content,file,state,
                    Modifier.weight(1f).fillMaxWidth(),zoom)
                if(problem==null && (reflow || content?.picture==true || (content?.pages?:0)>0 || video)){
                    DocumentZoomBar(zoom,dark,Modifier.align(Alignment.CenterHorizontally))
                }
            }
        }
    }
    if(liquid)ExwaGlassRoot(Modifier.fillMaxSize(),content=body) else Box(Modifier.fillMaxSize(),content=body)
    if(forward)ForwardMessage(m){forward=false}
}
