package app.orubus.exwa.ui.screens

import android.Manifest
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.SystemClock
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.io.File

@Composable
private fun LensControl(icon:ImageVector,label:String,enabled:Boolean=true,action:()->Unit){
    IconButton(action,Modifier.size(46.dp).background(Color(0xb4111417),CircleShape),enabled=enabled){
        Icon(icon,label,tint=if(enabled)Color.White else Color.Gray)
    }
}

@Composable
internal fun ExwaCamera(video:Boolean,close:()->Unit,gallery:()->Unit,picked:(List<Uri>)->Unit,captured:(File,Uri)->Unit){
    val ctx=LocalContext.current
    val owner=LocalLifecycleOwner.current
    fun allowed(permission:String)=ctx.checkSelfPermission(permission)==PERMISSION_GRANTED
    var granted by remember{mutableStateOf(allowed(Manifest.permission.CAMERA))}
    var foreground by remember{mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var mode by remember{mutableStateOf(if(video)"Video" else "Photo")}
    var front by remember{mutableStateOf(false)}
    var torch by remember{mutableStateOf(false)}
    var flash by remember{mutableStateOf(false)}
    var lens by remember{mutableStateOf(Lens.Plain)}
    var effects by remember{mutableStateOf(false)}
    var group by remember{mutableStateOf("Filters")}
    var session by remember{mutableStateOf<CaptureSession?>(null)}
    var ready by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf<String?>(null)}
    val chosen=remember{mutableStateOf(emptyList<Uri>())}
    var recording by remember{mutableStateOf(false)}
    var seconds by remember{mutableIntStateOf(0)}
    var aspect by remember{mutableFloatStateOf(9f/16)}
    var revision by remember{mutableIntStateOf(0)}
    var retries by remember{mutableIntStateOf(0)}
    val orientation=androidx.compose.ui.platform.LocalConfiguration.current.orientation
    var configured by remember{mutableIntStateOf(orientation)}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted=it}
    val mic=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        ctx.notice(if(it)"Tap record to start." else "Microphone access is required to record video.")
    }
    LaunchedEffect(Unit){if(!granted)camera.launch(Manifest.permission.CAMERA)}
    fun reset(){
        session?.close()
        session=null
        ready=false
        busy=false
        torch=false
        flash=false
        recording=false
        seconds=0
    }
    LaunchedEffect(orientation,recording,busy){
        if(!recording && !busy && orientation!=configured){
            reset()
            configured=orientation
            revision++
        }
    }
    fun failed(reason:String){
        val retry=granted && foreground && !ready && !busy && !recording && retries<3
        reset()
        if(retry){retries++;revision++}else{retries=0;failure=reason}
    }
    fun flip(){
        if(busy || recording)return
        reset()
        retries=0
        failure=null
        front=!front
    }
    DisposableEffect(owner){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME){granted=allowed(Manifest.permission.CAMERA);foreground=true}
            if(event==Lifecycle.Event.ON_PAUSE){foreground=false;reset()}
        }
        owner.lifecycle.addObserver(observer)
        onDispose{owner.lifecycle.removeObserver(observer);session?.close()}
    }
    fun finish(){
        if(busy || !recording)return
        busy=true
        session?.finish()
    }
    LaunchedEffect(recording){
        if(recording){
            val start=SystemClock.elapsedRealtime()
            while(recording){
                seconds=((SystemClock.elapsedRealtime()-start)/1000L).toInt()
                if(mode=="Video note" && seconds>=60){finish();break}
                delay(150)
            }
        }
    }
    LaunchedEffect(session,lens,mode){session?.let{it.filter=lens;it.note=mode=="Video note"}}
    LaunchedEffect(session){
        val active=session
        if(active!=null){
            delay(10000)
            if(!ready && active===session)failed("Camera preview timed out. Try again.")
        }
    }
    fun shutter(){
        val active=session?:return
        if(!ready || busy)return
        when {
            recording->finish()
            mode=="Photo"->{busy=true;active.photo()}
            !allowed(Manifest.permission.RECORD_AUDIO)->mic.launch(Manifest.permission.RECORD_AUDIO)
            else->{busy=true;active.record()}
        }
    }
    fun back(){
        when{
            recording->finish()
            effects->effects=false
            !busy->close()
        }
    }
    MediaWindow(::back){
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
            val compact=maxHeight<460.dp
            val note=mode=="Video note"
            val unlocked=!recording && !busy
            val bottom=if(compact)100.dp else 150.dp
            Box(Modifier.fillMaxSize().padding(bottom=if(compact)0.dp else 64.dp),contentAlignment=Alignment.Center){
                if(granted && foreground && failure==null){
                    key(front,revision){
                        AndroidView(factory={c->TextureView(c).apply{
                            keepScreenOn=true
                            surfaceTextureListener=object:TextureView.SurfaceTextureListener{
                                private var active:CaptureSession?=null
                                override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int){
                                    val degrees=(display?.rotation?:0)*90
                                    val connection=CaptureSession(c.applicationContext,front,degrees,texture,
                                        {hasFlash,size->ready=true;flash=hasFlash;retries=0;aspect=size.width.toFloat()/size.height},
                                        {started->busy=false;recording=started},
                                        {file->
                                            val uri=runCatching{exportUri(ctx,file)}.getOrNull()
                                            if(uri==null){file.delete();failed("Couldn’t open the capture. Try again.")}
                                            else {reset();captured(file,uri)}
                                        },::failed,retries)
                                    active=connection
                                    session=connection
                                    connection.filter=lens
                                    connection.note=note
                                    connection.open()
                                }
                                override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int){}
                                override fun onSurfaceTextureUpdated(texture:SurfaceTexture){}
                                override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean{
                                    active?.close()
                                    if(session===active)reset()
                                    return true
                                }
                            }
                        }},modifier=Modifier.aspectRatio(if(note)1f else aspect))
                    }
                    if(!ready)CircularProgressIndicator(color=Color.White)
                }else if(!granted || failure!=null){
                    Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Text(failure?:"Allow camera access to take photos and record video.",color=Color.White)
                        TextButton(onClick={
                            if(!granted)camera.launch(Manifest.permission.CAMERA)
                            else {failure=null;revision++}
                        }){Text(if(!granted)"Allow camera" else "Retry",color=Color.White)}
                        if(granted)TextButton(onClick=::flip){Text("Switch camera",color=Color.White)}
                        TextButton(onClick=gallery){Text("Choose from gallery",color=Color.White)}
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                LensControl(if(effects)Icons.Default.ArrowBack else Icons.Default.Close,if(recording)"Finish recording" else "Back",!busy){back()}
                Spacer(Modifier.weight(1f))
                if(mode!="Photo")Text("%02d:%02d".format(seconds/60,seconds%60),Modifier.background(
                    if(recording)Color(0xffb32736) else Color(0xb4111417),CircleShape).padding(horizontal=13.dp,vertical=6.dp),color=Color.White)
                Spacer(Modifier.weight(1f))
                if(effects)LensControl(Icons.Default.Restore,"Reset filter"){lens=Lens.Plain}
                LensControl(if(torch)Icons.Default.FlashOn else Icons.Default.FlashOff,"Toggle flash",flash){
                    torch=!torch
                    session?.light(torch)
                }
            }
            if(granted && failure==null){
                if(unlocked && !effects && !compact && mode=="Photo"){
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom=bottom).heightIn(max=115.dp)){
                        RecentPhotos(batch=chosen,change={chosen.value=it},selectionBar={},select=picked)
                    }
                    if(chosen.value.isNotEmpty()){
                        Row(Modifier.align(Alignment.BottomEnd).padding(end=16.dp,bottom=bottom+120.dp)
                            .clip(CircleShape).background(Color(0xff00865a))
                            .clickable{picked(chosen.value)}.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                            Icon(Icons.Default.Check,"Preview selection",tint=Color.White)
                            Text(chosen.value.size.toString(),color=Color.White)
                        }
                    }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(
                    Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.85f)))).padding(bottom=if(compact)0.dp else 12.dp),
                    horizontalAlignment=Alignment.CenterHorizontally){
                    if(effects && unlocked){
                        Text(lens.label,Modifier.background(Color.Black.copy(.65f),CircleShape).padding(horizontal=12.dp,vertical=4.dp),color=Color.White)
                        val choices=when(group){
                            "Effects"->listOf(Lens.Charm,Lens.Grain,Lens.Fisheye,Lens.TV,Lens.Mirror)
                            "Backgrounds"->listOf(Lens.Sky,Lens.Aurora,Lens.Sand)
                            else->listOf(Lens.Grain,Lens.Charm,Lens.Indie,Lens.Arctic,Lens.Mono,Lens.Sunset,Lens.Fisheye,Lens.TV,Lens.Halo,Lens.Midnight,Lens.Paper)
                        }
                        LazyRow(Modifier.fillMaxWidth(),contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                            items(listOf(Lens.Plain)+choices){entry->
                                Box(Modifier.size(48.dp).clip(CircleShape)
                                    .border(2.dp,if(lens==entry)Color.White else Color.Transparent,CircleShape)
                                    .clickable{lens=entry}.semantics{contentDescription=entry.label;selected=lens==entry}
                                    .padding(5.dp).background(Brush.radialGradient(listOf(Color(entry.chip),Color.Black)),CircleShape),
                                    contentAlignment=Alignment.Center){
                                    if(entry==Lens.Plain)Icon(Icons.Default.Block,null,tint=Color.White)
                                    else if(lens==entry)Icon(Icons.Default.Check,null,tint=Color.White)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.SpaceEvenly){
                            if(unlocked){
                                LensControl(Icons.Default.PhotoLibrary,"Gallery",action=gallery)
                                LensControl(Icons.Default.AutoFixHigh,"Filters and effects"){effects=!effects}
                            }
                        }
                        Box(Modifier.size(if(compact)56.dp else 72.dp).clip(CircleShape)
                            .border(3.dp,Color.White,CircleShape).clickable(enabled=ready && !busy){shutter()}
                            .semantics{contentDescription=if(recording)"Stop recording" else if(mode=="Photo")"Take photo" else "Record video"},
                            contentAlignment=Alignment.Center){
                            if(busy)CircularProgressIndicator(color=Color.White)
                            else Box(Modifier.fillMaxSize(if(recording).43f else .79f)
                                .background(if(mode=="Photo")Color.White else Color(0xffec3544),
                                    androidx.compose.foundation.shape.RoundedCornerShape(if(recording)7.dp else 36.dp)))
                        }
                        Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                            if(unlocked)LensControl(Icons.Default.Cameraswitch,"Switch camera",ready,::flip)
                            if(recording)LensControl(Icons.Default.DeleteOutline,"Discard recording",!busy){reset();revision++}
                        }
                    }
                    if(unlocked)Row(Modifier.horizontalScroll(rememberScrollState()).padding(top=4.dp)){
                        for(item in if(effects)listOf("Effects","Filters","Backgrounds") else listOf("Video","Photo","Video note")){
                            val chosen=item==if(effects)group else mode
                            Text(item,Modifier.clip(CircleShape).background(if(chosen)Color(0xff303033) else Color.Transparent)
                                .clickable{if(effects)group=item else mode=item}.semantics{selected=chosen}
                                .padding(horizontal=13.dp,vertical=10.dp),color=Color.White,fontSize=14.sp)
                        }
                    }
                }
            }
        }
    }
}
