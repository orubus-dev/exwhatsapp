package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.liquidLens
import androidx.compose.ui.semantics.stateDescription
import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.data.rememberDeviceSave
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.drawBehind
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.components.*
import app.orubus.exwa.ui.theme.LocalPal
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun playStory(ready:Boolean,foreground:Boolean,holding:Boolean,paused:Boolean,panel:Boolean)=
    ready && foreground && !holding && !paused && !panel

internal fun Message.statusLiked() = !fromMe && !viewOnce && !deleted && chatId=="status@broadcast" &&
    reactions.lineSequence().any { it.substringAfterLast(':',"") in setOf("❤️","❤","💚") }

internal fun Message.statusReaction(desired:Boolean, now:Long):JSONObject? {
    val author=ownerKey()
    if(fromMe || deleted || viewOnce || id.isBlank() || chatId!="status@broadcast" || kind!="status" ||
        now-ts !in 0L until 86400000L || !app.orubus.exwa.call.CallWire.direct(author))return null
    // The core resolves only the author's devices and our linked devices.
    return JSONObject().put("chatId",author).put("id",id).put("emoji",if(desired)"❤️" else "")
}

@Composable
internal fun StoryPage(gestures:StoryGestures,m:Message,index:Int,count:Int,options:ExwaPrefs.Options,contact:app.orubus.exwa.data.Chat?,
                       reshare:(StatusSeed)->Unit,mute:()->Unit,prefs:ExwaPrefs,viewed:()->Unit, step:(Int)->Unit,close:()->Unit,chat:()->Unit,activity:(()->Unit)?=null,allowShare:Boolean=true,nextPost:Message?=null,fromStart:Boolean=false) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val meta=remember(m.meta){runCatching{JSONObject(m.meta)}.getOrNull()}
    val media=!m.deleted && (meta?.has("directPath")==true || meta?.has("localPath")==true)
    val mime=meta?.optString("mimetype")?.substringBefore(';').orEmpty().trim().lowercase()
    val kind=mime.substringBefore('/')
    val clip=media && kind in listOf("video","audio")
    var bytes by remember {mutableStateOf<java.io.File?>(null)}
    var stream by remember(m.storyKey()){mutableStateOf<VerifiedVideo?>(null)}
    // Keep authenticated media in the account's private cache for repeat viewing.
    var waiting by remember(m.storyKey()){mutableStateOf(false)}
    var ready by remember {mutableStateOf(!media)}
    var error by remember {mutableStateOf(false)}
    var attempt by remember {mutableIntStateOf(0)}
    var progress by remember {mutableFloatStateOf(0f)}
    val seeking=gestures.seeking && ready && !error
    val holding=gestures.paused
    val target=if(seeking)gestures.position else null
    val clean=gestures.hint && gestures.boost==0f && !gestures.latched
    val controls by androidx.compose.animation.core.animateFloatAsState(
        if(clean || seeking)0f else 1f,androidx.compose.animation.core.tween(120),label="Status controls")
    var paused by remember {mutableStateOf(m.body.length>350 || m.deleted)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var foreground by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var reported by remember(m.storyKey()){mutableStateOf(false)}
    var finished by remember {mutableStateOf(false)}
    var menu by remember {mutableStateOf(false)}
    val speed=gestures.rate
    val liveSpeed by rememberUpdatedState(speed)
    var exporting by remember {mutableStateOf(false)}
    val save=rememberDeviceSave(mime.ifBlank{"application/octet-stream"}){uri->
        if(uri==null)exporting=false else scope.launch {
            val saved=withContext(Dispatchers.IO){runCatching {
                check(System.currentTimeMillis()-m.ts in 0L until 86400000L)
                uri.write(ctx){out->requireNotNull(bytes).inputStream().use{it.copyTo(out,65536)}}
            }.isSuccess}
            ctx.notice(if(saved)uri.result else "Couldn’t save status")
            exporting=false
        }
    }
    val advance by rememberUpdatedState(step)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){foreground=false}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){foreground=true}
    var replying by remember {mutableStateOf(false)}
    var draft by remember {mutableStateOf("")}
    var saving by remember {mutableStateOf(false)}
    var pendingLike by remember(m.storyKey()){mutableStateOf<Boolean?>(null)}
    val captionScroll=rememberScrollState()
    LaunchedEffect(captionScroll){
        snapshotFlow{captionScroll.isScrollInProgress}.collect{if(it)paused=true}
    }
    var portraitOpen by remember{mutableStateOf(false)}
    val playing=playStory(ready,foreground,holding,paused,menu||exporting||error||replying||portraitOpen||saving)
    LaunchedEffect(attempt) {
        if(!media)return@LaunchedEffect
        error=false
        ready=false
        bytes=null
        stream=null
        progress=0f
        finished=false
        if(kind !in setOf("image","video","audio")){error=true;return@LaunchedEffect}
        try {
            withContext(Dispatchers.IO){prioritizeStatus(ctx,m)}
            bytes=StickerMedia.mediaFile(ctx,m.copy(kind=kind),stream={stream=it})
        }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    LaunchedEffect(ready,attempt,error){
        waiting=false
        if(!ready && !error){kotlinx.coroutines.delay(230);waiting=true}
    }
    LaunchedEffect(ready,bytes) {
        val file=bytes
        if(ready && file!=null)withContext(Dispatchers.IO){StoryArtwork.save(m,file,kind)}
    }
    LaunchedEffect(ready,foreground,error,m.ts,options) {
        if(!ready || !foreground || error || reported)return@LaunchedEffect
        // A cache fill while backgrounded does not count as viewing a story.
        // Wait for a frame, then recheck expiry and actual lifecycle state.
        withFrameNanos {}
        if(!canPresentStory(ready,foreground && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                error,reported,m.ts,System.currentTimeMillis()))return@LaunchedEffect
        reported=true
        viewed()
        if(!m.deleted && !m.fromMe && !options.quiet(m.ownerKey()) && !options.quiet(m.sender) && !options.on("anonymous",default=true))
            runCatching {CoreBus.request("status.viewed",JSONObject().put("id",m.id).put("chatId",m.chatId))}
    }
    LaunchedEffect(playing,finished) {
        if(!playing)return@LaunchedEffect
        if(finished){
            if(canPresentStory(ready,foreground && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                    error,false,m.ts,System.currentTimeMillis()))advance(1)
            return@LaunchedEffect
        }
        if(clip)return@LaunchedEffect
        var last=android.os.SystemClock.elapsedRealtime()
        val duration=(5000+m.body.length*47).coerceAtMost(30000)
        while(progress<1f){
            delay(32)
            val now=android.os.SystemClock.elapsedRealtime()
            progress+= (now-last).toFloat()*liveSpeed/duration
            last=now
        }
        finished=true
    }
    LaunchedEffect(target){
        if(target!=null){
            progress=target
            finished=false
        }
    }
    // Resolve the next item only after this one can play. Authentication
    // finishes in the private cache before a player may use the file.
    LaunchedEffect(ready,error,foreground,nextPost?.storyKey(),nextPost?.meta){
        val next=nextPost ?: return@LaunchedEffect
        if(!ready || error || !foreground || next.deleted || next.viewOnce)return@LaunchedEffect
        delay(180)
        try {
            withContext(Dispatchers.IO) {
                if(System.currentTimeMillis()-next.ts !in 0L until 86400000L)return@withContext
                val net=ctx.getSystemService(android.net.ConnectivityManager::class.java) ?:return@withContext
                if(net.restrictBackgroundStatus==android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
                    return@withContext
                val info=JSONObject(next.meta)
                val budget=storyPreviewBudget(next,info,!net.isActiveNetworkMetered)
                if(budget<=0)return@withContext
                val item=next.copy(kind=info.optString("mimetype").substringBefore('/'))
                if(StickerMedia.cached(ctx,item,info)==null)
                    StickerMedia.mediaFile(ctx,item,previewOnly=true,previewBudget=budget)
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(_:Exception){ /* Opening the post retries through the normal player. */ }
    }
    val peer=m.ownerKey()
    val canReply=!m.fromMe && !m.deleted && app.orubus.exwa.call.CallWire.direct(peer)
    var confirmedLike by remember(m.storyKey(),m.reactions){mutableStateOf(m.statusLiked())}
    val liked=pendingLike ?: confirmedLike
    fun like(){
        if(pendingLike!=null || !canReply)return
        val desired=!liked
        val payload=m.statusReaction(desired,System.currentTimeMillis()) ?:run {
            ctx.notice("This status is no longer available.")
            return
        }
        pendingLike=desired
        scope.launch{
            try{
                val result=CoreBus.request("messages.react",payload)
                check(result.optBoolean("ok"))
                confirmedLike=desired
            }catch(e:kotlinx.coroutines.CancellationException){
                if(!kotlinx.coroutines.currentCoroutineContext().isActive)throw e
                ctx.notice("Like not confirmed. Check the connection and try again.")
            }catch(_:Exception){ctx.notice("Like not confirmed. Try again.")}
            finally{pendingLike=null}
        }
    }
    var sticker by remember{mutableStateOf(false)}
    var attach by remember{mutableIntStateOf(0)}
    var recording by remember{mutableStateOf(false)}
    val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus=remember{androidx.compose.ui.focus.FocusRequester()}
    fun collapse(){
        if(recording || saving)return
        keyboard?.hide()
        sticker=false
        replying=false
    }
    fun send(reply:String){
        if(saving || !canReply || reply.isBlank() || reply.length>4096)return
        saving=true
        val body=reply.trim()
        scope.launch{
            try{
                check(System.currentTimeMillis()-m.ts in 0L until 86400000L)
                Outbox.enqueue(ctx,"messages.reply",JSONObject().put("to",peer).put("text",body)
                    .put("quoteId",m.id).put("quoteAuthor",peer)
                    .put("quoteBody",m.body.take(4096).ifBlank{"Status"}))
                if(body==draft.trim())draft=""
                saving=false
                collapse()
                ctx.notice("Reply queued")
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){ctx.notice("Couldn’t queue reply. Try again.")}
            finally{saving=false}
        }
    }
    androidx.activity.compose.BackHandler{
        when{sticker -> sticker=false;replying -> collapse();else -> close()}
    }
    val ime=inboxKeyboardOpen()
    val screen=androidx.compose.ui.platform.LocalConfiguration.current
    val compactReply=replying && ime && screen.screenHeightDp<480
    var hadKeyboard by remember{mutableStateOf(false)}
    LaunchedEffect(ime,replying,sticker,attach,recording){
        if(!replying || sticker || attach!=0 || recording)hadKeyboard=false
        else if(ime)hadKeyboard=true
        else if(hadKeyboard){hadKeyboard=false;collapse()}
    }
    val host=ctx as? android.app.Activity
    DisposableEffect(host){
        val bars=host?.let{androidx.core.view.WindowCompat.getInsetsController(it.window,it.window.decorView)}
        val top=bars?.isAppearanceLightStatusBars
        val bottom=bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars=false
        bars?.isAppearanceLightNavigationBars=false
        onDispose{
            if(top!=null)bars.isAppearanceLightStatusBars=top
            if(bottom!=null)bars.isAppearanceLightNavigationBars=bottom
        }
    }
    StoryViewport(gestures,options.on("statusHoldSpeed",default=true),ready && !error,
        {progress},step,{up->
            if(!replying && !menu && !recording && !saving && !exporting && !portraitOpen){
                when {
                    !up -> close()
                    m.fromMe -> activity?.invoke()
                    canReply -> replying=true
                }
            }
        }){
        Box(Modifier.fillMaxSize().background(if(media) Color.Black else storyColor(m))) {
            val data=bytes
            val eligible=allowShare && m.canReshare(options,System.currentTimeMillis()) && (!media || ready && data!=null) && !exporting
            fun repost(){
                if(!eligible || exporting)return
                menu=false
                paused=true
                exporting=true
                scope.launch{
                    try{
                        val seed=prepareReshare(ctx,m,kind,data)
                        reshare(seed)
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){ctx.notice("Couldn’t prepare this update.")}
                    finally{exporting=false}
                }
            }
            if(media && !ready && !error)StoryArtwork.get(m)?.let{
                coil.compose.AsyncImage(it,null,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Fit)
            }
            val playable=data ?: stream?.target
            if(media && playable!=null && !error){
                if(clip){
                    key(playable){StoryPlayer(m,playable,stream,kind=="audio",playing,speed,target,fromStart,
                        {ready=true},{progress=it},{error=true},{finished=true})}
                }else coil.compose.AsyncImage(data,"Image status",Modifier.fillMaxSize(),
                    onSuccess={ready=true},onError={error=true})
            }
            if(waiting && !ready && !error) CircularProgressIndicator(Modifier.align(Alignment.Center),color=Color.White)
            Box(Modifier.fillMaxSize().graphicsLayer{alpha=controls}.background(Brush.verticalGradient(0f to Color.Black.copy(.78f),
                .2f to Color.Transparent,.73f to Color.Transparent,1f to Color.Black.copy(.85f)))
                .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}})
            if(!media && !replying) {
                BoxWithConstraints(Modifier.fillMaxSize().background(storyColor(m)).safeDrawingPadding()
                    .padding(horizontal=20.dp).padding(top=74.dp,bottom=90.dp),contentAlignment=Alignment.Center) {
                    var full by remember(m.id){mutableStateOf(false)}
                    var clipped by remember(m.id,maxHeight,maxWidth){mutableStateOf(false)}
                    val size=if(m.body.length<90)30.sp else 21.sp
                    val line=if(m.body.length<90)38.sp else 28.sp
                    val capacity=with(androidx.compose.ui.platform.LocalDensity.current){
                        ((maxHeight-50.dp).toPx()/line.toPx()).toInt().coerceAtLeast(1)
                    }
                    Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Text(m.body,Modifier.weight(1f,fill=false).then(if(full)Modifier.verticalScroll(captionScroll) else Modifier),
                            maxLines=if(full)Int.MAX_VALUE else capacity,overflow=TextOverflow.Ellipsis,
                            onTextLayout={if(!full)clipped=it.hasVisualOverflow},
                            color=Color.White,fontSize=size,lineHeight=line,
                            fontWeight=FontWeight.Medium,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        if(full || clipped)TextButton(onClick={full=!full;paused=true}){
                            Text(if(full)"Show less" else "Read more",color=Color.White,fontWeight=FontWeight.Bold)
                        }
                    }
                }
            }
            if(error)Button(onClick={attempt++},modifier=Modifier.align(Alignment.Center)){Text("Unavailable · Retry")}
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Top))
                .navigationBarsPadding().padding(horizontal=6.dp,vertical=8.dp)){
                if(target!=null) {
                    LinearProgressIndicator(progress={target},modifier=Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color=Color.White,trackColor=Color.White.copy(.32f))
                }else Row(Modifier.fillMaxWidth().graphicsLayer{alpha=controls},horizontalArrangement=Arrangement.spacedBy(if(count>35)1.dp else 3.dp)) {
                    repeat(count){n->
                        // Progress changes invalidate only this strip, never the media layout.
                        Box(Modifier.weight(1f).height(3.dp).clip(CircleShape)
                            .background(Color.White.copy(.34f)).drawBehind {
                                val fill=when {n<index->1f; n>index->0f; else->progress.coerceIn(0f,1f)}
                                val width=size.width*fill
                                val start=if(layoutDirection==androidx.compose.ui.unit.LayoutDirection.Rtl)size.width-width else 0f
                                drawRect(Color.White,androidx.compose.ui.geometry.Offset(start,0f),
                                    androidx.compose.ui.geometry.Size(width,size.height))
                            })
                    }
                }
                Row(Modifier.graphicsLayer{alpha=controls}.storyShade(media,true).padding(top=4.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=close,modifier=Modifier.width(34.dp)){Icon(Icons.Filled.ArrowBackIosNew,"Back",Modifier.size(21.dp),tint=Color.White)}
                    if(!compactReply){
                        if(contact==null)Avatar(m.displayName(),36.dp,m.ownerKey().hashCode())
                        else ExpandableAvatar(contact,36.dp){portraitOpen=it}
                    }
                    Column(Modifier.weight(1f).padding(start=10.dp)){
                        Text(m.displayName(),color=Color.White,fontSize=14.sp,lineHeight=17.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        val minutes=((System.currentTimeMillis()-m.ts)/60000).coerceAtLeast(0)
                        if(!compactReply)Text(when{m.deleted->"Retained locally";minutes==0L->"Now";minutes<60->minutes.toString()+"m";else->(minutes/60).toString()+"h"},
                            color=Color.White,fontSize=12.sp,lineHeight=15.sp)
                    }
                    if(paused)IconButton(onClick={paused=!paused}){Icon(if(paused)Icons.Filled.PlayArrow else Icons.Filled.Pause,if(paused)"Resume" else "Pause",tint=Color.White)}
                    Box {
                        IconButton(onClick={menu=true}){Icon(Icons.Filled.MoreHoriz,"Status options",Modifier.size(22.dp).border(1.5.dp,Color.White,CircleShape).padding(2.dp),tint=Color.White)}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            if(!m.fromMe && !m.deleted && m.sender.isNotBlank()){
                                DropdownMenuItem(text={Text(if(options.on("mutedStatus",m.ownerKey()))"Unmute updates" else "Mute updates")},
                                    onClick={menu=false;paused=true;mute()})
                                if(app.orubus.exwa.call.CallWire.direct(m.ownerKey()))
                                    DropdownMenuItem(text={Text("Open chat")},onClick={menu=false;chat()})
                            }
                            DropdownMenuItem(text={Text(if(paused)"Resume" else "Pause")},onClick={menu=false;paused=!paused})
                            DropdownMenuItem(text={Text("Previous")},onClick={menu=false;step(-1)})
                            DropdownMenuItem(text={Text("Next")},onClick={menu=false;step(1)})
                            if(options.on("statusHoldSpeed",default=true))DropdownMenuItem(text={Text("Speed  "+speed+"×")},onClick={
                                gestures.locked=if(speed>=3f)1f else speed+.5f;menu=false
                            })
                            if(eligible)DropdownMenuItem(text={Text("Reshare to my status")},onClick={repost()})
                            if(options.on("saveStatus",default=true)){
                                if(m.body.isNotBlank())ExportText(m.body,"Save text")
                                if(data!=null)DropdownMenuItem(text={Text("Save "+kind)},onClick={
                                    exporting=true
                                    menu=false
                                    runCatching{save.launch("status."+(android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"))}.onFailure{exporting=false;ctx.notice("File picker unavailable.")}
                                })
                            }
                        }
                    }
                }
                // Reserve the action row first. Captions can scroll in the space left
                // between the author and the reply controls, even in landscape.
                Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer{alpha=controls},contentAlignment=Alignment.BottomCenter){
                    if(!replying && media && m.body.isNotBlank())StoryCaption(m.body,captionScroll){paused=true}
                }
                if(!replying && !clean && !seeking){
                    if(m.fromMe && activity!=null){
                        IconButton(onClick=activity,modifier=Modifier.align(Alignment.CenterHorizontally)
                            .background(Color.Black.copy(.32f),CircleShape)){
                            Icon(Icons.Filled.Visibility,"Views and replies",tint=Color.White,modifier=Modifier.size(24.dp))
                        }
                    }else if(canReply || eligible){
                        Row(Modifier.fillMaxWidth().storyShade(media,false).padding(start=7.dp,end=4.dp,top=9.dp,bottom=6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                            if(canReply){
                                Row(Modifier.weight(1f).clip(CircleShape).background(Color(0xff20282c))
                                    .clickable{replying=true}.heightIn(min=42.dp).padding(start=12.dp,end=4.dp),
                                    verticalAlignment=Alignment.CenterVertically){
                                    Text(draft.ifBlank{"Reply"},Modifier.weight(1f),fontSize=15.sp,color=Color.White,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }else Spacer(Modifier.weight(1f))
                            if(eligible)RoundAction("Reshare",Icons.Filled.Repeat){repost()}
                            if(canReply)StatusHeart(liked,pendingLike!=null,::like)
                        }
                    }
                }
            }
            if(target!=null){
                Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=72.dp)
                    .background(Color.Black.copy(.72f),CircleShape).padding(horizontal=14.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(if(gestures.forward)Icons.Filled.FastForward else Icons.Filled.FastRewind,
                        if(gestures.forward)"Seek forward" else "Rewind",Modifier.size(18.dp),tint=Color.White)
                    Text("  "+(target*100).toInt()+"%",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                }
            }else if(speed!=1f && !replying && !clean){
                Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=72.dp)
                    .clip(CircleShape).background(Color.Black.copy(.72f)).clickable{gestures.locked=1f;gestures.release()}
                    .padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    val pinned=gestures.latched || gestures.boost==0f
                    Icon(if(pinned)Icons.Filled.Lock else Icons.Filled.FastForward,
                        if(pinned)"Speed locked. Tap for normal speed" else "Fast playback",Modifier.size(17.dp),tint=Color.White)
                    Text("  "+speedLabel(speed)+if(!pinned)"  ↓ Slide to lock" else "",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                }
            }
            if(replying && canReply){
                Box(Modifier.fillMaxSize().background(Color.Black.copy(.52f)).pointerInput(recording,saving){
                    detectTapGestures{collapse()}
                })
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()){
                    val short=maxHeight<184.dp
                    val compact=maxHeight<338.dp
                    val lines=storyReplyLines(maxHeight.value,androidx.compose.ui.platform.LocalDensity.current.fontScale)
                    Column(Modifier.fillMaxSize()){
                        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.TopCenter){
                            if(!short && draft.isEmpty() && !recording && !sticker)
                                StoryReactions(compact,saving,{sticker=true},::send)
                        }
                        Row(Modifier.fillMaxWidth().background(Color(0xff1c1d1f))
                            .padding(horizontal=if(compact)6.dp else 10.dp,vertical=if(short)3.dp else 8.dp),
                            horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){
                            if(!recording){
                                RoundAction("Attach",Icons.Default.Add){attach=1}
                                Row(Modifier.weight(1f).popupPanel(Color(0x80202020),21.dp)
                                    .border(.65.dp,Color.White.copy(.3f),RoundedCornerShape(21.dp)).padding(start=11.dp),
                                    verticalAlignment=Alignment.CenterVertically){
                                    androidx.compose.foundation.text.BasicTextField(draft,{draft=it.take(4096)},
                                        Modifier.weight(1f).focusRequester(focus).padding(vertical=4.dp)
                                            .semantics{contentDescription="Reply to "+m.displayName()},
                                        maxLines=lines,enabled=!saving,
                                        cursorBrush=androidx.compose.ui.graphics.SolidColor(Color(0xff25d366)),
                                        textStyle=LocalTextStyle.current.copy(color=Color.White,fontSize=16.sp,lineHeight=20.sp))
                                    IconButton(onClick={sticker=!sticker},modifier=Modifier.size(40.dp)){
                                        if(sticker)Icon(Icons.Default.Keyboard,"Keyboard",tint=Color.White)
                                        else LineSymbol("sticker",Color.White,"Stickers",modifier=Modifier.size(21.dp))
                                    }
                                }
                                if(draft.isBlank())RoundAction("Camera",Icons.Default.PhotoCamera){attach=2}
                                LaunchedEffect(sticker,attach){
                                    if(sticker || attach!=0)keyboard?.hide() else {focus.requestFocus();keyboard?.show()}
                                }
                            }
                            if(draft.isNotBlank())RoundAction("Send reply",Icons.Default.Send,Color(0xff25d366),Color.Black){send(draft)}
                            else Box(if(recording)Modifier.fillMaxWidth() else Modifier.size(42.dp).background(Color(0xff25d366),CircleShape)){
                                VoiceRecorder(peer,Color(0xff25d366),{recording=it},false,reply=m,
                                    onSent={recording=false;collapse()},onError={ctx.notice(it)})
                            }
                        }
                        if(sticker && !recording)StickerShelf(peer,{draft=(draft+it).take(4096)},{sticker=false})
                    }
                }
                if(attach!=0)Attachments(peer,null,attach==2,"",{attach=0},null)
            }
        }
    }
}

// Shield the actual bounds of controls over bright videos, including larger
// labels and landscape windows where a screen-percentage fade ends too early.
private fun Modifier.storyShade(media:Boolean,top:Boolean):Modifier{
    if(!media)return this
    return drawBehind{
        val edge=26.dp.toPx()
        val dark=Color.Black.copy(.68f)
        val brush=if(top)Brush.verticalGradient(listOf(dark,Color.Transparent),startY=size.height,endY=size.height+edge)
            else Brush.verticalGradient(listOf(Color.Transparent,dark),startY=-edge,endY=0f)
        drawRect(brush,topLeft=androidx.compose.ui.geometry.Offset(-8.dp.toPx(),-100.dp.toPx()),
            size=androidx.compose.ui.geometry.Size(size.width+16.dp.toPx(),size.height+200.dp.toPx()))
    }
}

@Composable
internal fun StoryCaption(text:String,scroll:ScrollState,pause:()->Unit){
    var expanded by remember(text){mutableStateOf(false)}
    val density=androidx.compose.ui.platform.LocalDensity.current
    val measure=androidx.compose.ui.text.rememberTextMeasurer()
    val style=LocalTextStyle.current.copy(color=Color.White,fontSize=17.sp,lineHeight=22.sp,
        textAlign=androidx.compose.ui.text.style.TextAlign.Start)
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xff090d10).copy(if(expanded).95f else .84f))
        .padding(horizontal=12.dp,vertical=6.dp),contentAlignment=Alignment.BottomStart){
        val lines=if(maxHeight<120.dp)1 else (90f/(22f*density.fontScale)).toInt().coerceIn(1,3)
        val width=constraints.maxWidth.coerceAtLeast(1)
        val collapsed=remember(text,measure,style,width,lines){
            val limit=androidx.compose.ui.unit.Constraints(maxWidth=width)
            val layout=measure.measure(text,style=style,maxLines=lines,constraints=limit)
            if(!layout.hasVisualOverflow)null else{
                val boundaries=java.text.BreakIterator.getCharacterInstance().apply{setText(text)}
                var end=layout.getLineEnd(layout.lineCount-1,true)
                fun preview()=androidx.compose.ui.text.buildAnnotatedString{
                    append(text.take(end).trimEnd())
                    append("… ")
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight=FontWeight.Bold))
                    append("Read more")
                    pop()
                }
                var value=preview()
                while(end>0 && measure.measure(value,style=style,maxLines=lines,constraints=limit).hasVisualOverflow){
                    end=boundaries.preceding(end).coerceAtLeast(0)
                    value=preview()
                }
                value
            }
        }
        if(collapsed==null)Text(text,style=style,modifier=Modifier.fillMaxWidth(),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        else if(expanded){
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).clickable(onClickLabel="Show less"){expanded=false}){
                Text(text,style=style)
                Text("Show less",style=style,fontWeight=FontWeight.Bold)
            }
        }else Text(collapsed,Modifier.fillMaxWidth().clickable(onClickLabel="Read more"){pause();expanded=true},style=style)
    }
}

internal fun storyReplyLines(available:Float,fontScale:Float):Int =
    ((available-92f)/(20f*fontScale.coerceAtLeast(1f))).toInt().coerceIn(1,4)

@Composable
private fun StoryReactions(compact:Boolean,saving:Boolean,stickers:()->Unit,send:(String)->Unit){
    val density=androidx.compose.ui.platform.LocalDensity.current
    Column(Modifier.widthIn(max=290.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(top=if(compact)58.dp else 82.dp),horizontalAlignment=Alignment.CenterHorizontally){
        if(!compact)Text("Tap to send",color=Color.White,fontSize=14.sp)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            if(compact)Text("Tap to send",Modifier.weight(1f,fill=false),maxLines=1,
                overflow=TextOverflow.Ellipsis,color=Color.White,fontSize=13.sp)
            Row(Modifier.padding(vertical=if(compact)3.dp else 12.dp)
                .background(Color.White.copy(.26f),CircleShape).padding(3.dp)){
                Box(Modifier.size(50.dp,30.dp).background(Color.White.copy(.18f),CircleShape),contentAlignment=Alignment.Center){
                    Icon(Icons.Default.SentimentSatisfiedAlt,"Emoji",Modifier.size(20.dp),tint=Color.White)
                }
                Box(Modifier.size(50.dp,30.dp).clip(CircleShape).clickable(onClick=stickers),contentAlignment=Alignment.Center){
                    LineSymbol("sticker",Color.White,"Stickers",modifier=Modifier.size(20.dp))
                }
            }
        }
        for(row in reactions.chunked(4))Row(Modifier.fillMaxWidth()){
            for(emoji in row)Box(Modifier.weight(1f).height(if(compact)46.dp else 60.dp).clip(CircleShape)
                .clickable(enabled=!saving,onClickLabel="Send reaction"){send(emoji)},contentAlignment=Alignment.Center){
                Text(emoji,fontSize=with(density){30.dp.toSp()},lineHeight=with(density){39.dp.toSp()})
            }
        }
    }
}

private val reactions=listOf("😍","😂","😮","😢","🙏","👏","🎉","💯")

@Composable
private fun StatusHeart(liked:Boolean,pending:Boolean,toggle:()->Unit){
    val green=Color(0xff25d366)
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if(liked && app.orubus.exwa.features.LocalMotion.current)1.15f else 1f,
        androidx.compose.animation.core.spring(dampingRatio=.55f,stiffness=420f),label="Status heart")
    IconToggleButton(checked=liked,onCheckedChange={toggle()},enabled=!pending,
        modifier=Modifier.size(48.dp).semantics {
            stateDescription=when{pending->"Updating like";liked->"Liked";else->"Not liked"}
        }){
        Box(Modifier.size(40.dp).liquidLens(CircleShape,Color.Black)
            .background(Color.Black.copy(.25f),CircleShape),contentAlignment=Alignment.Center){
            Icon(if(liked)Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                if(liked)"Remove like" else "Like status",
                Modifier.size(22.dp).graphicsLayer{scaleX=scale;scaleY=scale},tint=if(liked)green else Color.White)
            if(pending)CircularProgressIndicator(Modifier.size(37.dp),color=green,strokeWidth=1.5.dp)
        }
    }
}

@Composable
private fun RoundAction(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,
                        fill:Color=Color.White.copy(.18f),ink:Color=Color.White,action:()->Unit){
    IconButton(onClick=action,modifier=Modifier.size(48.dp)){
        Box(Modifier.size(40.dp).background(fill,CircleShape),contentAlignment=Alignment.Center){
            Icon(icon,label,Modifier.size(22.dp),tint=ink)
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun StoryPlayer(post:Message,data:java.io.File,stream:VerifiedVideo?,audio:Boolean,playing:Boolean,speed:Float,target:Float?,fromStart:Boolean,
                        ready:()->Unit,progress:(Float)->Unit,failed:()->Unit,ended:()->Unit){
    val ctx=LocalContext.current
    val bookmarks=remember(ctx){StoryProgress(ctx)}
    val player=remember(data,post.id){ExoPlayer.Builder(ctx).build()}
    fun keepPosition(){
        if(player.duration>0 && player.playbackState!=Player.STATE_IDLE){
            bookmarks.save(post,player.currentPosition,player.duration)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){
        player.pause()
        keepPosition()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){if(playing)player.play()}

    val finish by rememberUpdatedState(ended)
    DisposableEffect(player){
        val listener=object:Player.Listener{
            override fun onPlaybackStateChanged(state:Int){
                if(state==Player.STATE_READY)ready()
                if(state==Player.STATE_ENDED){
                    bookmarks.save(post,0L,1L)
                    finish()
                }
            }
            override fun onPlayerError(error:androidx.media3.common.PlaybackException){failed()}
        }
        player.addListener(listener)
        player.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT,true)
        val start=if(fromStart)0L else bookmarks.position(post)
        if(stream!=null)player.setMediaSource(stream.source(),start)
        else player.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(data)),start)
        player.prepare()
        onDispose {keepPosition();player.removeListener(listener);player.release()}
    }
    LaunchedEffect(player,target){
        if(target!=null && player.duration>0){
            player.seekTo((player.duration*target).toLong().coerceIn(0L,player.duration-1))
        }
    }
    LaunchedEffect(speed){player.setPlaybackSpeed(speed)}
    LaunchedEffect(playing){
        player.playWhenReady=playing
        if(!playing)keepPosition()
        var last=player.currentPosition
        while(playing){
            if(player.currentPosition-last>=1500){keepPosition();last=player.currentPosition}
            if(player.duration>0)progress(player.currentPosition.toFloat()/player.duration)
            delay(50)
        }
    }
    if(audio)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        Icon(Icons.Filled.GraphicEq,"Audio status",tint=Color.White,modifier=Modifier.size(92.dp))
    }else AndroidView(factory={PlayerView(it).apply{useController=false;this.player=player}},modifier=Modifier.fillMaxSize())
}

internal fun canPresentStory(ready:Boolean, resumed:Boolean, failed:Boolean, reported:Boolean,
                             timestamp:Long, now:Long):Boolean =
    ready && resumed && !failed && !reported && now-timestamp in 0L until 86_400_000L
