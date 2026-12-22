package app.orubus.exwa.ui.screens

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.data.rememberDeviceSave
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.Accounts
import com.orubus.duckai.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream

// The SDK keeps an internal per-account Chromium profile. It is never a chat UI.
internal object DuckProfile {
    val ready by lazy {
        android.os.Build.VERSION.SDK_INT < 28 && Accounts.slot==1 ||
            android.os.Build.VERSION.SDK_INT>=28 && runCatching {
                android.webkit.WebView.setDataDirectorySuffix("duck_slot_"+Accounts.slot)
            }.isSuccess
    }
}

internal enum class AiTask(val label:String){
    Chat("Chat"),Web("Search web"),Create("Create image"),See("Ask about photo")
}
internal data class AiAnswer(val text:String,val image:ByteArray?=null)

// Only switch tools on an explicit request. Never forward history, a selected
// attachment or a vision prompt to the generation service.
private val artIntent=Regex(
    """^(?:(?:please|can you|could you|would you)\s+){0,2}(?:/imagine\b|(?:draw|paint|illustrate)\s+(?:me\s+)?(?:an?|the|my)\s+|(?:create|generate|make|render|design|draw|paint)\s+(?:me\s+)?(?:(?:an?|the|some|new|realistic|photorealistic|beautiful|digital|3d)\s+){0,4}(?:image|picture|photo|illustration|portrait|poster|logo|artwork|wallpaper)\b(?!\s+(?:prompt|generator|caption|description|editor|viewer|file|recognition)\b))""",
    RegexOption.IGNORE_CASE)
internal fun promptTask(task:AiTask,text:String):AiTask =
    if(task==AiTask.Chat && artIntent.containsMatchIn(text.trimStart())) AiTask.Create else task

private fun pictureBytes(raw:String):ByteArray {
    require(raw.length in 1..24_000_000)
    val bytes=Base64.decode(raw.substringAfter("base64,"),Base64.DEFAULT)
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
    require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 &&
        bounds.outWidth.toLong()*bounds.outHeight <= 32_000_000)
    return bytes
}

internal fun orubusFailure(task:AiTask,e:Exception):String {
    val status=(e as? DuckEngine.DuckException)?.status
    val reason=e.message.orEmpty().lowercase()
    val problem=when {
        status==429 || "rate-limit" in reason || "quota" in reason -> "Usage limit reached. Try again later."
        status in setOf(401,403,418) || "challenge" in reason -> "The service declined this session. Try again later."
        e is DuckEngine.NetworkDeadException -> "You’re offline. Reconnect and try again."
        e is java.net.SocketTimeoutException -> "The request timed out. Check your connection."
        "imggen:no-image" in reason -> "No picture was returned. Try describing the subject and setting."
        e is DuckEngine.BusyException -> "Orubus is busy. Try again in a moment."
        task==AiTask.Create -> "Couldn’t finish the image. Try a different description or retry later."
        else -> "Couldn’t complete the request. Check your connection or try another model."
    }
    return "$problem Your draft is still here."
}

// SDK conversations are short-lived. Only EXWA's optional account-scoped store
// can carry previous text into a new turn. Never replay an attachment implicitly.
internal object OrubusPlugin {
    private val lock=Mutex()
    private var initialized=false
    private val scopeName get()="exwa"+Accounts.slot

    private fun accountLane()=DuckAi.instance(scopeName) {
        if (unlimited) unlimited=false
    }

    suspend fun voice(activity:Activity):VoiceChat=withContext(Dispatchers.Main.immediate){
        check(!activity.isFinishing && !activity.isDestroyed && DuckProfile.ready)
        if(!initialized){DuckAi.init(activity.applicationContext) { unlimited=false };initialized=true}
        DuckAi.ensureSolver(activity)
        DuckAi.voiceChat(accountLane().session())
    }

    suspend fun ask(activity:Activity,task:AiTask,prompt:String,model:String,photo:ByteArray?,
                    owner:String="",preview:((ByteArray)->Unit)?=null,partial:(String)->Unit={}):AiAnswer=lock.withLock{
        require(prompt.isNotBlank() && prompt.length<=4000)
        require((task==AiTask.See)==(photo!=null))
        withContext(Dispatchers.Main.immediate){
            check(!activity.isFinishing && !activity.isDestroyed && DuckProfile.ready)
            if(!initialized){DuckAi.init(activity.applicationContext) { unlimited=false };initialized=true}
            DuckAi.ensureSolver(activity)
        }
        withContext(Dispatchers.IO){
            val lane=accountLane()
            // The chat picker also contains text-only models. Use the tested
            // delegation model for art independently of that preference.
            val selected=if(task==AiTask.Create)DuckModels.defaults.first()
                else DuckModels.defaults.firstOrNull{it.id==model}?:DuckModels.defaults.first()
            val profile=if(owner.isNotBlank() && task in setOf(AiTask.Chat,AiTask.See))
                app.orubus.exwa.features.FeatureStore(activity.applicationContext).assistantSettings(owner) else emptyList()
            val session=lane.session("temporary",selected,assistantPrelude(profile))
            session.reset()
            try{
                val buffer=StringBuilder()
                var last=0L
                val chunk:(String)->Unit={part->
                    buffer.append(part)
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now-last>=80){last=now;partial(buffer.toString())}
                }
                when(task){
                    AiTask.Chat->AiAnswer(session.sendStreaming(prompt,onToken=chunk).text)
                    AiTask.Web->AiAnswer(session.sendWithWeb(prompt,webSearch=true,onToken=chunk).text)
                    AiTask.See->AiAnswer(session.understand(Base64.encodeToString(requireNotNull(photo),Base64.NO_WRAP),prompt,onToken=chunk).text)
                    AiTask.Create->{
                        val job=currentCoroutineContext()
                        val result=session.paint("Generate an image based on this description:\n"+prompt.removePrefix("/imagine").trim(),save=false){raw,_,_->
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(preview!=null && job.isActive && now-last>=600){
                                last=now
                                runCatching{pictureBytes(raw)}.getOrNull()?.let(preview)
                            }
                        }
                        job.ensureActive()
                        val bytes=pictureBytes(result.b64)
                        AiAnswer(result.text.ifBlank{"Generated image"},bytes)
                    }
                }.also{check(it.text.isNotBlank())}
            }finally{session.delete()}
        }
    }
}

internal suspend fun aiPhoto(ctx:Context,uri:Uri):ByteArray=withContext(Dispatchers.IO){
    require(uri.scheme=="content")
    val resolver=ctx.contentResolver
    val bitmap=if(android.os.Build.VERSION.SDK_INT>=28){
        android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver,uri)){decoder,info,_->
            val longest=maxOf(info.size.width,info.size.height)
            if(longest>1600)decoder.setTargetSampleSize((longest+1599)/1600)
            decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }else{
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        resolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,opts)}
        require(opts.outWidth>0 && opts.outHeight>0)
        opts.inJustDecodeBounds=false
        while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize.coerceAtLeast(1)>1600)
            opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
        requireNotNull(resolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,opts)})
    }
    try{
        val stream=ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG,Vision.JPEG_QUALITY,stream))
        stream.toByteArray()
    }finally{bitmap.recycle()}
}

@Composable
internal fun GeneratedArt(bytes:ByteArray){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val bounds=remember(bytes){BitmapFactory.Options().apply{
        inJustDecodeBounds=true
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,this)
    }}
    val mime=bounds.outMimeType?:"image/jpeg"
    val save=rememberDeviceSave(mime){uri->
        if(uri!=null)scope.launch{
            try{
                withContext(Dispatchers.IO){uri.write(ctx){it.write(bytes)}}
                ctx.notice(uri.result)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Couldn’t save the image")}
        }
    }
    var expanded by androidx.compose.runtime.remember(bytes){androidx.compose.runtime.mutableStateOf(false)}
    if(expanded)OrubusPhotoViewer(bytes){expanded=false}
    Column{
        coil.compose.AsyncImage(bytes,"Generated image",Modifier.fillMaxWidth().heightIn(max=330.dp).clickable{expanded=true})
        TextButton(onClick={save.launch("Orubus-"+System.currentTimeMillis()+"."+when(mime){"image/png"->"png";"image/webp"->"webp";else->"jpg"})}){
            Text("Save image")
        }
    }
}

internal fun assistantPrelude(profile:List<String>):String{
    if(profile.size!=4 || profile.all{it.isBlank()})return ""
    val rules=listOf("Skills","How to answer","About me").mapIndexedNotNull{i,k->
        profile[i].trim().takeIf{it.isNotEmpty()}?.let{"## "+k+"\n"+it}
    }.joinToString("\n\n")
    return ContextBuilder.buildPrelude(rules,profile[3]).orEmpty()
}

@Composable
internal fun AssistantInstructions(owner:String){
    if(owner.isBlank())return
    val context=LocalContext.current.applicationContext
    val store=remember(context){app.orubus.exwa.features.FeatureStore(context)}
    val scope=rememberCoroutineScope()
    var edit by remember(owner){mutableStateOf(false)}
    var values by remember(owner){mutableStateOf<List<String>?>(null)}
    var problem by remember(owner){mutableStateOf(false)}
    LaunchedEffect(owner){
        try{values=withContext(Dispatchers.IO){store.assistantSettings(owner)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){problem=true}
    }
    if(problem)Text("Couldn’t access your assistant settings.",color=MaterialTheme.colorScheme.error)
    TextButton(enabled=values!=null,onClick={edit=!edit}){Text(if(edit)"Close instructions" else "Personalize Orubus")}
    if(edit){
        var draft by remember{mutableStateOf(requireNotNull(values))}
        var busy by remember{mutableStateOf(false)}
        Text("These fields are encrypted on this device and shared with the plugin when you send chat, photo questions or voice prompts. Only include details you want to share.")
        listOf("Skills","Response rules","About me","Long-term memory").forEachIndexed{i,title->
            OutlinedTextField(draft[i],{v->draft=draft.toMutableList().apply{set(i,v.take(1200))}},
                modifier=Modifier.fillMaxWidth(),label={Text(title)},maxLines=5,enabled=!busy)
        }
        fun commit(entries:List<String>){
            busy=true
            scope.launch{
                try{
                    withContext(Dispatchers.IO){store.configureAssistant(owner,entries)}
                    values=entries;problem=false;edit=false
                }catch(e:CancellationException){throw e}
                catch(_:Exception){problem=true}
                finally{busy=false}
            }
        }
        Row{
            Button(enabled=!busy,onClick={commit(draft)}){Text("Save")}
            TextButton(enabled=!busy,onClick={commit(List(4){""})}){Text("Clear instructions")}
        }
    }
}
