package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.*
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.liquidTint
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject

// Only a successful full-size response to profile.image can enable actions.
// A contact photo, local override or expired thumbnail is display-only.
internal fun shareablePortrait(full:String?,displayed:String?,custom:Boolean):Boolean {
    if(custom || full==null || full!=displayed || full.length>4096)return false
    val uri=runCatching{URI(full)}.getOrNull()?:return false
    val host=uri.host?.lowercase()?:return false
    return uri.scheme=="https" && uri.userInfo==null && uri.port==-1 &&
        listOf(".whatsapp.net",".whatsapp.com",".fbcdn.net").any{host.endsWith(it)}
}

private data class PortraitAccess(val owner:String,val export:Boolean,val forward:Boolean)
private suspend fun portraitAccess(ctx:Context,id:String):PortraitAccess? {
    val prefs=ExwaPrefs(ctx)
    if(!prefs.linked.first())return null
    val number=prefs.phone.first().substringBefore('@').substringBefore(':').filter(Char::isDigit)
    if(number.length !in 7..15)return null
    val options=prefs.options.first()
    val hidden=options.privateAuthors(prefs.vaultChats.first(),prefs.localMatches.first()+prefs.phoneAliases.first())?:return null
    if(options.concealed(id) || HistoryReader.base(id) in hidden)return null
    return PortraitAccess(Accounts.hash(number),options.on("export",default=true),options.on("forward",default=true))
}

private fun Bitmap.jpeg(quality:Int)=ByteArrayOutputStream().use{
    check(compress(Bitmap.CompressFormat.JPEG,quality,it))
    it.toByteArray()
}

// Encode only decoded pixels. No remote URL, phone, profile name, EXIF or
// contact ID is embedded in the exported photo or recipient's attachment.
internal fun portraitPreview(image:Bitmap):Message {
    val scale=minOf(1f,96f/maxOf(image.width,image.height))
    val mini=Bitmap.createScaledBitmap(image,(image.width*scale).toInt().coerceAtLeast(1),
        (image.height*scale).toInt().coerceAtLeast(1),true)
    val thumbnail=try{mini.jpeg(78)}finally{if(mini!==image)mini.recycle()}
    val info=JSONObject().put("mimetype","image/jpeg").put("width",image.width).put("height",image.height)
        .put("thumbnail",Base64.encodeToString(thumbnail,Base64.NO_WRAP))
    // A preview model for the recipient picker and editor only. Never store it as a chat message.
    return Message("portrait","",false,0L,"",kind="image",meta=info.toString())
}

private suspend fun enqueuePortrait(ctx:Context,owner:String,to:String,preview:Message,bytes:ByteArray){
    val payload=forwardPayload(preview).put("to",to).put("name","Photo.jpg")
    val file=Uploads.fresh(ctx,payload)
    var queued=false
    try{
        Uploads.checkRoom(file,2L*bytes.size)
        file.writeBytes(bytes)
        payload.put("stagedHash",StickerPack.fileId(file))
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable){
            Outbox.enqueue(ctx,"messages.media",payload,owner)
            queued=true
        }
    }finally{if(!queued)file.delete()}
}

@Composable
internal fun ProfilePhotoActions(id:String,photo:Bitmap,modifier:Modifier=Modifier){
    val ctx=LocalContext.current
    val access by produceState<PortraitAccess?>(null,id){
        value=withContext(Dispatchers.IO){runCatching{portraitAccess(ctx,id)}.getOrNull()}
    }
    val permissions=access?:return
    if(!permissions.export && !permissions.forward)return
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    var sticker by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<Message?>(null)}
    var jpeg by remember{mutableStateOf<ByteArray?>(null)}
    var pending by remember{mutableStateOf(emptyList<ForwardJob>())}
    fun clear(){
        preview=null
        jpeg=null
        pending=emptyList()
    }
    fun work(onFailure:String,action:suspend ()->Unit){
        if(busy)return
        busy=true
        scope.launch{
            try{
                check(withContext(Dispatchers.IO){portraitAccess(ctx,id)}==permissions)
                action()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice(onFailure)}
            finally{busy=false}
        }
    }
    val save=rememberDeviceSave("image/jpeg"){target->
        if(target!=null)work("Can’t save this photo. Check permissions and storage."){
            withContext(Dispatchers.IO){
                target.write(ctx){check(photo.compress(Bitmap.CompressFormat.JPEG,98,it))}
            }
            ctx.notice(target.result)
        }
    }
    fun prepare(asSticker:Boolean){
        work("Couldn’t prepare this photo. Reopen the profile and try again."){
            val (item,data)=withContext(Dispatchers.Default){portraitPreview(photo) to photo.jpeg(98)}
            sticker=asSticker
            jpeg=data
            preview=item
        }
    }
    fun send(jobs:List<ForwardJob>){
        val item=preview?:return
        val data=jpeg?:return
        work("Couldn’t send from this account. Reopen the profile."){
            pending=withContext(Dispatchers.IO){
                failedForwards(jobs){job->enqueuePortrait(ctx,permissions.owner,job.target,item,data)}
            }
            if(pending.isEmpty()){
                ctx.notice("Added to outbox")
                clear()
            }
        }
    }
    val bg=Color(0xff263442)
    Row(modifier.liquidLens(CircleShape,bg).background(liquidTint(bg),CircleShape).padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        if(permissions.export)IconButton({save.launch("profile-"+System.currentTimeMillis()+".jpg")},enabled=!busy){
            Icon(Icons.Default.Download,"Save profile photo to device",tint=Color.White)
        }
        if(permissions.forward)IconButton({prepare(false)},enabled=!busy){
            Icon(Icons.Default.Forward,"Forward profile photo",tint=Color.White)
        }
        if(permissions.export)IconButton({prepare(true)},enabled=!busy){
            Icon(Icons.Default.AddReaction,"Create sticker from profile photo",tint=Color.White)
        }
    }
    val item=preview
    when{
        busy->LiquidAlertDialog(onDismissRequest={},confirmButton={},text={LinearProgressIndicator()})
        item==null->Unit
        sticker->StickerEditor(item,requireNotNull(jpeg)){clear()}
        pending.isNotEmpty()->LiquidAlertDialog(onDismissRequest={clear()},title={Text("Some photos weren’t queued")},
            text={Text("Retry only the "+pending.size+" that failed?")},
            confirmButton={TextButton({send(pending)}){Text("Retry failed")}},
            dismissButton={TextButton({clear()}){Text("Close")}})
        else->Audience({clear()},messages=listOf(item)){targets->send(forwardJobs(1,targets))}
    }
}
