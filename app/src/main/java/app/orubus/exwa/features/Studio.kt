package app.orubus.exwa.features

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.ui.screens.notice
import kotlinx.coroutines.*

internal fun composePicture(bitmaps:List<Bitmap>,double:Boolean):Bitmap {
    require(bitmaps.size in 1..4)
    if(bitmaps.size==1) {
        val source=bitmaps.single()
        val scale=if(double) minOf(2f,3072f/maxOf(source.width,source.height)) else 1f
        return Bitmap.createScaledBitmap(source,(source.width*scale).toInt().coerceAtLeast(1),
            (source.height*scale).toInt().coerceAtLeast(1),true)
    }
    val result=Bitmap.createBitmap(1080,1920,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(result)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    bitmaps.forEachIndexed { i,b ->
        val cols=if(bitmaps.size==4 || (bitmaps.size==3 && i>0)) 2 else 1
        val row=if(bitmaps.size==4) i/2 else minOf(i,1)
        val col=if(cols==1)0 else if(bitmaps.size==3)i-1 else i%2
        val w=1080/cols
        val r=Rect(col*w+4,row*960+4,(col+1)*w-4,(row+1)*960-4)
        val scale=maxOf(r.width().toFloat()/b.width,r.height().toFloat()/b.height)
        val cw=(r.width()/scale).toInt().coerceIn(1,b.width)
        val ch=(r.height()/scale).toInt().coerceIn(1,b.height)
        val x=(b.width-cw)/2
        val y=(b.height-ch)/2
        canvas.drawBitmap(b,Rect(x,y,x+cw,y+ch),r,paint)
    }
    return result
}

internal fun picture(ctx:Context,uri:Uri,limit:Int):Bitmap {
    val opt=BitmapFactory.Options().apply {inJustDecodeBounds=true}
    fun load():Bitmap? = ctx.contentResolver.openInputStream(uri)?.use {BitmapFactory.decodeStream(it,null,opt)}
    load()
    require(opt.outWidth in 1..32768 && opt.outHeight in 1..32768)
    while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize.coerceAtLeast(1)>limit)
        opt.inSampleSize=opt.inSampleSize.coerceAtLeast(1)*2
    opt.inJustDecodeBounds=false
    return requireNotNull(load())
}

@Composable
fun Studio(compress:Boolean,sound:Boolean,back:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var picks by remember {mutableStateOf(emptyList<Uri>())}
    var quality by remember {mutableFloatStateOf(88f)}
    var double by remember {mutableStateOf(false)}
    var png by remember {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf("")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if(it.size>4) ctx.notice("Choose up to four photos.") else picks=it
    }
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if(png)"image/png" else "image/jpeg")) {uri ->
        if(uri!=null && picks.isNotEmpty()) scope.launch {
            busy=true
            val ok=withContext(Dispatchers.IO) {runCatching {
                val sources=mutableListOf<Bitmap>()
                try {
                    picks.forEach {sources.add(picture(ctx,it,if(picks.size==1)2048 else 1080))}
                    val b=composePicture(sources,double)
                    try {
                        requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {
                            check(b.compress(if(png)Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,quality.toInt(),it))
                        }
                    } finally {if(b !in sources)b.recycle()}
                } finally {sources.forEach{it.recycle()}}
            }.isSuccess}
            busy=false
            status=if(ok)"Saved to your chosen folder." else "Can’t read this image or write the result."
        }
    }
    var selectedDocument by remember {mutableStateOf<android.net.Uri?>(null)}
    val original=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){selectedDocument=it}
    selectedDocument?.let{uri->app.orubus.exwa.ui.screens.Audience({selectedDocument=null}){ids->
        selectedDocument=null
        scope.launch{
            runCatching{for(id in ids)app.orubus.exwa.data.Uploads.queue(ctx,id,app.orubus.exwa.data.Uploads.stage(ctx,uri,force="document"))}
                .onSuccess{ctx.notice("Added to outbox")}.onFailure{ctx.notice("Check file and outbox.")}
        }
    }}
    FeatureScreen("Media studio",back) {
        Section("Photos and collages")
        Text("Pick one photo to convert or resize. Pick two to four for a 9 × 16 collage with centered crops. Large originals are sampled to conserve memory.")
        Button(enabled=!busy,onClick={picker.launch(arrayOf("image/*"))}) {Text("Choose photos")}
        if(picks.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                picks.forEach {coil.compose.AsyncImage(it,"Selected photo",Modifier.size(76.dp).padding(2.dp))}
            }
            if(picks.size==1) GlassRow("Enlarge 2×","Filtered resize up to 3,072 pixels.",double){double=it}
            GlassRow("PNG","Turn off for JPEG.",png){png=it}
            if(!png) {
                Text("JPEG quality "+quality.toInt()+"%")
                Slider(quality,{quality=it},valueRange=30f..100f)
            }
            Button(enabled=!busy,onClick={writer.launch(if(png)"exwa.png" else "exwa.jpg")}) {Text("Save image")}
            if(busy) LinearProgressIndicator()
            if(status.isNotEmpty()) Text(status)
        }
        if(sound && picks.size==1)SoundClip(picks.first())
        if(compress)VideoStudio()
        Section("Original files")
        Text("Choose a file to share as a document. Select the recipient in EXWA.")
        Button(onClick={ original.launch(arrayOf("*/*")) }) {Text("Share a document")}
    }
}
