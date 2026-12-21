package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.headerIcon

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.ui.focus.focusRequester
import app.orubus.exwa.ui.theme.CollectionStyle
import app.orubus.exwa.ui.theme.LocalCollection
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.foundation.layout.defaultMinSize
import app.orubus.exwa.data.HistoryReader
import androidx.compose.material.icons.filled.Lock
import app.orubus.exwa.exwaActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.foundation.border
import androidx.compose.ui.layout.onPlaced
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MarkChatUnread
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.ChatLocal
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.GlassActions
import app.orubus.exwa.ui.components.Avatar
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject

// iOS WhatsApp replica surfaces — resolved per theme via LocalPal
// (the dark replica ink on dark, the paper replica on light)
import app.orubus.exwa.ui.theme.LocalPal

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatsScreen(options:ExwaPrefs.Options,chats: List<Chat>, loading: Boolean, unavailable: Boolean,
                listState: androidx.compose.foundation.lazy.LazyListState,
                filter: Int, setFilter: (Int) -> Unit, query: String, setQuery: (String) -> Unit,
                reload: () -> Unit, openChat: (String) -> Unit, onSettings: () -> Unit, drag:MascotDrag,openResult:(String,String)->Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ExwaPrefs(ctx) }
    val ios=LocalIos.current
    val own by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val queue by androidx.compose.runtime.produceState<Map<String,String>>(emptyMap(),own){
        if(own.isNotEmpty())kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            app.orubus.exwa.data.Outbox(ctx).use{db->
                while(true){
                    value=runCatching{db.indicators(own.filter{it.isDigit()})}.getOrDefault(emptyMap())
                    kotlinx.coroutines.delay(if(value.isEmpty())4500L else 1200L)
                }
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val p = LocalPal.current

    var locals by remember { mutableStateOf(mapOf<String, ChatLocal.Flags>()) }
    val permission = android.Manifest.permission.READ_CONTACTS
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val askContacts = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        granted = it
        if (it) reload()
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        granted = ctx.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    var muteTarget by remember{mutableStateOf<Chat?>(null)}
    val muteNow=muteClock()
    muteTarget?.let{target->MuteDuration(prefs,target.id,target.muted || locals[target.id]?.muted==true){muteTarget=null}}
    var menuFor by remember { mutableStateOf<Chat?>(null) }

    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Chat?>(null) }
    var deep by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var swiped by remember { mutableStateOf("") }
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(adding,deep,menu,filter,query,listState){
        swiped=""
        snapshotFlow { listState.isScrollInProgress }.collect { if (it) swiped="" }
    }
    fun reloadLocal() {
        scope.launch { locals = ChatLocal(prefs).all() }
    }

    LaunchedEffect(Unit) { reloadLocal() }
    fun select(value: Int) {
        setFilter(value)
        scope.launch { listState.scrollToItem(0) }
    }
    androidx.activity.compose.BackHandler(enabled = query.isNotBlank() || filter != 0) {
        if (query.isNotBlank()) {setQuery("");focus.clearFocus()} else select(0)
    }
    val drafts by prefs.draftPreviews.collectAsStateWithLifecycle(initialValue=emptyMap())
    var listManager by remember {mutableStateOf(false)}
    val personal=remember(options){runCatching{decodeLists(options.get("personalLists"))}.getOrNull()}
    var personalId by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    val custom=personal?.find{it.id==personalId}
    if(listManager && personal!=null)ListManager(personal,chats.filterNot{options.concealed(it.id)},prefs,
        {listManager=false},{personalId=it;select(8);listManager=false})
    LaunchedEffect(filter,personalId,personal,listManager){
        if(!listManager && filter==8 && custom==null)select(0)
    }
    val active = remember(chats) { chats.filter { it.hasContent } }
    val archivedCount = remember(active) { active.count { it.archived } }
    val emptyCount = chats.size - active.size
    val unreadCount = active.count { it.unread > 0 || locals[it.id]?.unreadMark == true }
    val alertContext = androidx.compose.ui.platform.LocalContext.current
    fun canNotify() = androidx.core.app.NotificationManagerCompat.from(alertContext).areNotificationsEnabled()
    var notifications by remember { mutableStateOf(canNotify()) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        notifications = canNotify()
    }
    val askAlerts = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { allowed -> notifications = allowed }
    val favCount = remember(active) { active.count { it.favorite } }
    val groupCount = remember(active) { active.count { it.isGroup } }
    val folders=remember(chats,options) { chats.filter { it.isGroup }.map { options.get("folder",it.id) }.filter { it.isNotBlank() }.distinct() }
    var folder by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    val shown = remember(chats, locals, filter, query,folder,options,custom) {
        val term = query.trim()
        val digits = term.filter(Char::isDigit)
        chats.filter { chat ->
            val match = term.isBlank() || chat.name.contains(term, true) || chat.profile.contains(term, true) ||
                (digits.isNotEmpty() && chat.phone?.contains(digits) == true) ||
                (chat.hasContent && chat.lastMessage.contains(term, true))
            match && when (filter) {
                8 -> chat.id in custom?.members.orEmpty() && !options.concealed(chat.id)
                7 -> chat.hasContent && chat.lastMessage.trimEnd().endsWith("?")
                1 -> chat.hasContent && (chat.unread > 0 || locals[chat.id]?.unreadMark == true)
                2 -> chat.favorite && chat.hasContent
                3 -> chat.isGroup && chat.hasContent && (folder !in folders || options.get("folder",chat.id)==folder)
                4 -> chat.archived && chat.hasContent
                5 -> !chat.hasContent
                6 -> chat.hasContent
                else -> term.isNotBlank() || (chat.hasContent && !chat.archived)
            }
        }
    }
    fun change(target:Chat,field:String,value:Boolean) {
        scope.launch {
            val ok=runCatching {
                CoreBus.request("chats.flags",JSONObject().put("chatId",target.id).put(field,value)).optBoolean("ok")
            }.getOrDefault(false)
            if(ok && field=="archived"){
                if(value)app.orubus.exwa.notify.MessageAlerts.cancel(ctx,target.id)
                // Retire stale legacy flags once SQL has the authoritative state.
                if(locals[target.id]?.archived==true){
                    app.orubus.exwa.data.ChatLocal(prefs).update(target.id){it.copy(archived=false)}
                    reloadLocal()
                }
            }
            if(!ok) ctx.notice("Couldn’t change this chat. Try again.")
            reload()
        }
    }
    confirm?.let { target->
        AlertDialog(onDismissRequest={confirm=null},title={Text("Clear this chat?")},
            text={Text("Remove messages in "+target.name+" from this device. This cannot be undone.")},
            confirmButton={TextButton(onClick={
                confirm=null
                scope.launch {
                    val ok=runCatching{ CoreBus.request("chats.clear",JSONObject().put("chatId",target.id)).optBoolean("ok") }.getOrDefault(false)
                    if(ok) ChatLocal(prefs).remove(target.id) else ctx.notice("Couldn’t clear this chat.")
                    reloadLocal()
                    reload()
                }
            }){Text("Clear chat",color=MaterialTheme.colorScheme.error)}},
            dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}})
    }
    if(adding) NewConversation(chats.filterNot{options.concealed(it.id)},options, {adding=false}) { adding=false;openChat(it) }
    if(deep) FullPage({deep=false}) {
        app.orubus.exwa.features.SearchScreen(chats.filterNot {options.concealed(it.id)}, {deep=false;openChat(it)}, {deep=false},query,openResult)
    }
    Box(Modifier.fillMaxSize().background(p.bg)) {
        val collection=LocalCollection.current
        if(collection!=null) {
            coil.compose.AsyncImage(collection.image,null,Modifier.fillMaxWidth().height(242.dp),
                contentScale=androidx.compose.ui.layout.ContentScale.Crop,alpha=if(p.dark).46f else .28f)
            Box(Modifier.fillMaxWidth().height(243.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to p.bg.copy(.38f),.46f to p.bg.copy(.22f),1f to p.bg)))
        }
        val title=when(filter){8->custom?.name?:"Chat list";4->"Archived";5->"No history";else->"Chats"}
        val atTop by remember(listState){androidx.compose.runtime.derivedStateOf{listState.firstVisibleItemIndex==0}}
        var searchExpanded by remember {mutableStateOf(false)}
        val config=androidx.compose.ui.platform.LocalConfiguration.current
        val compactHeight=config.screenHeightDp < 480
        val inline=inlineInbox(config.screenWidthDp,config.screenHeightDp)
        val searching=compactHeight && (searchExpanded || query.isNotEmpty())
        val searchFocus=remember {androidx.compose.ui.focus.FocusRequester()}
        fun closeSearch(){searchExpanded=false;setQuery("");focus.clearFocus()}
        androidx.activity.compose.BackHandler(enabled=searching) {closeSearch()}
        val keyboardOpen=inboxKeyboardOpen()
        val searchOnly=singleSearchHeader(compactHeight,inline,searching,keyboardOpen)
        val filterChips: @Composable (Modifier)->Unit = { filterModifier ->
            // ---- filter chips with live counts ---------------------------------
            Row(
                filterModifier
                    .horizontalScroll(rememberScrollState()).padding(horizontal = if(inline)8.dp else 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if(!ios){
                    Chip("Inbox",filter==0,accent){select(0)}
                    Chip("All "+active.size,filter==6,accent){select(6)}
                }else Chip("All", filter == 0, accent) { select(0) }
                Chip(if (unreadCount > 0) "Unread $unreadCount" else "Unread", filter == 1, accent) { select(1) }
                Chip(if(favCount>0)"Favorites $favCount" else "Favorites", filter == 2, accent) { select(2) }
                Chip("Groups", filter == 3 && folder.isBlank(), accent) {folder="";select(3)}
                if(ios && filter==6) Chip("Including archive",true,accent) {select(0)}
                if(options.on("categorize",default=true)) Chip("Questions",filter==7,accent){select(7)}
                if(filter==3) folders.forEach { value ->
                    Chip(value,folder==value,accent){folder=if(folder==value)"" else value}
                }
                if (emptyCount > 0) Chip("No history $emptyCount", filter == 5, accent) { select(5) }
                personal?.forEach { group->
                    Chip(group.name,filter==8 && personalId==group.id,accent){personalId=group.id;select(8)}
                }
                if(personal!=null)Chip("+ List",false,accent){listManager=true}
                if(compactHeight && archivedCount>0 && filter!=4)Chip("Archived $archivedCount",false,accent){select(4)}
                if (filter == 4) Chip("Archived", true, accent) { select(0) }
            }
        }
        val expanded=query.isEmpty() && atTop && !compactHeight
        val lens=chatNotchGap()
        val titleMax=(config.screenWidthDp.dp-lens)/2-23.dp
        Column(Modifier.fillMaxSize().then(if(searchOnly)Modifier.displayCutoutPadding() else Modifier).statusBarsPadding().imePadding()) {
            if(!searchOnly) Row(Modifier.fillMaxWidth().padding(start=if(inline)12.dp else 17.dp,end=if(inline)4.dp else 12.dp)
                .heightIn(min=if(lens>0.dp || inline)52.dp else if(ios)62.dp else 64.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text(title,if(lens>0.dp)Modifier.widthIn(max=titleMax) else if(inline)Modifier.widthIn(max=105.dp) else Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                    fontFamily=if(collection==CollectionStyle.SUN)androidx.compose.ui.text.font.FontFamily.Serif else androidx.compose.ui.text.font.FontFamily.Default,
                    fontWeight=FontWeight.Bold,fontSize=if(expanded && ios)27.sp else if(expanded)30.sp else 22.sp,
                    lineHeight=if(inline)26.sp else 38.sp,color=p.text)
                if(lens>0.dp)Spacer(Modifier.weight(1f))
                if(inline) filterChips(Modifier.weight(1f))
                if(compactHeight)IconButton(onClick={if(searching)closeSearch() else searchExpanded=true}){
                    Icon(if(searching)Icons.Filled.Close else Icons.Filled.Search,if(searching)"Close search" else "Open search")
                }
                app.orubus.exwa.AccountButton()
                if(!ios)IconButton(onClick=onSettings,modifier=Modifier.headerIcon()){
                    Icon(Icons.Filled.Settings,"Settings",Modifier.size(24.dp),tint=p.text)
                }
            }
            // ---- search pill --------------------------------------------------
            LaunchedEffect(searchExpanded,compactHeight) {
                if (compactHeight && searchExpanded) searchFocus.requestFocus()
            }
            if(!compactHeight || searching) Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal=16.dp).popupPanel(p.pill,collection?.corner?.dp ?: if(ios)16.dp else 28.dp).padding(start=14.dp,end=2.dp).heightIn(min=if(ios)39.dp else 50.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if(searchOnly) IconButton(onClick={closeSearch()}) {
                    Icon(Icons.Filled.Close,"Close search",tint=p.text)
                } else Icon(
                    Icons.Filled.Search, null,
                    tint = p.textDim, modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(9.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            if (filter == 4) "Search archived" else if(ios)"Search" else "Search chats",
                            fontSize = if(ios)12.sp else 15.sp,
                            color = p.textDim
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { setQuery(it); scope.launch { listState.scrollToItem(0) } },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = if(ios)12.sp else 15.sp, color = p.text),
                        cursorBrush = SolidColor(accent),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch={focus.clearFocus()}),
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus)
                    )
                }
                if(query.isEmpty()){
                    IconButton(onClick={adding=true},modifier=Modifier.size(42.dp)){
                        Icon(Icons.Outlined.Edit,"New chat",Modifier.size(21.dp),tint=p.text)
                    }
                Box {
                    IconButton(onClick={menu=true},modifier=Modifier.size(42.dp)) {Icon(Icons.Filled.MoreHoriz,"Chat menu",Modifier.size(22.dp))}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        if(personal!=null) DropdownMenuItem(text={Text("Manage chat lists")},onClick={menu=false;listManager=true})
                        DropdownMenuItem(text={Text("Search chat history")},onClick={menu=false;deep=true})
                        if(!granted) DropdownMenuItem(text={Text("Use contacts")},onClick={menu=false;askContacts.launch(permission)})
                        if(!notifications) DropdownMenuItem(text={Text("Enable alerts")},onClick={
                            menu=false
                            if(android.os.Build.VERSION.SDK_INT>=33) askAlerts.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            else alertContext.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,alertContext.packageName))
                        })
                        DropdownMenuItem(text={Text("All chats including archived · "+active.size)},onClick={menu=false;select(6)})
                        DropdownMenuItem(text={Text("Settings")},onClick={menu=false;onSettings()})
                    }
                }
                }
                if(query.isNotEmpty()) {
                    IconButton(onClick={setQuery("")}) {Icon(Icons.Filled.Cancel,"Clear search",tint=p.textDim)}
                    if(searchOnly) {
                        if(query.trim().length>=2) IconButton(onClick={deep=true;focus.clearFocus()}){
                            Icon(Icons.Filled.Search,"Search messages in all chats",tint=accent)
                        }
                    } else TextButton(onClick={closeSearch()}){Text("Cancel",color=accent)}
                }
            }
            if(!searchOnly && query.trim().length>=2) TextButton(onClick={deep=true},modifier=Modifier.padding(start=8.dp)){Text("Search messages in all chats")}
            if(!inline && !searchOnly) Spacer(Modifier.height(8.dp))

            if(!inline && !searchOnly) filterChips(Modifier.fillMaxWidth())
            Spacer(Modifier.height(if(searchOnly)0.dp else if(inline)4.dp else 10.dp))

            // ---- archived row ----------------------------------------------------
            if (!compactHeight && !searchOnly && filter == 0 && query.isBlank() && archivedCount > 0) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { select(4) }
                        .padding(horizontal = 22.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Outlined.Archive, null,
                        tint = p.textDim, modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(36.dp))
                    Text(
                        "Archived",
                        fontSize = if(ios)13.sp else 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.textDim
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        archivedCount.toString(),
                        fontSize = if(ios)10.sp else 13.sp,
                        color = p.textDim
                    )
                }
            }

            // ---- list --------------------------------------------------------------
            if(shown.isEmpty() && loading) LoadingRows("Chats") else if (shown.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = if(inline || keyboardOpen)8.dp else 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if(!keyboardOpen) Icon(
                        Icons.Filled.ChatBubble, null,
                        tint = p.textDim.copy(alpha = 0.4f),
                        modifier = Modifier.size(44.dp)
                    )
                    if(!keyboardOpen) Spacer(Modifier.height(12.dp))
                    Text(
                        when {
                            unavailable -> "Waiting for the message store…"
                            query.isNotBlank() -> "No matching chats"
                            filter==1 -> "You’re all caught up"
                            filter!=0 -> "No chats in this list"
                            active.isNotEmpty() -> "Your conversations are archived. Tap Archived to see them."
                            else -> "No chats yet. Tap the pencil to start a conversation."
                        },
                        fontSize = 13.sp,
                        color = p.textDim,
                        modifier = Modifier.padding(horizontal = 40.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().chatFade(listState,if(ios && listState.canScrollBackward)10.dp else 0.dp,
                    if(!keyboardOpen && !app.orubus.exwa.glass.LocalLiquidMode.current && (ios || collection!=null))74.dp else 0.dp,
                    flatBackground=if(collection==null || !compactHeight)p.bg else null),state=listState,contentPadding=PaddingValues(bottom=if(keyboardOpen)8.dp else 96.dp)) {
                    items(shown, key = { it.id }) { chat ->
                        val fl = (locals[chat.id] ?: ChatLocal.Flags()).copy(
                            pinned = chat.pinned, muted = chat.archived || options.muteUntil(chat.id,chat.muted || locals[chat.id]?.muted==true)>muteNow, archived = chat.archived, favorite = chat.favorite)
                        val concealed = options.concealed(chat.id)
                        DisposableEffect(drag,chat.id,concealed){onDispose{drag.rows.remove(chat.id)}}
                        val target = if (concealed) Modifier else Modifier.onPlaced { drag.rows[chat.id] = it }
                        Box(Modifier.fillMaxWidth().then(target)){
                        SwipeChat(swiped==chat.id,{swiped=if(it)chat.id else ""},chat,
                            {change(chat,"pinned",!chat.pinned)}, {change(chat,"archived",!chat.archived)},
                            {scope.launch { ChatLocal(prefs).toggle(chat.id,"unreadMark");reloadLocal() }},fl.unreadMark,
                            {menuFor=chat}) {
                        ChatRow(
                            tight=compactHeight && keyboardOpen,
                            canExpand = !concealed,
                            chat = if(concealed)chat.copy(previewReceipt="") else chat,
                            marker = (queue[chat.id] ?: options.get("matchedCategory",chat.id).takeIf{it.isNotBlank() && chat.unread>0})
                                ?.takeUnless{concealed || options.on("previews",chat.id)},
                            draft = drafts[chat.id]?.takeUnless { concealed },
                            flags = fl,
                            accent = accent,
                            onClick = { if(swiped.isNotBlank())swiped="" else openChat(chat.id) },
                            onLongPress = { menuFor = chat }
                        )
                        }
                        if(!concealed && drag.active) {
                            val hover = drag.target == chat.id
                            val motion = app.orubus.exwa.features.LocalMotion.current
                            val fill by androidx.compose.animation.core.animateFloatAsState(
                                if(hover) 1f else 0f,
                                if(motion) androidx.compose.animation.core.tween(155) else androidx.compose.animation.core.snap(),
                                label="Assistant target")
                            Box(Modifier.matchParentSize().graphicsLayer {
                                scaleX = fill
                                alpha = fill
                            }.background(accent.copy(alpha=.2f),androidx.compose.foundation.shape.RoundedCornerShape(18.dp)))
                        }
                        }
                        if(collection!=CollectionStyle.IRIS)Box(
                            Modifier
                                .padding(start = 78.dp)
                                .fillMaxWidth()
                                .height(0.6.dp)
                                .background(p.divider)
                        )
                    }
                }
            }
        }

        // ---- liquid glass long-press menu — iOS WhatsApp's overlay ------------
        androidx.activity.compose.BackHandler(enabled = menuFor != null) { menuFor = null }
        menuFor?.let { target ->
            val fl = locals[target.id] ?: ChatLocal.Flags()
            GlassActions({menuFor=null}){ChatActionMenu(
                chatName = target.name, preview=target,protected=options.concealed(target.id) || options.on("previews",target.id) || options.on("private",target.id),locked=options.on("locked",target.id),
                flags = fl.copy(muted = target.archived || options.muteUntil(target.id,target.muted || fl.muted)>muteNow, pinned = target.pinned || fl.pinned,
                    archived = target.archived || fl.archived, favorite = target.favorite || fl.favorite),
                accent = accent,
                onDismiss = { menuFor = null },
                onAction = { action ->
                    menuFor = null
                    when(action){
                        "unread" -> scope.launch{ChatLocal(prefs).toggle(target.id,"unreadMark");reloadLocal()}
                        "archive" -> change(target,"archived",!target.archived)
                        "mute" -> if(target.archived)ctx.notice("Unarchive to restore this chat’s notification settings.") else muteTarget=target
                        "lock" -> ctx.exwaActivity()?.let{host->host.authenticate{
                            host.lifecycleScope.launch{
                                runCatching{prefs.saveOption("locked",(!options.on("locked",target.id)).toString(),target.id)}
                                    .onSuccess{app.orubus.exwa.notify.MessageAlerts.cancel(ctx,target.id)}
                                    .onFailure{ctx.notice("Couldn’t save lock settings.")}
                            }
                        }}
                        "favorite" -> change(target,"favorite",!target.favorite)
                        "pin" -> change(target,"pinned",!target.pinned)
                        "delete" -> confirm=target
                    }
                }
            )}
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Chip(label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    val p = LocalPal.current
    val ios=LocalIos.current
    val shape = RoundedCornerShape(22.dp)
    val request=remember {BringIntoViewRequester()}
    LaunchedEffect(selected) {
        if(selected){androidx.compose.runtime.withFrameNanos{};request.bringIntoView()}
    }
    Box(
        Modifier
            .bringIntoViewRequester(request)
            .semantics{this.selected=selected}
            .clip(shape)
            .background(if(!ios){if(selected)accent else p.pill} else if (selected) lerp(p.bg,accent,if(p.dark).31f else .14f) else if(p.dark)p.pill else p.bg,shape)
            .then(if(ios)Modifier.border(0.75.dp,if(selected)accent.copy(alpha=.35f) else p.textDim.copy(alpha=.25f),shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = if(ios)10.dp else 12.dp, vertical = if(ios)5.dp else 10.dp)
    ) {
        Text(
            label,
            fontSize = if(ios)11.sp else 14.sp,lineHeight=if(ios)15.sp else 19.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if(!ios){if(selected)MaterialTheme.colorScheme.onPrimary else p.text} else if (selected && !p.dark) accent else if(selected)p.text else p.textDim
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(tight:Boolean,canExpand:Boolean,marker:String?,
    chat: Chat,
    draft:String?,
    flags: ChatLocal.Flags,
    accent: Color,
    onClick: () -> Unit,
    onLongPress: () -> Unit
) {
    val p = LocalPal.current
    val ios=LocalIos.current
    val collection=LocalCollection.current
    val effectiveUnread = chat.unread > 0 || flags.unreadMark
    Row(
        Modifier
            .fillMaxWidth()
            .then(if(collection==CollectionStyle.IRIS)Modifier.padding(horizontal=10.dp,vertical=3.dp)
                .clip(RoundedCornerShape(21.dp)).background(if(effectiveUnread)p.surfaceHi else p.surface) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(start=16.dp,end=if(ios)12.dp else 16.dp).padding(vertical=if(tight)1.dp else if(ios)8.dp else 10.dp).heightIn(min=if(tight)48.dp else 54.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ExpandableAvatar(chat,if(tight)38.dp else when(collection){CollectionStyle.TIDE->44.dp;CollectionStyle.SUN->54.dp;else->50.dp},canExpand)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (flags.pinned) {
                    Icon(
                        Icons.Filled.PushPin, null,
                        tint = p.textDim, modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    chat.name,
                    fontFamily=if(collection==CollectionStyle.SUN)androidx.compose.ui.text.font.FontFamily.Serif else androidx.compose.ui.text.font.FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if(ios)13.sp else if(collection==CollectionStyle.TIDE)15.sp else 17.sp,lineHeight=if(ios)16.sp else 21.sp,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if(ios)TimeFmt.inbox(chat.ts) else TimeFmt.short(chat.ts),
                    fontSize = if(ios)10.sp else 13.sp,lineHeight=if(ios)13.sp else 17.sp,
                    fontWeight = if (effectiveUnread) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (effectiveUnread) accent else p.textDim
                )
            }
            Spacer(Modifier.height(1.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (flags.unreadMark) {
                    Icon(
                        Icons.Filled.ChatBubble, null,
                        tint = accent, modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                val receipt=previewTick(chat.previewReceipt,draft,marker)
                if(receipt.isNotEmpty()){
                    val read=receipt=="read" || receipt=="played"
                    Icon(when(receipt){
                        "pending"->Icons.Filled.Schedule
                        "sent"->Icons.Filled.Check
                        else->Icons.Filled.DoneAll
                    },receipt,Modifier.size(17.dp),tint=if(read)if(p.dark)Color(0xff53bdeb) else Color(0xff007abc) else p.textDim)
                    Spacer(Modifier.width(3.dp))
                }
                if(marker!=null && receipt!="pending")Text(marker+" · ",fontWeight=FontWeight.SemiBold,color=accent,fontSize=14.sp)
                if(draft!=null)Text("Draft · ",fontWeight=FontWeight.SemiBold,color=accent,fontSize=14.sp)
                Text(
                    draft ?: ((if(chat.name.startsWith("+") && chat.profile.isNotBlank())"~"+chat.profile.removePrefix("~").take(22)+" · " else "") +
                        (if (chat.archived) "Archived · " else "") + chat.lastMessage),
                    fontSize = if(ios)12.sp else 15.sp,lineHeight=if(ios)15.sp else 19.sp,
                    color = p.textDim,
                    maxLines = if(tight || collection==CollectionStyle.TIDE)1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (flags.muted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.NotificationsOff, null,
                        tint = p.textDim, modifier = Modifier.size(14.dp)
                    )
                }
                if (effectiveUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(accent)
                            .defaultMinSize(minWidth=18.dp,minHeight=18.dp).padding(horizontal=if(ios)5.dp else 7.dp,vertical=1.dp),contentAlignment=Alignment.Center
                    ) {
                        Text(
                            if(chat.unread>99)"99+" else (chat.unread.takeIf { it > 0 } ?: 1).toString(),
                            fontSize = if(ios)10.sp else 12.sp,lineHeight=if(ios)13.sp else 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}

/** iOS WhatsApp's long-press menu, rendered as one liquid glass sheet. */
@Composable
private fun ChatActionMenu(
    chatName: String,preview:Chat,protected:Boolean,locked:Boolean,
    flags: ChatLocal.Flags,
    accent: Color,
    onDismiss: () -> Unit,
    onAction: (String) -> Unit
) {
    val p = LocalPal.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onDismiss)
            .statusBarsPadding().padding(bottom = 98.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        val ios=LocalIos.current
        val bubbles=bubblePalette()
        val ctx=androidx.compose.ui.platform.LocalContext.current
        val high=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=8.dp)){
        if(ios && !protected && high>=610){
            val history by androidx.compose.runtime.produceState<List<app.orubus.exwa.data.Message>>(emptyList(),preview.id){
                value=runCatching{HistoryReader(ctx).page(preview.id).messages.filter{!it.viewOnce && !it.deleted &&
                    it.kind=="text" && it.body.isNotBlank()}.takeLast(3)}.getOrDefault(emptyList())
            }
            if(history.isNotEmpty())Column(Modifier.fillMaxWidth().popupPanel(p.surface,26.dp).padding(12.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                history.forEach{m->
                    Text(m.body.take(160),Modifier.align(if(m.fromMe)Alignment.End else Alignment.Start)
                        .fillMaxWidth(.76f).clip(RoundedCornerShape(14.dp))
                        .background(if(m.fromMe)bubbles.bubbleOutTop else bubbles.bubbleIn).padding(horizontal=10.dp,vertical=7.dp),
                        color=p.text,fontSize=14.sp,lineHeight=18.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Column(
            Modifier
                .width(if(ios)250.dp else 280.dp).popupPanel(p.surfaceHi)

                .padding(vertical = 8.dp)
        ) {
            Text(chatName,Modifier.padding(horizontal=16.dp,vertical=8.dp),maxLines=1,fontWeight=FontWeight.SemiBold)
            MenuRow(Icons.Filled.Check, if (flags.unreadMark) "Mark as read" else "Mark as unread") {
                onAction("unread")
            }
            MenuRow(Icons.Outlined.Archive, if (flags.archived) "Unarchive" else "Archive") {
                onAction("archive")
            }
            MenuRow(Icons.Filled.NotificationsOff, if(flags.archived) "Muted while archived" else if (flags.muted) "Mute settings" else "Mute") {
                onAction("mute")
            }
            MenuRow(Icons.Filled.Lock,if(locked)"Unlock chat" else "Lock chat"){onAction("lock")}
            MenuRow(Icons.Filled.PushPin, if (flags.pinned) "Unpin" else "Pin") {
                onAction("pin")
            }
            MenuRow(Icons.Filled.Favorite, if (flags.favorite) "Remove from Favourites" else "Add to Favourites") {
                onAction("favorite")
            }
            MenuRow(Icons.Filled.Delete, "Clear chat", tint = Color(0xFFFF6961)) {
                onAction("delete")
            }
        }
    }
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    label: String,
    tint: Color = LocalPal.current.text,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, fontSize = 15.sp, color = tint)
    }
}

internal fun previewTick(receipt:String,draft:String?,marker:String?)=when{
    draft!=null->""
    marker=="Sending" || marker=="Queued"->"pending"
    marker!=null->""
    receipt in setOf("sent","delivered","read","played")->receipt
    else->""
}

internal fun inlineInbox(widthDp:Int,heightDp:Int) = widthDp>=480 && heightDp<480 && widthDp>heightDp

internal fun singleSearchHeader(compact:Boolean,inline:Boolean,searching:Boolean,ime:Boolean):Boolean =
    (inline && searching) || (ime && (!compact || searching))

// Only recompose the header and tab bar when visibility actually changes.
// imePadding consumes the individual keyboard animation frames in layout.
@Composable
internal fun inboxKeyboardOpen():Boolean {
    val ime=WindowInsets.ime
    val density=androidx.compose.ui.platform.LocalDensity.current
    return remember(ime,density) { derivedStateOf { ime.getBottom(density)>0 } }.value
}
