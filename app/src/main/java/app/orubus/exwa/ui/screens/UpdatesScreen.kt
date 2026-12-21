package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.headerIcon

import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.glass.GlassFab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UpdatesScreen(prefs: app.orubus.exwa.data.ExwaPrefs?, onSettings: () -> Unit, openChat:(String)->Unit, contacts:List<Chat>,ownPhoto:String,excluded:Set<String>?,fullScreen:(Boolean)->Unit,selection:MutableState<String?>,launchComposer:(StatusSeed)->Unit) {
    var loading by remember { mutableStateOf(true) }
    var statuses by remember { mutableStateOf(listOf<Message>()) }

    // real statuses: everything the account's contacts post, synced by the
    // session (chat status@broadcast, message kind = status)
    var request by remember {mutableIntStateOf(0)}
    var failed by remember {mutableStateOf(false)}
    val hostContext=androidx.compose.ui.platform.LocalContext.current
    val reader=remember(hostContext){HistoryReader(hostContext)}
    LaunchedEffect(request) {
        loading=statuses.isEmpty()
        val guard=kotlinx.coroutines.sync.Mutex()
        suspend fun reload()=guard.withLock {
            runCatching {
                val cached=runCatching { reader.statusFeed(System.currentTimeMillis()) }.getOrElse{
                    if(it is kotlinx.coroutines.CancellationException)throw it
                    emptyList()
                }
                statuses=if(cached.isNotEmpty())cached.distinctBy{it.storyKey()} else{
                    val pages=mutableListOf<Message>()
                    do {
                        val res=CoreBus.request("status.list",JSONObject().put("offset",pages.size))
                        val page=requireNotNull(res.optJSONObject("result"))
                        val batch=Json.messages(requireNotNull(page.optJSONArray("statuses")))
                        pages+=batch
                    }while(page.optBoolean("more") && batch.isNotEmpty())
                    pages.distinctBy{it.storyKey()}
                }
                failed=false
            }.onFailure {
                currentCoroutineContext().ensureActive()
                failed=true
            }
            loading = false
        }
        reload()
        // The socket can reconnect without replaying events to a mounted tab.
        launch {
            while(true) { kotlinx.coroutines.delay(30000L); reload() }
        }
        CoreBus.events.collect { ev ->
            when (ev.optString("event")) {
                "socket.opened","history.progress"->reload()
                "message.new","message.update" -> {
                    val data=ev.optJSONObject("data") ?:return@collect
                    val id=data.optString("id")
                    val statusTarget=statuses.any{it.id==id}
                    if(statusTarget && data.has("reactions") && !data.has("deleted")){
                        statuses=statuses.map{if(it.id==id)it.copy(reactions=data.optString("reactions")) else it}
                    }else if(statusTarget || data.optString("chatId")=="status@broadcast" || data.optString("kind")=="status")reload()
                }
            }
        }
    }

    LaunchedEffect(statuses){
        val folder=hostContext.cacheDir.resolve(app.orubus.exwa.Accounts.scoped("playback"))
        while(true){
            withContext(Dispatchers.IO){runCatching{StickerMedia.pruneStories(folder,statuses,System.currentTimeMillis())}}
            kotlinx.coroutines.delay(60000L)
        }
    }
    var activityPost by selection
    var viewing by rememberSaveable {mutableStateOf<String?>(null)}
    val strip=rememberLazyListState()
    val updatesList=rememberLazyListState()
    val historyList=rememberLazyListState()
    var anchor by rememberSaveable{mutableStateOf<String?>(null)}
    var anchorOffset by rememberSaveable{mutableIntStateOf(0)}
    var anchorIndex by rememberSaveable{mutableIntStateOf(0)}
    var restoreStrip by rememberSaveable{mutableStateOf(false)}
    val progressStore=remember(hostContext){StoryProgress(hostContext)}
    var playlist by rememberSaveable(stateSaver=androidx.compose.runtime.saveable.listSaver<StoryOrder,String>(
        save={order->listOf(order.retained.toString())+if(order.keys.size<=300)order.keys else emptyList()},
        restore={keys->StoryOrder(keys.drop(1),keys.first().toBoolean())}
    )){mutableStateOf(StoryOrder(emptyList(),false))}
    var query by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    val options=prefs?.options?.collectAsStateWithLifecycle(initialValue=null)?.value ?: return
    var now by remember {mutableLongStateOf(System.currentTimeMillis())}
    // Refresh at story boundaries, with an occasional clock correction.
    LaunchedEffect(statuses){
        while(true){
            now=System.currentTimeMillis()
            val next=statuses.minOfOrNull {
                val age=now-it.ts
                when {age<0 -> -age;age<86400000L -> 86400000L-age;else -> 60000L}
            } ?: 60000L
            kotlinx.coroutines.delay(next.coerceIn(1L,60000L))
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME){
        now=System.currentTimeMillis()
        request++
    }
    val active=statuses.filter { excluded!=null && it.visibleStory(now,options,excluded) }
    val addressBook=remember(contacts){contacts.associateBy { HistoryReader.base(it.id) }}
    val ids=remember(active){active.filterNot{it.fromMe}.mapTo(hashSetOf()){it.ownerKey()}}
    val book by produceState<Map<String,String>>(emptyMap(),ids,addressBook,request){
        value=runCatching{reader.people(ids,prefs)}.getOrDefault(emptyMap())
    }
    val named=remember(active,addressBook,book){active.map {m->
        val person=addressBook[m.ownerKey()]
        val name=book[m.ownerKey()] ?: listOf(person?.name.orEmpty(),m.senderName,person?.profile.orEmpty())
            .firstOrNull{HistoryReader.usefulName(it)} ?: person?.name ?: m.senderName
        m.copy(senderName=name)
    }}
    val retained=remember(named){named.filter{it.deleted}.sortedByDescending{it.ts}}
    val live=remember(named){named.filterNot{it.deleted}}
    val scope=rememberCoroutineScope()
    val ctx=androidx.compose.ui.platform.LocalContext.current
    var mutedOnly by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val muted=remember(live,options){live.filter{!it.fromMe && options.on("mutedStatus",it.ownerKey())}}
    val feed=remember(live,mutedOnly,muted){if(mutedOnly)muted else live.filterNot{!it.fromMe && options.on("mutedStatus",it.ownerKey())}}
    var hideFor by remember { mutableStateOf<String?>(null) }
    val hidePost=live.firstOrNull{!it.fromMe && it.ownerKey()==hideFor}
    if(hidePost!=null){
        val owner=hidePost.ownerKey()
        val restore=options.on("mutedStatus",owner)
        AlertDialog(onDismissRequest={hideFor=null},
            title={Text((if(restore)"Show updates from " else "Hide updates from ")+hidePost.displayName()+"?")},
            text={Text(if(restore)"Their status will appear in Updates again."
                else "Their statuses will move to Muted updates. You can show them again there.")},
            dismissButton={TextButton(onClick={hideFor=null}){Text("Cancel")}},
            confirmButton={TextButton(onClick={
                hideFor=null
                scope.launch {
                    try{
                        prefs.saveOption("mutedStatus",if(restore)"" else "true",owner)
                        if(restore && muted.all{it.ownerKey()==owner})mutedOnly=false
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){ctx.notice("Couldn’t change status visibility.")}
                }
            }){Text(if(restore)"Show" else "Hide")}})
    }
    val groups=remember(feed){storyGroups(feed)}
    val timeline=options.on("timeline")
    var listOpen by rememberSaveable{mutableStateOf(false)}
    var menu by remember{mutableStateOf(false)}
    var privacy by remember{mutableStateOf(false)}
    fun composeStatus(mode:String){
        launchComposer(StatusSeed(if(mode=="media" && !options.on("statusMedia",default=true))"text" else mode))
    }
    val seen=remember{mutableStateMapOf<String,Boolean>()}
    var restored by remember{mutableStateOf(false)}
    LaunchedEffect(statuses){
        if(statuses.isEmpty())return@LaunchedEffect
        val local=withContext(Dispatchers.IO){progressStore.restore(statuses,System.currentTimeMillis())}
        local.forEach{seen[it]=true}
        restored=true
    }
    val queue=if(viewing==null) emptyList() else remember(playlist,feed,retained,viewing){
        if(playlist.keys.isEmpty()){
            // The host can recreate the tab after opening a notification. Only
            // restore items still visible to the current account.
            val allowed=(feed+retained).firstOrNull{it.storyKey()==viewing}
            if(allowed==null)emptyList() else if(allowed.deleted)listOf(allowed)
            else groups.firstOrNull{it.first().ownerKey()==allowed.ownerKey()}.orEmpty()
        }else playlist.resolve(if(playlist.retained)retained else feed)
    }
    val current=viewing?.let {id->queue.firstOrNull{it.storyKey()==id}}
    if(current!=null) {
        if(current.fromMe && activityPost!=null)LaunchedEffect(current.id){activityPost=current.id}
        DisposableEffect(Unit){
            fullScreen(true)
            onDispose{fullScreen(false)}
        }
        val stories=remember(queue,current.ownerKey()){queue.filter{it.ownerKey()==current.ownerKey()}}
        val index=queue.indexOf(current)
        val gestures=remember{StoryGestures()}
        var replay by remember{mutableIntStateOf(0)}
        var fresh by remember{mutableStateOf<String?>(null)}
        fun navigate(target:Int){
            if(viewing!=current.storyKey())return
            val key=queue.getOrNull(target.coerceAtLeast(0))?.storyKey()
            if(key==viewing)replay++
            fresh=key
            viewing=key
        }
        val move:(Int)->Unit={delta->navigate(index+delta)}
        key(current.storyKey(),replay){
            StoryPage(gestures,current,stories.indexOf(current),stories.size,options,addressBook[current.ownerKey()],
                reshare={seed->activityPost=null;viewing=null;launchComposer(seed)},
                mute={
                    val owner=current.ownerKey()
                    val next=!options.on("mutedStatus",owner)
                    scope.launch {
                        try {
                            prefs.saveOption("mutedStatus",if(next)"true" else "",owner)
                            viewing=null
                            if(!next && muted.all{it.ownerKey()==owner})mutedOnly=false
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(_:Exception){ctx.notice("Couldn’t change status alerts.")}
                    }
                },prefs=prefs,
                viewed={
                    if(!current.deleted){
                        seen[current.storyKey()]=true
                        progressStore.viewed(current)
                    }
                },
                step=move,
                close={viewing=null},chat={openChat(current.ownerKey())},
                activity={viewing=null;activityPost=current.id},nextPost=queue.getOrNull(index+1),
                fromStart=fresh==current.storyKey())
        }
    }else if(viewing!=null && !loading && !failed && excluded!=null && statuses.isNotEmpty()){
        LaunchedEffect(viewing){viewing=null}
    }

    var checking by remember{mutableStateOf(false)}
    var diagnostic by remember{mutableStateOf<String?>(null)}
    if(checking){
        LaunchedEffect(Unit){
            diagnostic=try{
                val audience=prefs.statusDirectory(ctx).targets
                if(audience.isEmpty())"No eligible contacts in your saved audience."
                else{
                    val reply=CoreBus.request("status.check",JSONObject().put("audience",org.json.JSONArray(audience)))
                    val data=reply.optJSONObject("result")
                    if(!reply.optBoolean("ok") || data==null)statusFailure(reply.optString("error"))
                    else{
                        val total=data.getInt("total")
                        val unavailable=data.getInt("unavailable")
                        "Found devices for "+(total-unavailable)+" of "+total+" contacts. "+
                        (if(unavailable==0)"" else "Unavailable contacts will be skipped. ")+
                        "Nothing was posted."
                    }
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){"Couldn’t check your connection. Nothing was posted."}
            checking=false
        }
    }
    if(checking || diagnostic!=null)AlertDialog(onDismissRequest={checking=false;diagnostic=null},
        title={Text("Status connection")},text={
            if(checking)Column{Text("Checking linked devices…");LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=12.dp))}
            else Text(diagnostic.orEmpty())
        },confirmButton={TextButton(onClick={checking=false;diagnostic=null}){Text(if(checking)"Cancel" else "Done")}})
    val p=LocalPal.current
    val green=if(p.dark)Color(0xff21d887) else Color(0xff008748)
    val visible=groups.filter{it.last().displayName().contains(query.trim(),true)}
    val mine=visible.firstOrNull{it.first().fromMe}
    val (fresh,watched)=statusGroups(visible,seen)
    val others=fresh+watched
    val stripKeys=buildList{
        if(query.isBlank() || mine!=null)add("self")
        addAll(fresh.map{it.first().ownerKey()})
        if(watched.isNotEmpty())add("viewed-header")
        addAll(watched.map{it.first().ownerKey()})
    }
    LaunchedEffect(viewing,restoreStrip,restored,loading,stripKeys){
        if(viewing==null && restoreStrip && restored && !loading && stripKeys.isNotEmpty()){
            val savedIndex=stripKeys.indexOf(anchor)
            val index=if(savedIndex in 0..anchorIndex)savedIndex else anchorIndex.coerceIn(0,stripKeys.lastIndex)
            strip.scrollToItem(index,anchorOffset)
            restoreStrip=false
        }
    }
    val matches=retained.filter{it.displayName().contains(query.trim(),true) && mutedOnly==options.on("mutedStatus",it.ownerKey())}
    var chosen by remember{mutableStateOf(emptySet<String>())}
    val selectedRows=matches.filter{it.storyKey() in chosen}
    val batchActions=retainedActions(matches,{chosen=emptySet()}){removed->
        statuses=statuses.filterNot{it.storyKey() in removed}
        request++
    }
    fun pickRetained(m:Message) {
        val key=m.storyKey()
        if(key in chosen)chosen-=key
        else if(chosen.size<50)chosen+=key else ctx.notice("Select up to 50 posts at a time.")
    }
    LaunchedEffect(matches,chosen){
        if(chosen.size!=selectedRows.size)chosen=selectedRows.mapTo(mutableSetOf()){it.storyKey()}
    }
    val channels=contacts.filter{it.id.endsWith("@newsletter") && it.id !in excluded.orEmpty() && it.name.contains(query.trim(),true)}
    fun open(batch:List<Message>){
        if(!listOpen && !mutedOnly){
            anchorIndex=strip.firstVisibleItemIndex
            anchorOffset=strip.firstVisibleItemScrollOffset
            anchor=stripKeys.getOrNull(anchorIndex)
            restoreStrip=true
        }
        val start=storyStart(batch,seen,progressStore::position)
        val order=storyOrder(start,visible,seen)
        playlist=if(start.storyKey() in order.keys)order else StoryOrder(listOf(start.storyKey())+order.keys,order.retained)
        viewing=start.storyKey()
    }
    val own=live.filter{it.fromMe}.sortedBy{it.ts}
    val activityId=activityPost
    if(activityId!=null && own.isEmpty() && !loading && !failed && excluded!=null)LaunchedEffect(activityId){activityPost=null}
    if(activityId!=null && current==null && own.isNotEmpty() && excluded!=null){
        DisposableEffect(Unit){
            fullScreen(true)
            onDispose{fullScreen(false)}
        }
        androidx.activity.compose.BackHandler{activityPost=null}
        StatusActivityPage(own,activityId,reader,options,excluded,prefs,contacts,ownPhoto,request,
            close={activityPost=null},add={activityPost=null;composeStatus("media")},
            privacy={privacy=true},chat={activityPost=null;openChat(it)},play={post->
                activityPost=post.id;playlist=StoryOrder(own.map{it.storyKey()},false);viewing=post.storyKey()
            })
        if(privacy)StatusPrivacySheet(prefs){privacy=false}
        return
    }
    if(privacy)StatusPrivacySheet(prefs){privacy=false}
    fun back(){mutedOnly=false;listOpen=false}
    val expanded=listOpen || mutedOnly
    androidx.activity.compose.BackHandler(enabled=expanded && current==null && !privacy){back()}
    androidx.activity.compose.BackHandler(enabled=chosen.isNotEmpty()){chosen=emptySet()}
    Column(Modifier.fillMaxSize()) {
    if(chosen.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().displayCutoutPadding().horizontalScroll(rememberScrollState()).padding(horizontal=8.dp),
            verticalAlignment=Alignment.CenterVertically){
            IconButton({chosen=emptySet()}){Icon(Icons.Default.Close,"Cancel selection")}
            Text(chosen.size.toString()+" selected")
            for(a in listOf("Save","Forward","Delete"))TextButton({batchActions(a,selectedRows)}){Text(a)}
        }
    }
    val lens=chatNotchGap()
    val available=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    val titleWidth=(if(lens>0.dp)(available-lens)/2 else available-56.dp) - (if(expanded)60.dp else 20.dp)
    if(chosen.isEmpty()){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp).heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){
            if(expanded)IconButton(onClick={back()}){Icon(Icons.Default.ChevronLeft,"Back",Modifier.size(30.dp))}
            Text(when{mutedOnly->"Muted updates";expanded->"Status";else->"Updates"},
                Modifier.padding(start=if(expanded)0.dp else 8.dp).widthIn(max=titleWidth.coerceAtLeast(1.dp)),
                fontSize=if(expanded)20.sp else 26.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                fontWeight=FontWeight.Bold,letterSpacing=(-.5).sp)
            Spacer(Modifier.weight(1f))
            Box{
                IconButton(onClick={menu=true},modifier=Modifier.headerIcon()){
                    Icon(Icons.Default.MoreHoriz,"Updates menu",Modifier.size(24.dp))
                }
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    if(own.isNotEmpty())DropdownMenuItem(leadingIcon={Icon(Icons.Filled.Visibility,null)},text={Text("Views and replies")},onClick={menu=false;activityPost=own.first().id})
                    DropdownMenuItem(text={Text("See all updates")},onClick={menu=false;listOpen=true})
                    DropdownMenuItem(text={Text("Status privacy")},onClick={menu=false;privacy=true})
                    DropdownMenuItem(text={Text("Check status connection")},onClick={menu=false;checking=true})
                    DropdownMenuItem(text={Text("New voice status")},onClick={menu=false;composeStatus("voice")})
                    if(muted.isNotEmpty() || mutedOnly)DropdownMenuItem(text={Text(if(mutedOnly)"Recent updates" else "Muted updates")},
                        onClick={menu=false;mutedOnly=!mutedOnly;listOpen=true})
                    DropdownMenuItem(text={Text("Settings")},onClick={menu=false;onSettings()})
                }
            }
        }
    }
    key(expanded,mutedOnly){
        LazyColumn(Modifier.fillMaxWidth().weight(1f).then(if(current==null)Modifier else Modifier.clearAndSetSemantics{}),state=if(expanded)historyList else updatesList,contentPadding=PaddingValues(bottom=24.dp+app.orubus.exwa.glass.liquidDockInset())){
            item{
                if(!LocalIos.current || query.isNotEmpty() || expanded)Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).popupPanel(p.pill,16.dp)
                    .padding(horizontal=10.dp).heightIn(min=37.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Filled.Search,null,Modifier.size(19.dp),tint=p.textDim)
                    Spacer(Modifier.width(6.dp))
                    androidx.compose.foundation.text.BasicTextField(query,{query=it},singleLine=true,
                        textStyle=androidx.compose.ui.text.TextStyle(color=p.text,fontSize=17.sp),
                        cursorBrush=androidx.compose.ui.graphics.SolidColor(green),modifier=Modifier.weight(1f),
                        decorationBox={inner->if(query.isEmpty())Text("Search",fontSize=17.sp,color=p.textDim);inner()})
                    if(query.isNotBlank())IconButton(onClick={query=""}){Icon(Icons.Filled.Close,"Clear search")}
                }
                if(failed)TextButton(onClick={request++},enabled=!loading){Text(if(loading)"Trying again…" else "Couldn’t refresh updates · Retry")}
                if(loading && expanded)LoadingRows("Contacts",6)
            }
            if(!expanded){
                item{
                    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=6.dp,top=15.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("Status",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=21.sp)
                        if(options.on("statusMedia",default=true))
                            IconButton(onClick={composeStatus("media")}){Icon(Icons.Default.PhotoCamera,"Photo or video status",Modifier.size(32.dp).background(p.pill,CircleShape).padding(6.dp))}
                        IconButton(onClick={composeStatus("text")}){Icon(Icons.Default.Edit,"Write status",Modifier.size(32.dp).background(p.pill,CircleShape).padding(7.dp))}
                    }
                    PendingStatuses(prefs){request++}
                    if(loading)LoadingRows("Status") else LazyRow(state=strip,contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        if(query.isBlank() || mine!=null)item("self"){
                            StatusTile(mine?.first(),null,ownPhoto,true,false,request,{if(mine==null)composeStatus("media") else open(mine)}){composeStatus("media")}
                        }
                        items(fresh,key={it.last().ownerKey()}){batch->
                            val m=batch.last()
                            StatusTile(m,addressBook[m.ownerKey()],"",false,true,request,{open(batch)},hide={hideFor=m.ownerKey()}){}
                        }
                        if(watched.isNotEmpty())item("viewed-header"){
                            Column(Modifier.width(74.dp).height(if(LocalIos.current)182.dp else 160.dp),horizontalAlignment=Alignment.CenterHorizontally,
                                verticalArrangement=Arrangement.Center){
                                Icon(Icons.Filled.Visibility,null,tint=p.textDim,modifier=Modifier.size(20.dp))
                                Text("Viewed",fontSize=13.sp,color=p.textDim,modifier=Modifier.padding(top=6.dp))
                            }
                        }
                        items(watched,key={it.last().ownerKey()}){batch->
                            val m=batch.last()
                            StatusTile(m,addressBook[m.ownerKey()],"",false,false,request,{open(batch)},hide={hideFor=m.ownerKey()}){}
                        }
                    }
                    if(query.isNotBlank() && visible.isEmpty())Text("No matching updates",Modifier.padding(16.dp),color=p.textDim)
                    Spacer(Modifier.height(32.dp))
                    HorizontalDivider(color=p.textDim.copy(.16f),thickness=.5.dp)
                    Text("Channels",Modifier.padding(start=16.dp,top=18.dp,bottom=8.dp),fontSize=21.sp,fontWeight=FontWeight.Bold)
                    if(channels.isEmpty())Text(if(query.isBlank())"No synced channels yet." else "No matching channels",
                        Modifier.padding(horizontal=16.dp,vertical=6.dp),fontSize=15.sp,color=p.textDim)
                }
                items(channels,key={it.id}){c->
                    Row(Modifier.fillMaxWidth().clickable{openChat(c.id)}.padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                        app.orubus.exwa.ui.components.ChatAvatar(c,52.dp)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                            Text(c.name,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(c.lastMessage,maxLines=2,color=p.textDim,overflow=TextOverflow.Ellipsis)
                        }
                        Text(TimeFmt.short(c.ts),fontSize=13.sp,color=if(c.unread>0)green else p.textDim)
                    }
                }
            }
            if(expanded || timeline){
                if(expanded && !mutedOnly && query.isBlank())item{
                    Row(Modifier.fillMaxWidth().clickable{composeStatus("media")}.padding(16.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Default.Add,null,Modifier.size(46.dp).background(p.pill,CircleShape).padding(8.dp),tint=green)
                        Text("Add status",Modifier.padding(start=12.dp),fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
                val batches=if(timeline)visible.flatten().sortedByDescending{it.ts}.map{listOf(it)} else listOfNotNull(mine)+others
                val sections=if(timeline)listOf("Timeline" to batches) else listOf(
                    "Recent updates" to batches.filter{it.any{m->seen[m.storyKey()]!=true}},
                    "Viewed updates" to batches.filter{it.all{m->seen[m.storyKey()]==true}})
                for((title,rows) in sections+listOf("Retained on this device" to matches.map{listOf(it)})){
                    if(rows.isNotEmpty())item{Text(title,Modifier.padding(start=16.dp,top=20.dp,bottom=8.dp),fontWeight=FontWeight.SemiBold,color=p.textDim)}
                    items(rows,key={it.last().storyKey()}){batch->
                        val m=batch.last()
                        var point by remember {mutableStateOf<DpOffset?>(null)}
                        val selected=m.storyKey() in chosen
                        fun tap(){if(m.deleted && chosen.isNotEmpty())pickRetained(m) else open(batch)}
                        val press=if(!m.deleted) {
                            if(m.fromMe || m.sender.isBlank())Modifier.clickable{tap()}
                            else Modifier.combinedClickable(onClick={tap()},onLongClickLabel=if(mutedOnly)"Show updates" else "Hide updates",
                                onLongClick={hideFor=m.ownerKey()})
                        }else Modifier
                            .semantics {
                                onClick {tap();true}
                                onLongClick {point=DpOffset(12.dp,0.dp);true}
                            }
                            .pointerInput(m,chosen){detectTapGestures(onTap={tap()},onLongPress={
                                point=DpOffset(it.x.toDp(),(it.y-size.height).toDp())
                            })}
                        Box {
                        Row(Modifier.fillMaxWidth().background(if(selected)green.copy(.13f) else Color.Transparent)
                            .then(press).padding(horizontal=16.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                            if(selected)Icon(Icons.Default.CheckCircle,"Selected",tint=green)
                            Box(Modifier.border(2.dp,if(batch.all{seen[it.storyKey()]==true})p.textDim else green,CircleShape).padding(4.dp)){
                                val contact=addressBook[m.ownerKey()]
                                if(contact==null)Avatar(m.displayName(),43.dp,imageUrl=if(m.fromMe)ownPhoto else null)
                                else app.orubus.exwa.ui.components.ChatAvatar(contact,43.dp)
                            }
                            Column(Modifier.padding(start=12.dp).weight(1f)){
                                Text(m.displayName(),fontSize=17.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text(if(m.deleted)"Retained on this device" else TimeFmt.short(m.ts),fontSize=14.sp,color=p.textDim)
                            }
                            if(batch.size>1)Text(batch.size.toString(),color=p.textDim)
                        }
                        point?.let{offset->
                            DropdownMenu(true,{point=null},offset=offset){
                                for(action in listOf("Save","Forward","Select multiple","Delete")){
                                    DropdownMenuItem(text={Text(action,color=if(action=="Delete")MaterialTheme.colorScheme.error else p.text)},
                                        onClick={point=null;if(action=="Select multiple")pickRetained(m) else batchActions(action,listOf(m))})
                                }
                            }
                        }
                        }
                    }
                }
                if(batches.isEmpty() && matches.isEmpty() && !loading)item{Text("No recent updates",Modifier.padding(16.dp),color=p.textDim)}
                if(expanded && !mutedOnly && muted.isNotEmpty())item{
                    TextButton(onClick={mutedOnly=true}){Text("Muted updates · "+muted.distinctBy{it.ownerKey()}.size)}
                }
            }
        }
    }
}

}

// Older posts often have a media pointer but no byte count or embedded JPEG.
// Bound the actual stream even when the declared size is missing or incorrect.
internal fun storyPreviewBudget(m:Message,meta:JSONObject,unmetered:Boolean):Long {
    if(m.viewOnce || m.deleted || m.kind!="status" || m.chatId!="status@broadcast")return 0
    val type=meta.optString("mimetype").substringBefore('/')
    val path=meta.optString("directPath")
    if(type !in setOf("image","video") || !path.startsWith("/") || path.startsWith("//") ||
        meta.optString("mediaKey").isBlank())return 0
    val length=meta.optLong("fileLength")
    val budget=when{
        unmetered -> 16L*1024*1024
        length==0L -> 1024L*1024
        else -> AUTO_PREVIEW_BYTES
    }
    return if(length in 0L..budget)budget else 0L
}

@Composable
internal fun storyCover(m:Message?,refresh:Int):Any?{
    val context=androidx.compose.ui.platform.LocalContext.current
    val meta=remember(m?.meta){runCatching{JSONObject(m?.meta.orEmpty())}.getOrNull()}
    val kind=meta?.optString("mimetype").orEmpty().substringBefore('/')
    val preview by produceState<Any?>(null,m?.storyKey(),m?.meta,refresh){
        if(m==null || meta==null || m.viewOnce || m.deleted || kind !in setOf("video","image")){
            value=null;return@produceState
        }
        val item=m.copy(kind=kind)
        value=withContext(Dispatchers.IO){
            (StoryArtwork.get(m) ?: StoryArtwork.read(context,m))?.let{return@withContext it}
            val thumb=chatThumbnail(item,meta)
            if(thumb!=null){
                // Reject an invalid embedded JPEG before handing it to the image loader.
                val opts=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                android.graphics.BitmapFactory.decodeByteArray(thumb,0,thumb.size,opts)
                if(opts.outWidth in 1..2048 && opts.outHeight in 1..2048)return@withContext thumb
            }
            val local=StickerMedia.cached(context,item,meta)
            if(local!=null)StoryArtwork.save(m,local,kind)?.let{return@withContext it}
            val network=context.getSystemService(android.net.ConnectivityManager::class.java)
            if(network==null || network.restrictBackgroundStatus==android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
                return@withContext null
            val budget=storyPreviewBudget(m,meta,!network.isActiveNetworkMetered)
            if(budget<=0)return@withContext null
            // Avoid starting downloads for cards scrolled past, and let the engine publish local artwork.
            kotlinx.coroutines.delay(250)
            StoryArtwork.read(context,m)?.let{return@withContext it}
            try{
                val file=StickerMedia.mediaFile(context,item,previewOnly=true,previewBudget=budget)
                StoryArtwork.save(m,file,kind)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){null}
        }
    }
    return preview
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StatusTile(m:Message?,contact:Chat?,photo:String,self:Boolean,unseen:Boolean,refresh:Int,open:()->Unit,hide:(()->Unit)?=null,add:()->Unit){
    val p=LocalPal.current
    val kind=remember(m?.meta){runCatching{JSONObject(m?.meta.orEmpty()).optString("mimetype").substringBefore('/')}.getOrNull()}
    val preview=storyCover(m,refresh)
    val ios=LocalIos.current
    val green=if(ios)Color(0xff1eb55a) else Color(0xff11c976)
    val addTile=self && m==null
    val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f,2f)
    val width=(100+28*(scale-1f)).dp
    val height=((if(ios)182 else 160)+40*(scale-1f)).dp
    val nameSpace=(16+30*scale).dp
    Box(Modifier.size(width,height).clip(RoundedCornerShape(if(ios)13.dp else 17.dp)).background(if(m==null)p.pill else storyColor(m))
        .combinedClickable(onClick=open,onLongClickLabel="Hide updates",onLongClick=hide?.takeIf{!m?.sender.isNullOrBlank()})){
        if(m!=null){
            if(preview!=null)coil.compose.AsyncImage(preview,null,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
            else if(kind in listOf("image","video","audio")){
                Icon(when(kind){"image"->Icons.Default.Photo;"video"->Icons.Default.PlayArrow;else->Icons.Default.Mic},
                    kind,Modifier.size(32.dp).align(Alignment.Center),tint=Color.White)
            }else Box(Modifier.fillMaxSize().padding(start=6.dp,end=6.dp,top=if(ios)56.dp else 50.dp,bottom=nameSpace),
                contentAlignment=Alignment.Center){
                val lines=((height.value-nameSpace.value-(if(ios)56 else 50))/(14f*scale)).toInt().coerceIn(1,5)
                Text(m.body,color=Color.White,fontSize=if(m.body.length<28)12.sp else 10.sp,
                    lineHeight=14.sp,fontWeight=FontWeight.Medium,maxLines=lines,
                    overflow=TextOverflow.Ellipsis,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            }
            Box(Modifier.fillMaxWidth().height(nameSpace+14.dp).align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(0f to Color.Transparent,.26f to Color.Black.copy(.59f),1f to Color.Black.copy(.74f))))
        }
        Box(Modifier.align(if(ios && addTile)Alignment.TopCenter else Alignment.TopStart)
            .padding(top=if(ios && addTile)24.dp else 6.dp,start=if(ios)0.dp else 7.dp).size(if(ios)50.dp else 44.dp)){
            Box(Modifier.border(2.dp,when{unseen->green;m==null->Color.Transparent;else->Color.White.copy(.76f)},CircleShape).padding(4.dp)){
                if(contact!=null)app.orubus.exwa.ui.components.ChatAvatar(contact,if(ios)38.dp else 31.dp)
                else if(self && photo.isEmpty())Icon(Icons.Default.Person,null,Modifier.size(if(ios)41.dp else 32.dp).background(p.textDim.copy(.25f),CircleShape).padding(4.dp),tint=p.text)
                else Avatar(m?.displayName()?:"Me",if(ios)40.dp else 31.dp,imageUrl=photo)
            }
            if(self)Icon(Icons.Default.Add,"Add status",Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape)
                .background(Color(0xff008c52)).clickable{add()}.padding(2.dp),tint=Color.White)
        }
        Text(m?.displayName()?:"Add status",Modifier.align(if(ios && addTile)Alignment.BottomCenter else Alignment.BottomStart)
            .padding(horizontal=if(ios)5.dp else 8.dp,vertical=9.dp),
            color=if(m==null)p.text else Color.White,fontSize=if(ios)12.sp else 13.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

internal fun Message.ownerKey()=if(fromMe)"self" else sender.takeIf{it.isNotBlank()}?.let(HistoryReader::base)?:"unknown-$id"
internal fun Message.storyKey()=ownerKey()+":"+id
internal fun Message.displayName()=if(fromMe)"My status" else if(sender.isBlank())"Unknown contact" else HistoryReader.title(ownerKey(),senderName)
internal fun storyGroups(rows:List<Message>)=rows.distinctBy{it.storyKey()}.groupBy{it.ownerKey()}.values
    .map{it.sortedBy{m->m.ts}}.sortedByDescending {it.last().ts}
// Capture only the order selected in Updates. Refresh the actual items from
// the permitted feed so a revoked, expired or hidden post cannot play later.
internal data class StoryOrder(val keys:List<String>,val retained:Boolean) {
    fun resolve(feed:List<Message>):List<Message>{
        val available=feed.filter{it.deleted==retained}.associateBy{it.storyKey()}
        return keys.mapNotNull(available::get)
    }
}

internal fun storyOrder(start:Message, visible:List<List<Message>>, seen:Map<String,Boolean>):StoryOrder {
    if(start.deleted)return StoryOrder(listOf(start.storyKey()),true)
    fun viewed(batch:List<Message>)=batch.all{seen[it.storyKey()]==true}
    val selected=visible.firstOrNull{it.first().ownerKey()==start.ownerKey()}
        ?:return StoryOrder(emptyList(),false)
    val replay=viewed(selected)
    val keys=visible.asSequence()
        .filter{it.first().fromMe==start.fromMe && viewed(it)==replay}
        .flatMap{batch->
            if(replay || batch===selected)batch.asSequence()
            else batch.asSequence().filterNot{seen[it.storyKey()]==true}
        }.map{it.storyKey()}.toList()
    return StoryOrder(keys,false)
}

internal fun storyColor(m:Message)=listOf(Color(0xFF214E52),Color(0xFF55407A),Color(0xFF883E4B),
    Color(0xFF305178),Color(0xFF165744))[Math.floorMod(m.ownerKey().hashCode(),5)]


internal fun Message.visibleStory(now:Long, options:ExwaPrefs.Options, excluded:Set<String>)=
    (!deleted || body.isNotBlank()) && !viewOnce && ownerKey() !in excluded &&
        !options.concealed(sender) && !options.concealed(ownerKey()) && now-ts in 0L until 86400000L

// Small account-specific thumbnails. Never cache a raw status in the photo library.
internal object StoryArtwork{
    private val posters=android.util.LruCache<String,android.graphics.Bitmap>(32)
    private fun key(m:Message)=app.orubus.exwa.Accounts.scoped(m.storyKey()+":"+m.ts)
    private fun valid(m:Message)=!m.deleted && !m.viewOnce && m.kind=="status" &&
        System.currentTimeMillis()-m.ts in 0L until 86400000L
    private fun artwork(ctx:android.content.Context,m:Message):java.io.File{
        val folder=ctx.cacheDir.resolve(app.orubus.exwa.Accounts.scoped("status_art")).apply{mkdirs()}
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(key(m).toByteArray())
        return folder.resolve(android.util.Base64.encodeToString(digest,android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }
    fun publish(ctx:android.content.Context,m:Message,b:android.graphics.Bitmap){
        if(!valid(m))return
        val file=artwork(ctx,m)
        file.parentFile?.listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>=86400000L}?.forEach{it.delete()}
        file.outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it)}
    }
    fun read(ctx:android.content.Context,m:Message):android.graphics.Bitmap?{
        if(!m.fromMe || !valid(m))return null
        val file=artwork(ctx,m)
        return if(file.isFile)android.graphics.BitmapFactory.decodeFile(file.path) else null
    }
    fun get(m:Message)=if(valid(m))posters.get(key(m)) else null
    fun save(m:Message,file:java.io.File,kind:String):android.graphics.Bitmap? {
        if(!valid(m) || kind !in listOf("image","video"))return null
        get(m)?.let{return it}
        return runCatching {
            val original=if(kind=="video")videoStill(file) else {
                val opts=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
                android.graphics.BitmapFactory.decodeFile(file.path,opts)
                while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>600)opts.inSampleSize*=2
                opts.inJustDecodeBounds=false
                android.graphics.BitmapFactory.decodeFile(file.path,opts)
            } ?:return null
            val scale=minOf(1f,360f/maxOf(original.width,original.height))
            val small=android.graphics.Bitmap.createScaledBitmap(original,maxOf(1,(original.width*scale).toInt()),
                maxOf(1,(original.height*scale).toInt()),true)
            if(small!==original)original.recycle()
            posters.put(key(m),small)
            small
        }.getOrNull()
    }
}
