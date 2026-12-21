package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidModalBottomSheet as ModalBottomSheet

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.*
import java.io.File
import org.json.JSONObject

@Composable
private fun creator(onReady:(ByteArray)->Unit):()->Unit{
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null)scope.launch{
            try{
                val item=Uploads.stage(ctx,uri,force="image")
                val file=requireNotNull(Outbox.file(ctx,item))
                try{onReady(withContext(Dispatchers.IO){file.readBytes()})}finally{file.delete()}
            }catch(_:Exception){ctx.notice("Couldn’t open this photo")}
        }
    }
    return {runCatching{picker.launch("image/*")}.onFailure{ctx.notice("No photo picker available")}}
}

@Composable
private fun NewSticker(bytes:ByteArray,close:()->Unit){
    StickerEditor(Message("new","",true,0,"","image"),bytes,close)
}

// Observe the original down without consuming swipes, taps on the author or list scrolling.
private class FingerAnchor(var point:IntOffset=IntOffset.Zero)
private fun Modifier.stickerAnchor(anchor:FingerAnchor)=pointerInput(anchor){
    awaitEachGesture{
        val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
        anchor.point=IntOffset(down.position.x.toInt(),down.position.y.toInt())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StickerBubble(m:Message,more:()->Unit,forward:(()->Unit)?,content:@Composable ()->Unit){
    var manage by remember(m.id){mutableStateOf(false)}
    var menu by remember(m.id){mutableStateOf(false)}
    val anchor=remember(m.id){FingerAnchor()}
    Box(Modifier.stickerAnchor(anchor).combinedClickable(
        onClick={manage=true},onDoubleClick=more,onLongClickLabel="Sticker actions",onLongClick={menu=true}
    )){
        content()
        if(menu)Box(Modifier.absoluteOffset{anchor.point}){
            StickerActions(m,messageActions=more,share=forward){menu=false}
        }
    }
    if(manage)StickerActions(m){manage=false}
}

private suspend fun forgetSticker(ctx:android.content.Context,prefs:ExwaPrefs,hash:String){
    withContext(Dispatchers.IO){
        StickerPack.removeLocal(folder(ctx),hash)
        prefs.saveOption("star","","sticker:"+hash)
        prefs.saveOption("pack","","sticker:"+hash)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StickerActions(m:Message,initial:ByteArray?=null,inPack:Boolean=false,
    messageActions:(()->Unit)?=null,share:(()->Unit)?=null,close:()->Unit){
    val ctx=LocalContext.current
    val p=LocalPal.current
    val prefs=remember{ExwaPrefs(ctx)}
    val options by prefs.options.collectAsState(initial=null)
    val scope=rememberCoroutineScope()
    var failed by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf(false)}
    var selecting by remember{mutableStateOf(false)}
    var removing by remember{mutableStateOf(false)}
    var naming by remember{mutableStateOf(false)}
    var viewing by remember{mutableStateOf(false)}
    var custom by remember{mutableStateOf<ByteArray?>(null)}
    val create=creator{custom=it}
    val bytes by produceState<ByteArray?>(initial,m.id){
        if(initial==null)value=runCatching{StickerMedia.mediaBytes(ctx,m)}.onFailure{failed=true}.getOrNull()
    }
    val id by key(bytes){produceState(""){
        val image=bytes?:return@produceState
        value=withContext(Dispatchers.Default){StickerPack.id(image)}
    }}
    val saved by key(id){produceState(false){
        if(id.isNotBlank())value=withContext(Dispatchers.IO){id in StickerPack.index(folder(ctx))}
    }}
    val key="sticker:"+id
    val favorite=options?.on("star",key)==true
    val pack=options?.get("pack",key).orEmpty()
    var name by remember(pack){mutableStateOf(pack.ifBlank{"My pack"})}
    var saving by remember{mutableStateOf(false)}
    val deviceCopy=rememberDeviceSave("image/webp"){target->
        val image=bytes
        if(target!=null && image!=null && !saving)scope.launch{
            saving=true
            try{
                withContext(Dispatchers.IO){target.write(ctx){it.write(image)}}
                ctx.notice(target.result)
                close()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Can’t save sticker. Check free space.")}
            finally{saving=false}
        }
    }
    fun change(field:String,value:String){
        val image=bytes?:return
        if(saving)return
        saving=true
        scope.launch{
            try{
                if(value.isNotBlank())withContext(Dispatchers.IO){StickerPack.save(folder(ctx),image)}
                prefs.saveOption(field,value,key)
                ctx.notice(if(value.isBlank())"Removed" else "Saved")
                close()
            }catch(_:Exception){ctx.notice("Couldn’t save the sticker")}
            finally{saving=false}
        }
    }
    if(editing){StickerEditor(m,bytes,close);return}
    if(removing){
        AlertDialog(onDismissRequest={removing=false},title={Text("Remove saved sticker?")},
            text={Text("This removes the sticker from your library, favorites and pack on this device. Chat messages and exported copies stay intact.")},
            confirmButton={TextButton(enabled=!saving,onClick={
                saving=true
                scope.launch{
                    try{forgetSticker(ctx,prefs,id);close()}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){ctx.notice("Couldn’t remove sticker")}
                    finally{saving=false}
                }
            }){Text("Remove")}},dismissButton={TextButton(onClick={removing=false}){Text("Cancel")}})
        return
    }
    if(selecting){
        ModalBottomSheet(onDismissRequest=close,containerColor=p.bg,contentColor=p.text,
            sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
            StickerShelf(m.chatId,{},close,browse=true,initialSelection=id)
        }
        return
    }
    custom?.let{NewSticker(it,close);return}
    if(naming)AlertDialog(onDismissRequest={naming=false},title={Text("Sticker pack")},text={
        OutlinedTextField(name,{name=it.take(36)},singleLine=true,label={Text("Pack name")})
    },confirmButton={TextButton(enabled=name.isNotBlank() && name.trim()!=pack && !saving,onClick={change("pack",name.trim())}){Text("Save")}},
        dismissButton={TextButton(onClick={if(pack.isBlank())naming=false else change("pack","")}){Text(if(pack.isBlank())"Cancel" else "Remove from pack")}})
    if(messageActions!=null){
        if(naming)return
        val available=id.isNotBlank() && options!=null && !saving
        DropdownMenu(expanded=true,onDismissRequest=close,modifier=Modifier.widthIn(min=224.dp)){
            val preview=bytes
            if(preview!=null){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    StickerPreview(preview,Modifier.size(68.dp))
                    Text(pack.ifBlank{if(m.fromMe)"My stickers" else "Incoming"},Modifier.weight(1f).padding(start=12.dp),
                        maxLines=2,overflow=TextOverflow.Ellipsis,color=p.text,fontWeight=FontWeight.Medium)
                }
                HorizontalDivider(color=p.divider)
            }
            if(failed)DropdownMenuItem(enabled=false,text={Text("Sticker unavailable")},onClick={})
            else if(!available)LinearProgressIndicator(Modifier.width(176.dp))
            DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.Edit,null)},text={Text("Edit")},onClick={editing=true})
            DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.StarBorder,null)},text={Text(if(favorite)"Remove from Favorites" else "Add to Favorites")},
                onClick={change("star",if(favorite)"" else "true")})
            DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.LibraryAdd,null)},text={Text(if(pack.isBlank())"Add to sticker pack" else "Change sticker pack")},onClick={naming=true})
            if(share!=null)DropdownMenuItem(leadingIcon={Icon(Icons.Default.Forward,null)},text={Text("Forward")},onClick={close();share()})
            DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.Download,null)},text={Text("Save to device")},onClick={deviceCopy.launch("sticker-"+System.currentTimeMillis()+".webp")})
            DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.Checklist,null)},text={Text(if(saved)"Select multiple" else "Save and select multiple")},onClick={
                val image=bytes?:return@DropdownMenuItem
                saving=true
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){StickerPack.save(folder(ctx),image)}
                        selecting=true
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){ctx.notice("Couldn’t open sticker collection")}
                    finally{saving=false}
                }
            })
            DropdownMenuItem(leadingIcon={Icon(Icons.Default.MoreHoriz,null)},text={Text("Message actions")},onClick={close();messageActions()})
            if(saved)DropdownMenuItem(enabled=available,leadingIcon={Icon(Icons.Default.Delete,null)},text={Text("Remove saved sticker",color=MaterialTheme.colorScheme.error)},onClick={removing=true})
        }
        return
    }
    ModalBottomSheet(onDismissRequest=close,containerColor=p.bg,contentColor=p.text,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp)){
        if(viewing){
            StickerShelf(m.chatId,{},close,pack,true)
        }else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=12.dp)){
            Box(Modifier.fillMaxWidth()){
                IconButton(onClick=close,modifier=Modifier.padding(start=12.dp)){Icon(Icons.Default.Close,"Close")}
                Box(Modifier.size(160.dp).align(Alignment.Center),contentAlignment=Alignment.Center){
                    if(failed)Text("Sticker unavailable")
                    else if(bytes==null)CircularProgressIndicator()
                    else StickerPreview(bytes,Modifier.fillMaxSize())
                }
            }
            Text(pack.ifBlank{if(m.fromMe)"My stickers" else "Incoming"},Modifier.fillMaxWidth().padding(vertical=16.dp),
                fontSize=15.sp,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center)
            HorizontalDivider(color=p.divider,thickness=Dp.Hairline)
            val actions=listOf(
                (if(favorite)"Remove from Favorites" else "Add to Favorites") to (if(favorite)Icons.Default.Star else Icons.Default.StarBorder),
                (if(pack.isEmpty())"Add to sticker pack" else "Change sticker pack") to Icons.Default.LibraryAdd,
                "Edit" to Icons.Default.Edit,"Create your own" to Icons.Default.AddBox,
                "View sticker pack" to Icons.Default.GridView,
                "Save to device" to Icons.Default.Download)
            actions.forEachIndexed{i,(label,icon)->
                if(i==4 && inPack)return@forEachIndexed
                val enabled=(i==3 || i==4 || id.isNotBlank() && options!=null) && !saving
                Row(Modifier.fillMaxWidth().heightIn(min=62.dp).clickable(enabled=enabled){
                    when(i){
                        0->change("star",if(favorite)"" else "true")
                        1->naming=true
                        2->editing=true
                        3->create()
                        4->viewing=true
                        5->deviceCopy.launch("sticker-"+System.currentTimeMillis()+".webp")
                    }
                }.padding(horizontal=25.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                    if(i==3)LineSymbol("sticker",p.textDim) else Icon(icon,null,tint=p.textDim,modifier=Modifier.size(23.dp))
                    Text(label,Modifier.padding(start=22.dp),fontSize=17.sp,color=if(enabled)p.text else p.textDim)
                }
            }
        }
    }
}

private val emojiChoices=listOf("😀","😃","😄","😁","😆","😅","😂","🤣","🥲","😊","😇","🙂","🙃","😉","😍","😘","😎","🥳","🤔","😴","🥹","🫶","👏","👍","👎","🙏","❤️","🔥","✨","🎉","💯","🙌","😭","🤝","👀","🤗")

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StickerShelf(to:String,emoji:(String)->Unit,close:()->Unit,initialPack:String="",browse:Boolean=false,initialSelection:String=""){
    val ctx=LocalContext.current
    val p=LocalPal.current
    val scope=rememberCoroutineScope()
    val supported=remember{val paint=android.graphics.Paint();emojiChoices.filter{paint.hasGlyph(it)}}
    val prefs=remember{ExwaPrefs(ctx)}
    val options by prefs.options.collectAsState(initial=null)
    val hidden by prefs.vaultChats.collectAsState(initial=null)
    var files by remember{mutableStateOf(emptyMap<String,File>())}
    var synced by remember{mutableStateOf(emptyList<Message>())}
    var busy by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var query by remember{mutableStateOf("")}
    var search by remember{mutableStateOf(false)}
    var manage by remember{mutableStateOf(browse)}
    var tab by remember{mutableIntStateOf(2)}
    var filter by remember{mutableStateOf(if(initialPack.isEmpty())"all" else "pack:"+initialPack)}
    var custom by remember{mutableStateOf<ByteArray?>(null)}
    var selected by remember{mutableStateOf<Pair<Message,ByteArray>?>(null)}
    val create=creator{custom=it}
    val batch=remember{mutableStateMapOf<String,File>()}
    var seed by remember(initialSelection){mutableStateOf(initialSelection)}
    androidx.activity.compose.BackHandler(enabled=batch.isNotEmpty() && !busy){batch.clear()}
    var remove by remember{mutableStateOf(false)}
    var forwarding by remember{mutableStateOf(false)}
    var version by remember{mutableIntStateOf(0)}
    var suppressed by remember{mutableStateOf(emptySet<String>())}
    fun batchAction(action:suspend (String,File)->Unit){
        if(busy)return
        val chosen=batch.toMap()
        busy=true
        scope.launch{
            try{
                for((hash,file) in chosen){
                    withContext(Dispatchers.IO){action(hash,file)}
                    batch.remove(hash)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.notice("Some stickers couldn’t be updated. Check the selection.")}
            finally{version++;busy=false}
        }
    }
    if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("Remove from this device?")},
        text={Text("Remove "+batch.size+" saved sticker(s) and their favorites and pack entries. Messages stay in your chats.")},
        confirmButton={TextButton(onClick={
            remove=false
            batchAction{hash,_->
                forgetSticker(ctx,prefs,hash)
            }
        }){Text("Remove")}},dismissButton={TextButton(onClick={remove=false}){Text("Cancel")}})
    var packDialog by remember{mutableStateOf(false)}
    if(packDialog){
        var title by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={packDialog=false},title={Text("Change sticker pack")},text={
            Column{
                OutlinedTextField(title,{title=it.take(36)},singleLine=true,label={Text("Pack name")})
                if(batch.keys.any{options?.get("pack","sticker:"+it)?.isNotBlank()==true})
                    TextButton(onClick={packDialog=false;batchAction{hash,_->prefs.saveOption("pack","","sticker:"+hash)}}){Text("Remove from pack")}
            }
        },confirmButton={TextButton(enabled=title.isNotBlank(),onClick={
            val value=title.trim()
            packDialog=false
            batchAction{hash,_->prefs.saveOption("pack",value,"sticker:"+hash)}
        }){Text("Save")}},dismissButton={TextButton(onClick={packDialog=false}){Text("Cancel")}})
    }
    var singleFile by remember{mutableStateOf<File?>(null)}
    val deviceSave=rememberDeviceSave("image/webp"){target->
        val file=singleFile
        singleFile=null
        if(file!=null && target!=null && !busy){
            busy=true
            scope.launch{
                try{
                    withContext(Dispatchers.IO){target.write(ctx){output->file.inputStream().use{it.copyTo(output)}}}
                    ctx.notice(target.result)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ctx.notice("Couldn’t save sticker")}
                finally{busy=false}
            }
        }
    }
    if(forwarding)ForwardStickers(batch.values.toList(),{forwarding=false},{forwarding=false;batch.clear()})
    val shown=remember{mutableMapOf<String,String>()}
    val redundant=remember{mutableStateMapOf<String,Boolean>()}
    val openGif=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null)scope.launch{
            try{Uploads.queue(ctx,to,Uploads.stage(ctx,uri,force="document"));ctx.notice("GIF queued as a document");close()}
            catch(_:Exception){ctx.notice("Can’t attach this GIF")}
        }
    }
    custom?.let{NewSticker(it){custom=null}}
    selected?.let{(m,image)-> StickerActions(m,image,browse){selected=null}}
    LaunchedEffect(options,hidden,custom,selected,version){
        val o=options?:return@LaunchedEffect
        val vault=hidden?:return@LaunchedEffect
        if(custom!=null || selected!=null)return@LaunchedEffect
        files=withContext(Dispatchers.IO){StickerPack.index(folder(ctx))}
        if(seed.isNotBlank()){
            files[seed]?.let{batch[seed]=it}
            seed=""
        }
        suppressed=withContext(Dispatchers.IO){folder(ctx).listFiles().orEmpty().filter{it.extension=="removed"}.map{it.nameWithoutExtension}.toSet()}
        shown.clear()
        redundant.clear()
        files.keys.forEach{shown[it]="saved"}
        val unavailable=files.keys+suppressed
        synced=runCatching{HistoryReader(ctx).recentStickers(o,vault)}.getOrDefault(emptyList())
            .filterNot{runCatching{JSONObject(it.meta).optString("digest")}.getOrNull() in unavailable}
        loading=false
    }
    fun pick(file:File,m:Message?,edit:Boolean){
        if(busy)return
        busy=true
        scope.launch{
            try{
                if(edit || manage || browse){
                    val bytes=withContext(Dispatchers.IO){require(file.length()<=Runtime.getRuntime().maxMemory()/10);file.readBytes()}
                    selected=(m?:Message(file.name,to,true,0,"","sticker")) to bytes
                }else{
                    withContext(Dispatchers.IO){forwardSticker(ctx,file,to)}
                    ctx.notice("Added to outbox")
                    close()
                }
            }catch(_:Exception){ctx.notice("Sticker unavailable")}finally{busy=false}
        }
    }
    val packs=files.keys.mapNotNull{options?.get("pack","sticker:"+it)?.takeIf(String::isNotBlank)}.distinct()
    val local=files.filterKeys{id->
        val pack=options?.get("pack","sticker:"+id).orEmpty()
        val star=options?.on("star","sticker:"+id)==true
        (filter=="all" || filter=="star" && star || filter=="pack:"+pack) &&
            (query.isBlank() || pack.contains(query,true) || star && "favorites".contains(query,true) || "my stickers".contains(query,true))
    }
    val refs=synced.filter{m->
        val favorite=m.id.startsWith("pack:favorite:")
        (filter=="all" || favorite && filter=="star") && redundant[m.id]!=true &&
            (query.isBlank() || (if(favorite)"synced favorites" else "recent stickers").contains(query,true))
    }
    val height=(LocalConfiguration.current.screenHeightDp*.39f).dp.coerceIn(210.dp,375.dp)
    Column(Modifier.fillMaxWidth().popupPanel(p.bg,28.dp)
        .navigationBarsPadding().then(if(search)Modifier.imePadding() else Modifier).height(if(browse)410.dp else height)){
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top=8.dp,bottom=3.dp).size(32.dp,4.dp).background(p.textDim,CircleShape))
        if(batch.isNotEmpty())Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
            IconButton(enabled=!busy,onClick={batch.clear()}){Icon(Icons.Default.Close,"Cancel selection")}
            Text(batch.size.toString(),Modifier.padding(horizontal=8.dp),color=p.text)
            val allFavorite=batch.keys.all{options?.on("star","sticker:"+it)==true}
            IconButton(enabled=!busy,onClick={batchAction{hash,_->prefs.saveOption("star",if(allFavorite)"" else "true","sticker:"+hash)}}){
                Icon(if(allFavorite)Icons.Default.StarBorder else Icons.Default.Star,if(allFavorite)"Remove from Favorites" else "Add to Favorites")
            }
            IconButton(enabled=!busy,onClick={forwarding=true}){Icon(Icons.Default.Forward,"Forward selection")}
            IconButton(enabled=!busy,onClick={packDialog=true}){Icon(Icons.Default.LibraryAdd,"Change sticker pack")}
            if(android.os.Build.VERSION.SDK_INT>=29)IconButton(enabled=!busy,onClick={
                batchAction{hash,file->
                    val target=DeviceFile("sticker-"+hash.take(16)+".webp","image/webp")
                    target.write(ctx){output->file.inputStream().use{it.copyTo(output)}}
                }
            }){Icon(Icons.Default.Download,"Save selection to Downloads")}
            IconButton(enabled=!busy,onClick={remove=true}){Icon(Icons.Default.Delete,"Remove from this device")}
        }else Row(Modifier.fillMaxWidth().heightIn(min=46.dp).padding(horizontal=5.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick={search=!search;query="";tab=2}){Icon(if(search)Icons.Default.Close else Icons.Default.Search,"Search stickers",tint=p.text)}
            if(search){
                Box(Modifier.weight(1f).popupPanel(p.pill,16.dp).padding(8.dp)){
                    if(query.isBlank())Text("Pack name or Favorites",color=p.textDim)
                    BasicTextField(query,{query=it},singleLine=true,modifier=Modifier.fillMaxWidth(),textStyle=LocalTextStyle.current.copy(color=p.text),cursorBrush=SolidColor(p.text))
                }
            }else if(browse)Text(initialPack.ifBlank{"My stickers"},Modifier.weight(1f),color=p.text)
            else Row(Modifier.weight(1f).clip(CircleShape).border(1.dp,p.divider,CircleShape),verticalAlignment=Alignment.CenterVertically){
                repeat(3){i->
                    Box(Modifier.weight(1f).background(if(tab==i)p.pill else Color.Transparent).clickable{tab=i}.height(34.dp),contentAlignment=Alignment.Center){
                        when(i){
                            0->Icon(Icons.Default.EmojiEmotions,"Emoji",tint=p.textDim)
                            1->Icon(Icons.Default.Gif,"GIF",tint=p.textDim)
                            else->LineSymbol("sticker",p.text,"Stickers")
                        }
                    }
                }
            }
            TextButton(onClick={if(browse)close() else {manage=!manage;tab=2}}){Text(if(manage)"Done" else "Manage",color=p.text)}
        }
        if(busy || loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(tab==0)LazyVerticalGrid(GridCells.Fixed(7),Modifier.weight(1f)){
            items(supported){value->Text(value,Modifier.clickable{emoji(value)}.padding(vertical=7.dp),textAlign=TextAlign.Center,fontSize=25.sp)}
        }else if(tab==1)Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){
            TextButton(onClick={openGif.launch("image/gif")}){Text("Send a GIF as a document")}
        }else{
            LazyVerticalGrid(GridCells.Fixed(5),Modifier.weight(1f).padding(horizontal=4.dp)){
                if(query.isBlank() && filter=="all")item{
                    Column(Modifier.aspectRatio(1f).padding(4.dp).clip(RoundedCornerShape(10.dp)).background(p.pill).clickable{create()},
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Icon(Icons.Default.AddBox,null,tint=p.text,modifier=Modifier.size(22.dp))
                        Text("Create\nsticker",fontSize=11.sp,lineHeight=12.sp,color=p.text,textAlign=TextAlign.Center)
                    }
                }
                items(local.entries.toList(),key={it.key}){(hash,file)->
                    var menu by remember(hash){mutableStateOf(false)}
                    val anchor=remember(hash){FingerAnchor()}
                    fun toggle(){
                        if(hash in batch)batch.remove(hash)
                        else if(batch.size<30)batch[hash]=file else ctx.notice("Select up to 30 stickers")
                    }
                    Box(Modifier.aspectRatio(1f)){
                        coil.compose.AsyncImage(file,if(manage)"Manage sticker" else "Saved sticker",
                            Modifier.fillMaxSize().stickerAnchor(anchor).combinedClickable(enabled=!busy,
                                onClick={if(batch.isNotEmpty())toggle() else pick(file,null,false)},
                                onLongClick={if(batch.isEmpty())menu=true else toggle()}).padding(4.dp))
                        if(hash in batch)Icon(Icons.Default.CheckCircle,"Selected",Modifier.align(Alignment.TopEnd)
                            .background(p.bg,CircleShape),tint=MaterialTheme.colorScheme.primary)
                        Box(Modifier.absoluteOffset{anchor.point}){
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                            val star=options?.on("star","sticker:"+hash)==true
                            fun choose(){menu=false;batch[hash]=file}
                            DropdownMenuItem(text={Text(if(star)"Remove from Favorites" else "Add to Favorites")},onClick={
                                choose();batchAction{k,_->prefs.saveOption("star",if(star)"" else "true","sticker:"+k)}
                            })
                            DropdownMenuItem(text={Text("Edit or change pack")},onClick={menu=false;pick(file,null,true)})
                            DropdownMenuItem(text={Text("Save to device")},onClick={
                                menu=false;singleFile=file;deviceSave.launch("sticker-"+hash.take(16)+".webp")
                            })
                            DropdownMenuItem(text={Text("Forward")},onClick={choose();forwarding=true})
                            DropdownMenuItem(text={Text("Select multiple")},onClick={choose()})
                            DropdownMenuItem(text={Text("Remove from this device",color=MaterialTheme.colorScheme.error)},onClick={choose();remove=true})
                        }
                        }
                    }
                }
                items(refs,key={"synced:"+it.id}){m->
                    var attempt by remember(m.id){mutableIntStateOf(0)}
                    var failed by remember(m.id){mutableStateOf(false)}
                    val file by produceState<File?>(null,m.id,attempt){
                        failed=false
                        try{
                            val source=StickerMedia.mediaFile(ctx,m)
                            val hash=withContext(Dispatchers.IO){StickerPack.fileId(source)}
                            ensureActive()
                            val expected=JSONObject(m.meta).optString("digest")
                            require(expected.isBlank() || expected==hash)
                            if(hash in suppressed || shown.getOrPut(hash){m.id}!=m.id)redundant[m.id]=true else value=source
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){failed=true}
                    }
                    Box(Modifier.aspectRatio(1f),contentAlignment=Alignment.Center){
                        if(failed)TextButton(onClick={attempt++}){Text("Retry")}
                        else if(file==null)CircularProgressIndicator(Modifier.size(20.dp))
                        else coil.compose.AsyncImage(file,"Synced sticker",Modifier.fillMaxSize().combinedClickable(
                            onClick={if(batch.isEmpty())pick(requireNotNull(file),m,false) else ctx.notice("Select saved stickers only")},onLongClick={pick(requireNotNull(file),m,true)}).padding(4.dp))
                    }
                }
                if(local.isEmpty() && refs.isEmpty() && !loading && (query.isNotBlank() || filter!="all"))
                    item(span={GridItemSpan(maxLineSpan)}){Text("No stickers here yet",Modifier.padding(16.dp),color=p.textDim)}
            }
            HorizontalDivider(color=p.divider,thickness=Dp.Hairline)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={filter="all";query=""}){Icon(Icons.Default.Schedule,"Recent",tint=if(filter=="all")p.text else p.textDim)}
                IconButton(onClick={filter="star";query=""}){Icon(if(filter=="star")Icons.Default.Star else Icons.Default.StarBorder,"Favorites",tint=p.text)}
                packs.forEach{name->
                    val cover=files.entries.firstOrNull{options?.get("pack","sticker:"+it.key)==name}?.value
                    IconButton(onClick={filter="pack:"+name;query=""}){
                        coil.compose.AsyncImage(cover,name,Modifier.size(39.dp).clip(RoundedCornerShape(10.dp))
                            .background(if(filter=="pack:"+name)p.pill else Color.Transparent).padding(2.dp))
                    }
                }
                IconButton(onClick=create){Icon(Icons.Default.LibraryAdd,"Create a sticker",tint=p.text)}
            }
        }
    }
}
