package app.orubus.exwa.ui.screens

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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import app.orubus.exwa.ui.components.*
import org.json.JSONObject
import kotlinx.coroutines.*

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.BitmapFactory

@Composable
internal fun ProtectedPhoto(photo:Message,close:()->Unit,opened:()->Unit){
    if(photo.fromMe || photo.deleted || !photo.viewOnce)return
    var image by remember(photo.id){mutableStateOf<android.graphics.Bitmap?>(null)}
    var failure by remember(photo.id){mutableStateOf("")}
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE,owner){close()}
    MediaWindow(close){
        Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding(),contentAlignment=Alignment.Center){
            LaunchedEffect(photo.id){
                try{
                    val answer=CoreBus.request("photo.open",JSONObject().put("chatId",photo.chatId).put("id",photo.id))
                    if(!answer.optBoolean("ok")){
                        failure=if(answer.optString("error")=="Photo unavailable")"This photo has expired, was opened, or wasn’t delivered to this device."
                            else "Couldn’t load the photo. Check your connection and try again."
                        return@LaunchedEffect
                    }
                    opened()
                    image=withContext(Dispatchers.Default){
                        val bytes=android.util.Base64.decode(answer.getJSONObject("result").getString("photo"),android.util.Base64.DEFAULT)
                        try{
                            val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                            BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
                            require(opts.outWidth>0 && opts.outHeight>0)
                            opts.inSampleSize=1
                            while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>3072)opts.inSampleSize*=2
                            opts.inJustDecodeBounds=false
                            requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts))
                        }finally{bytes.fill(0)}
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){failure="Couldn’t open this photo."}
            }
            val bitmap=image
            when{
                bitmap!=null->Image(bitmap.asImageBitmap(),"View once photo",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                failure.isNotEmpty()->Text(failure,Modifier.padding(30.dp),color=Color.White,textAlign=TextAlign.Center)
                else->CircularProgressIndicator(color=Color.White)
            }
            IconButton(onClick=close,modifier=Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(.55f),CircleShape)){
                Icon(Icons.Filled.Close,"Close",tint=Color.White)
            }
        }
    }
}
