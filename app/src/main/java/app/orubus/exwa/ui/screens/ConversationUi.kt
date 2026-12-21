package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.*
import app.orubus.exwa.exwaActivity
import app.orubus.exwa.ui.components.*
import app.orubus.exwa.ui.theme.LocalPal
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import app.orubus.exwa.features.LocalMotion

// Keep only the destination mounted. A transition must never recreate a player,
// the outbox, a camera session or a screen that marks messages as read.
@Composable
internal fun pageEntrance(distance:Float=.11f,duration:Int=235,vertical:Boolean=false,fade:Boolean=true):Modifier {
    if(!LocalMotion.current)return Modifier
    val progress=remember {androidx.compose.animation.core.Animatable(0f)}
    LaunchedEffect(Unit) {
        progress.animateTo(1f,androidx.compose.animation.core.tween(duration,
            easing=androidx.compose.animation.core.LinearOutSlowInEasing))
    }
    val sign=if(androidx.compose.ui.platform.LocalLayoutDirection.current==androidx.compose.ui.unit.LayoutDirection.Rtl)-1 else 1
    // Keep glass controls on the window canvas, even after animation.
    if(app.orubus.exwa.glass.LocalLiquidMode.current)return Modifier.layout { measurable, constraints ->
        val child=measurable.measure(constraints)
        layout(child.width,child.height){
            val shift=((1f-progress.value)*minOf(child.width,520.dp.roundToPx())*distance).toInt()
            child.place(if(vertical)0 else shift*sign,if(vertical)shift else 0)
        }
    }
    return Modifier.graphicsLayer {
        val rest=1f-progress.value
        val shift=rest*minOf(size.width,520.dp.toPx())*distance
        if(vertical)translationY=shift else translationX=shift*sign
        alpha=if(fade)1f-.17f*rest else 1f
    }
}

// Slide live pages on the same window canvas as the glass capture. Never
// snapshot a private page, recompose the content per frame, or restart it
// halfway through a back gesture.
@Composable
internal fun SlidingPage(
    leaving:Boolean,
    ready:Boolean=true,
    settled:()->Unit={},
    closed:()->Unit,
    content:@Composable ()->Unit
){
    val motion=LocalMotion.current
    val slide=remember{androidx.compose.animation.core.Animatable(if(motion)0f else 1f)}
    val finish by rememberUpdatedState(closed)
    val entered by rememberUpdatedState(settled)
    val contentReady by rememberUpdatedState(ready)
    var moving by remember{mutableStateOf(motion)}
    LaunchedEffect(leaving,motion){
        moving=motion
        if(motion){
            // Allow the first cached page and scroll anchor to be placed before
            // revealing the list. Never wait for the network or a large import.
            if(!leaving && !contentReady) kotlinx.coroutines.withTimeoutOrNull(135L){
                snapshotFlow{contentReady}.first{it}
            }
            slide.animateTo(if(leaving)0f else 1f,androidx.compose.animation.core.tween(
                durationMillis=if(leaving)210 else 255,
                easing=androidx.compose.animation.core.CubicBezierEasing(.22f,.75f,.24f,1f)))
        }else slide.snapTo(if(leaving)0f else 1f)
        moving=false
        if(leaving)finish() else entered()
    }
    Box(Modifier.fillMaxSize()){
        Box(Modifier.fillMaxSize().layout{child,constraints->
            val page=child.measure(constraints)
            layout(page.width,page.height){
                page.placeRelative(((1f-slide.value)*page.width).toInt(),0)
            }
        }){content()}
        if(moving || leaving)Box(Modifier.fillMaxSize().pointerInput(Unit){
            awaitPointerEventScope { while(true)awaitPointerEvent().changes.forEach{it.consume()} }
        })
    }
}

// A small entrance for the new tab. Recomposition and receipt events leave it alone.
@Composable
internal fun sectionEntrance(index:Int):Modifier {
    val last=remember { intArrayOf(index) }
    val direction=remember(index){index.compareTo(last[0])}
    androidx.compose.runtime.SideEffect{last[0]=index}
    return androidx.compose.runtime.key(index){
        if(direction==0) Modifier else pageEntrance(direction*.047f,190)
    }
}

@Composable
internal fun viewerEntrance():Modifier {
    if(!LocalMotion.current)return Modifier
    val scale=remember{androidx.compose.animation.core.Animatable(.955f)}
    LaunchedEffect(Unit){scale.animateTo(1f,androidx.compose.animation.core.tween(215,
        easing=androidx.compose.animation.core.LinearOutSlowInEasing))}
    return Modifier.graphicsLayer {scaleX=scale.value;scaleY=scale.value}
}

internal val LocalImmersive=staticCompositionLocalOf{false}

internal fun edgeWindow(win:android.view.Window,immersive:Boolean){
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(win,false)
    win.statusBarColor=android.graphics.Color.TRANSPARENT
    win.navigationBarColor=android.graphics.Color.TRANSPARENT
    if(android.os.Build.VERSION.SDK_INT>=28){
        win.navigationBarDividerColor=android.graphics.Color.TRANSPARENT
        val mode=if(android.os.Build.VERSION.SDK_INT>=30)
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if(win.attributes.layoutInDisplayCutoutMode!=mode)win.attributes=win.attributes.apply{layoutInDisplayCutoutMode=mode}
    }
    if(android.os.Build.VERSION.SDK_INT>=29){
        win.isStatusBarContrastEnforced=false
        win.isNavigationBarContrastEnforced=false
    }
    val bars=androidx.core.view.WindowCompat.getInsetsController(win,win.decorView)
    val types=androidx.core.view.WindowInsetsCompat.Type.systemBars()
    bars.systemBarsBehavior=androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if(immersive)bars.hide(types) else bars.show(types)
}

@Composable
internal fun FullPage(close:()->Unit, dark:Boolean=LocalPal.current.dark, content:@Composable ()->Unit) {
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        val view=androidx.compose.ui.platform.LocalView.current
        val immersive=LocalImmersive.current
        LaunchedEffect(view,immersive,dark) {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let {win->
                edgeWindow(win,immersive)
                win.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if(dark)0xff141920.toInt() else android.graphics.Color.WHITE))
                win.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                val bars=androidx.core.view.WindowCompat.getInsetsController(win,win.decorView)
                bars.isAppearanceLightStatusBars=!dark
                bars.isAppearanceLightNavigationBars=!dark
            }
        }
        Surface(Modifier.fillMaxSize(),color=LocalPal.current.bg) {
            app.orubus.exwa.glass.GlassWindow {
                Box(Modifier.fillMaxSize().background(LocalPal.current.bg).displayCutoutPadding().then(pageEntrance())) {content()}
            }
        }
    }
}

@Composable
internal fun NewConversation(chats:List<Chat>, options:ExwaPrefs.Options,close:()->Unit,open:(String)->Unit) {
    val ctx=LocalContext.current
    var protected by remember {mutableStateOf<Set<String>?>(null)}
    var people by remember { mutableStateOf<List<HistoryReader.Contact>>(emptyList()) }
    var query by rememberSaveable {mutableStateOf("")}
    var loaded by remember {mutableStateOf(false)}
    var refresh by remember {mutableIntStateOf(0)}
    val prefs=remember(ctx){ExwaPrefs(ctx.applicationContext)}
    LaunchedEffect(options,refresh){
        loaded=false
        val vault=prefs.vaultChats.first()
        val links=prefs.localMatches.first()+prefs.phoneAliases.first()
        protected=options.privateAuthors(vault,links)
        people=runCatching{
            HistoryReader(ctx).contacts().filterNot{HistoryReader.base(it.jid) in protected.orEmpty()}
        }.getOrDefault(emptyList())
        loaded=true
    }
    fun available(id:String)=protected!=null && HistoryReader.base(id) !in protected.orEmpty() && !options.concealed(id)
    val directory=remember(people,chats,options,protected) {
        (chats.map { Triple(it.id,it.name,it.phone.orEmpty()) }+
            people.map {Triple(it.jid,it.name,it.number)}).filter {available(it.first)}
            .distinctBy{it.first}.distinctBy{it.third.ifBlank{it.first}}.sortedBy {it.second.lowercase()}
    }
    val entries=remember(directory,query){
        val term=query.trim()
        val digits=query.filter(Char::isDigit)
        directory.filter{it.second.contains(term,true) ||
            (digits.isNotEmpty() && it.third.filter(Char::isDigit).contains(digits))}
    }
    var space by rememberSaveable{mutableStateOf<Space?>(null)}
    space?.let{type->
        CreateSpace(type,directory,loaded && protected!=null,{space=null},open)
        return
    }
    var creating by rememberSaveable{mutableStateOf(false)}
    fun destination(number:String,alias:String?):String? {
        val id=number+"@s.whatsapp.net"
        val resolved=people.firstOrNull{it.number.filter(Char::isDigit)==number}?.jid
        val known=chats.firstOrNull{!it.isGroup && (it.id==id || it.id==alias || it.phone?.filter(Char::isDigit)==number)}?.id ?: resolved
        val identities=listOfNotNull(id,known,alias?.takeIf{it.isNotEmpty()})
        if(!identities.all{available(it)})return null
        return known ?: id.takeIf{alias!=null}
    }
    if(creating){
        NewContact(query,{creating=false}) { number,verifiedAlias ->
            creating=false
            val target=destination(number,verifiedAlias)
            if(target!=null)open(target)
            else {query="+"+number;refresh++}
        }
        return
    }
    FullPage(close){
        Column(Modifier.systemBarsPadding().imePadding().padding(horizontal=16.dp)) {
            ExwaTopBar("New chat",onBack=close)
            OutlinedTextField(query,{query=it.take(120)},singleLine=true,label={Text("Search names or numbers")},
                modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp))
            Spacer(Modifier.height(8.dp))
            val number=internationalNumber(query)
            val jid=number?.let{"$it@s.whatsapp.net"}
            val allowDirect=jid!=null && protected!=null && jid !in protected.orEmpty() && !options.concealed(jid) &&
                entries.none{it.first==jid || it.third.filter(Char::isDigit)==number}
            LazyColumn {
                item {
                    TextButton(onClick={creating=true}){
                        Icon(Icons.Default.PersonAdd,null)
                        Spacer(Modifier.width(12.dp))
                        Text("New contact")
                    }
                    if(query.isBlank())SpaceActions{space=it}
                }
                if(allowDirect) item(key="new:$number"){
                    val numberToCheck=requireNotNull(number)
                    val scope=rememberCoroutineScope()
                    var checking by remember{mutableStateOf(false)}
                    var unconfirmed by remember{mutableStateOf(false)}
                    val openChecked by rememberUpdatedState<(String)->Unit>{alias->
                        val target=destination(numberToCheck,alias)
                        if(target==null)unconfirmed=true else open(target)
                    }
                    TextButton(enabled=!checking,onClick={
                        checking=true
                        unconfirmed=false
                        scope.launch{
                            try{
                                val verified=checkSingleContact(numberToCheck)
                                if(internationalNumber(query)==numberToCheck){
                                    if(verified==null)unconfirmed=true else openChecked(verified)
                                }
                            }finally{checking=false}
                        }
                    }){
                        Icon(Icons.Default.ChatBubbleOutline,null)
                        Spacer(Modifier.width(12.dp))
                        Text(if(checking)"Checking…" else "Check and open +$numberToCheck")
                    }
                    if(unconfirmed)Text("Couldn’t confirm this conversation. Check the number or retry when online.",
                        fontSize=13.sp,color=LocalPal.current.textDim)
                }
                if(!allowDirect && entries.isEmpty())item {if(!loaded)LoadingRows("Contacts",3) else Text("No matching contacts",Modifier.padding(16.dp))}
                items(entries,key={it.first}) {entry->
                    Row(Modifier.fillMaxWidth().clickable {open(entry.first)}.padding(vertical=10.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Avatar(entry.second,44.dp,entry.first.hashCode())
                        Column(Modifier.padding(start=12.dp)){
                            Text(entry.second,fontWeight=FontWeight.SemiBold)
                            if(entry.third.isNotEmpty() && !entry.second.startsWith("+")) Text(entry.third,color=LocalPal.current.textDim,fontSize=13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SwipeChat(open:Boolean, setOpen:(Boolean)->Unit, chat:Chat, pin:()->Unit,archive:()->Unit,
                       mark:()->Unit,marked:Boolean,more:()->Unit,content:@Composable ()->Unit) {
    val limit=with(LocalDensity.current){156.dp.toPx()}
    var dx by remember(chat.id){mutableFloatStateOf(0f)}
    var moving by remember {mutableStateOf(false)}
    LaunchedEffect(open){if(!open && !moving)dx=0f}
    val pos by animateFloatAsState(if(open||moving)dx else 0f,
        if(moving || !LocalMotion.current)snap() else spring(stiffness=550f),label="Row reveal")
    Box(Modifier.fillMaxWidth().clipToBounds().pointerInput(chat.id,limit){
        detectHorizontalDragGestures(onDragStart={moving=true},
            onDragEnd={dx=when{dx>limit*.34f->limit;dx< -limit*.34f-> -limit;else->0f};moving=false;setOpen(dx!=0f)},
            onDragCancel={moving=false;dx=0f;setOpen(false)}){change,d->
                change.consume()
                dx=(dx+d).coerceIn(-limit,limit)
            }
    }){
        if(pos!=0f) Box(Modifier.matchParentSize()) {
            val left=pos>0
            Row(Modifier.align(if(left)Alignment.CenterStart else Alignment.CenterEnd).width(156.dp).fillMaxHeight()) {
                val actions=if(left)listOf((if(chat.pinned)"Unpin" else "Pin") to pin,(if(marked)"Unmark" else "Unread") to mark)
                else listOf("More" to more,(if(chat.archived)"Restore" else "Archive") to archive)
                actions.forEachIndexed {i,a->
                    Box(Modifier.weight(1f).fillMaxHeight().background(if(i==0)Color(0xFF515D69) else Color(0xFF006446))
                        .clickable{dx=0f;setOpen(false);a.second()},contentAlignment=Alignment.Center) {
                        Text(a.first,color=Color.White,fontSize=14.sp)
                    }
                }
            }
        }
        Box(Modifier.graphicsLayer {translationX=pos}.fillMaxWidth().background(LocalPal.current.bg)) {content()}
    }
}

@Composable
internal fun PersonPage(chatId:String, chat:Chat?, name:String, subtitle:String, calls:Boolean, options:ExwaPrefs.Options,
                         authors:Map<String,String>,edit:()->Unit,library:(String)->Unit,back:()->Unit,openMember:(String)->Unit) {
    val p=LocalPal.current
    Surface(Modifier.fillMaxSize(),color=p.bg,contentColor=p.text) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal=14.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            ExwaTopBar(if(chat?.isGroup==true)"Group info" else "Contact info",onBack=back)
            if(chat!=null) ExpandableAvatar(chat,96.dp) else Avatar(name,96.dp)
            Text(name,Modifier.padding(top=12.dp),fontSize=24.sp,lineHeight=29.sp,fontWeight=FontWeight.Bold)
            chat?.phone?.takeIf{!name.startsWith("+") && subtitle.trim()!=HistoryReader.formatted(it)}?.let{Text(HistoryReader.formatted(it),color=p.textDim)}
            if(subtitle.isNotBlank())Text(subtitle,Modifier.padding(8.dp),color=p.textDim)
            if(chat?.isGroup==true){
                var showing by remember {mutableStateOf(false)}
                var lookup by remember {mutableStateOf("")}
                val people=authors.filterKeys{!options.concealed(it) && memberAddress(it)}.toList().sortedBy{it.second.lowercase()}
                TextButton(onClick={showing=!showing}){Text("Senders in synced history · "+people.size)}
                if(showing) {
                    Text("This list includes past senders and may omit current members.",fontSize=13.sp,color=p.textDim)
                    OutlinedTextField(lookup,{lookup=it.take(90)},Modifier.fillMaxWidth(),singleLine=true,
                        label={Text("Find a sender")})
                    val matches=people.filter{it.second.contains(lookup.trim(),true)}
                    if(matches.isEmpty())Text("No matching senders",Modifier.padding(12.dp))
                    else LazyColumn(Modifier.fillMaxWidth().heightIn(max=272.dp)){
                        items(matches){(id,label)->
                            Row(Modifier.fillMaxWidth().clickable{openMember(id)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                                Avatar(label,34.dp,label.hashCode())
                                Text(label,Modifier.padding(start=10.dp))
                            }
                        }
                    }
                }
            }
            if(calls)CallActions(chat)
            if(chat?.isGroup!=true && memberAddress(chatId)) {
                Spacer(Modifier.height(14.dp))
                ProfileAbout(chatId,Modifier.clip(RoundedCornerShape(18.dp)).background(p.surfaceHi))
            }
            Spacer(Modifier.height(20.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.surfaceHi)){
                for ((key,title) in listOf("gallery" to "Media","documents" to "Documents","pins" to "Pinned","collect" to "Collections")) {
                    if(options.on(key,default=true)) Row(Modifier.fillMaxWidth().clickable{library(title)}.padding(16.dp)){
                        Text(title,Modifier.weight(1f))
                        Icon(Icons.Filled.ChevronRight,null)
                    }
                }
                Row(Modifier.fillMaxWidth().clickable(onClick=edit).padding(16.dp)) {
                    Icon(Icons.Filled.Tune,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)){
                        Text("Chat settings",fontWeight=FontWeight.Medium)
                        Text("Local details and privacy",fontSize=12.sp,lineHeight=16.sp,color=p.textDim)
                    }
                    Icon(Icons.Filled.ChevronRight,null)
                }
                if(chat!=null && !chat.isGroup)BlockControl(chat.id,name)
            }
        }
    }
}

internal fun internationalNumber(query:String):String? {
    val raw=query.trim()
    if(!raw.startsWith("+") || raw.drop(1).any{it !in "0123456789 ()-"})return null
    return raw.filter(Char::isDigit).takeIf{it.length in 7..15 && it.first()!='0'}
}

// A non-floating window uses the actual display bounds, including during rotation.
// Media stays secure by default. An ordinary profile photo inherits the
// activity's app-wide and private-chat screenshot policy.
@Composable
internal fun MediaWindow(close:()->Unit,lightSurface:Boolean=false,profilePhoto:Boolean=false,content:@Composable ()->Unit){
    val ctx=LocalContext.current
    val parent=rememberCompositionContext()
    val page by rememberUpdatedState(content)
    val exit by rememberUpdatedState(close)
    val immersive=LocalImmersive.current
    val motion=LocalMotion.current
    DisposableEffect(ctx,parent,immersive,motion,lightSurface,profilePhoto){
        val modal=androidx.activity.ComponentDialog(ctx,android.R.style.Theme_Material_NoActionBar)
        val win=requireNotNull(modal.window)
        if(!motion || profilePhoto)win.setWindowAnimations(0)
        val secure=android.view.WindowManager.LayoutParams.FLAG_SECURE
        val hostFlags=ctx.exwaActivity()?.window?.attributes?.flags ?: secure
        if(!profilePhoto || (hostFlags and secure)!=0)win.addFlags(secure) else win.clearFlags(secure)
        win.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        win.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if(lightSurface)android.graphics.Color.WHITE else 0xff17232d.toInt()))
        edgeWindow(win,immersive)
        modal.setCanceledOnTouchOutside(false)
        modal.onBackPressedDispatcher.addCallback(object:androidx.activity.OnBackPressedCallback(true){
            override fun handleOnBackPressed(){exit()}
        })
        val root=androidx.compose.ui.platform.ComposeView(modal.context)
        root.setParentCompositionContext(parent)
        root.setContent{
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides modal
            ){page()}
        }
        modal.setContentView(root)
        modal.show()
        win.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        edgeWindow(win,immersive)
        val bars=androidx.core.view.WindowCompat.getInsetsController(win,win.decorView)
        bars.isAppearanceLightStatusBars=lightSurface
        bars.isAppearanceLightNavigationBars=lightSurface
        onDispose{root.disposeComposition();modal.dismiss()}
    }
}

@Composable
internal fun ExpandableAvatar(chat:Chat,size:Dp,enabled:Boolean=true,visibility:(Boolean)->Unit={}){
    val thumb=portraitSource(chat)
    var expanded by remember(chat.id){mutableStateOf(false)}
    Box(Modifier.size(size).clip(CircleShape).clickable(enabled=enabled,onClickLabel="View profile photo"){
        expanded=true;visibility(true)
    }){Avatar(chat.name,size,chat.id.hashCode(),thumb)}
    if(!expanded)return
    val ctx=LocalContext.current
    val portraits=LocalPortraits.current
    var big by remember(chat.id,chat.customPhoto){mutableStateOf<String?>(null)}
    var finished by remember(chat.id){mutableStateOf(false)}
    LaunchedEffect(chat.id,chat.customPhoto){
        if(!chat.customPhoto && portraits!=null && CoreBus.connected){
            big=runCatching{portraits.preview(chat.id,true)}.getOrNull()
        }
        finished=true
    }
    fun close(){expanded=false;visibility(false)}
    MediaWindow({close()},profilePhoto=true){
        var zoom by remember{mutableFloatStateOf(1f)}
        var offset by remember{mutableStateOf(Offset.Zero)}
        var ratio by remember{mutableFloatStateOf(1f)}
        var area by remember{mutableStateOf(androidx.compose.ui.unit.IntSize.Zero)}
        fun clamp(pt:Offset)=clampPhotoPan(pt,area.width.toFloat(),area.height.toFloat(),ratio,zoom)
        val gesture=rememberTransformableState{factor,pan,_->
            val old=zoom
            zoom=(zoom*factor).coerceIn(1f,5f)
            offset=clamp(offset*(zoom/old)+pan)
        }
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xff1f2934),Color(0xff10151c),Color(0xff19222b)))).safeDrawingPadding()){
            val source=big ?: thumb
            val authorized=remember(big,source,chat.customPhoto){shareablePortrait(big,source,chat.customPhoto)}
            var loaded by remember(chat.id,source){mutableStateOf(false)}
            var pixels by remember(chat.id,source,authorized){mutableStateOf<android.graphics.Bitmap?>(null)}
            Box(Modifier.fillMaxSize().padding(vertical=58.dp).then(viewerEntrance()).clipToBounds().onSizeChanged{area=it}
                .transformable(gesture).pointerInput(chat.id){
                    detectTapGestures(onDoubleTap={point->
                        zoom=if(zoom>1f)1f else 2.5f
                        offset=clamp((Offset(area.width/2f,area.height/2f)-point)*(zoom-1))
                    })
                },contentAlignment=Alignment.Center){
                // Keep the current picture in the same transform while the full
                // image decodes. Changing URL must not restart a pinch or tap.
                val transform=Modifier.fillMaxSize().graphicsLayer{
                    scaleX=zoom;scaleY=zoom;translationX=clamp(offset).x;translationY=clamp(offset).y
                }
                if(!loaded){
                    Avatar(chat.name,144.dp,chat.id.hashCode(),thumb)
                    if(thumb!=null && source!=thumb)
                        coil.compose.AsyncImage(thumb,null,transform,contentScale=ContentScale.Fit)
                }
                if(source!=null)coil.compose.AsyncImage(
                    remember(ctx,source){coil.request.ImageRequest.Builder(ctx).data(source)
                        .size(2048,2048).allowHardware(false).diskCachePolicy(coil.request.CachePolicy.DISABLED).build()},
                    "Profile photo",transform,contentScale=ContentScale.Fit,onSuccess={r->
                        loaded=true
                        val d=r.result.drawable
                        if(d.intrinsicWidth>0 && d.intrinsicHeight>0)ratio=d.intrinsicWidth.toFloat()/d.intrinsicHeight
                        if(authorized)pixels=(d as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    },onError={if(source==big)big=null})
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={close()}){Icon(Icons.Filled.Close,"Close photo",tint=Color.White)}
                Text(chat.name,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=17.sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis,color=Color.White)
            }
            if(authorized)pixels?.let{image->
                key(chat.id,image){ProfilePhotoActions(chat.id,image,Modifier.align(Alignment.BottomCenter).padding(bottom=6.dp))}
            }
            if(finished && source==null)Text("No profile photo available",Modifier.align(Alignment.BottomCenter)
                .padding(bottom=24.dp),color=Color.White.copy(.78f),fontSize=14.sp)
        }
    }
}

@Composable
internal fun SettingsWindow(close:()->Unit,body:@Composable ()->Unit){
    val p=LocalPal.current
    MediaWindow(close,lightSurface=!p.dark){
        Surface(Modifier.fillMaxSize(),color=p.bg,contentColor=p.text){
            app.orubus.exwa.glass.GlassWindow {
                Box(Modifier.fillMaxSize().background(p.bg).displayCutoutPadding().then(pageEntrance())){body()}
            }
        }
    }
}
