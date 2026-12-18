package app.orubus.exwa.ui.screens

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
import app.orubus.exwa.glass.glassPanel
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
fun ChatsScreen(options:ExwaPrefs.Options,chats: List<Chat>, loading: Boolean, unavailable: Boolean,
                listState: androidx.compose.foundation.lazy.LazyListState,
                filter: Int, setFilter: (Int) -> Unit, query: String, setQuery: (String) -> Unit,
                reload: () -> Unit, openChat: (String) -> Unit, onSettings: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ExwaPrefs(ctx) }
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
    var menuFor by remember { mutableStateOf<Chat?>(null) }

    fun reloadLocal() {
        scope.launch { locals = ChatLocal(prefs).all() }
    }

    LaunchedEffect(Unit) { reloadLocal() }
    fun select(value: Int) {
        setFilter(value)
        scope.launch { listState.scrollToItem(0) }
    }
    androidx.activity.compose.BackHandler(enabled = query.isNotBlank() || filter != 0) {
        if (query.isNotBlank()) setQuery("") else select(0)
    }
    val active = remember(chats) { chats.filter { it.hasContent } }
    val archivedCount = active.count { it.archived }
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
    val favCount = active.count { it.favorite }
    val groupCount = active.count { it.isGroup }
    val folders=remember(chats,options) { chats.filter { it.isGroup }.map { options.get("folder",it.id) }.filter { it.isNotBlank() }.distinct() }
    var folder by remember {mutableStateOf("")}
    val shown = remember(chats, locals, filter, query,folder,options) {
        val term = query.trim()
        val digits = term.filter(Char::isDigit)
        chats.filter { chat ->
            val match = term.isBlank() || chat.name.contains(term, true) || chat.profile.contains(term, true) ||
                (digits.isNotEmpty() && chat.phone?.contains(digits) == true) ||
                (chat.hasContent && chat.lastMessage.contains(term, true))
            match && when (filter) {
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
    Box(Modifier.fillMaxSize().background(p.bg)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(when (filter) { 4 -> "Archived"; 5 -> "No history"; else -> "Chats" }, fontSize = 30.sp,
                    fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.weight(1f))
                if (!granted) androidx.compose.material3.TextButton(onClick = { askContacts.launch(permission) }) {
                    Text("Use contacts", fontSize = 14.sp)
                }
                app.orubus.exwa.AccountButton()
                IconButton(onClick = onSettings,
                    modifier = Modifier.background(p.pill, CircleShape)) {
                    Icon(Icons.Filled.Settings, "Settings", tint = p.text)
                }
            }
            if (!notifications) {
                androidx.compose.material3.TextButton(onClick = {
                    if (android.os.Build.VERSION.SDK_INT >= 33)
                        askAlerts.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else alertContext.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, alertContext.packageName))
                }, modifier = Modifier.padding(horizontal = 10.dp)) {
                    Text("Enable message and call alerts")
                }
            } else Spacer(Modifier.height(10.dp))

            // ---- search pill --------------------------------------------------
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(p.pill)
                    .glassPanel(
                        RoundedCornerShape(30.dp),
                        dark = p.dark,
                        intensity = 0.62f,
                        blur = 12.dp,
                        edgeWidth = 8.dp,
                        distort = 6.dp
                    )
                    .background(p.pill.copy(alpha = 0.84f), RoundedCornerShape(30.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Search, null,
                    tint = p.textDim, modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(9.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            if (filter == 4) "Search archived" else "Search chats",
                            fontSize = 15.sp,
                            color = p.textDim
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { setQuery(it); scope.launch { listState.scrollToItem(0) } },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = p.text),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            // ---- filter chips with live counts ---------------------------------
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Chip("Inbox", filter == 0, accent) { select(0) }
                Chip("All ${active.size}", filter == 6, accent) { select(6) }
                Chip(if (unreadCount > 0) "Unread $unreadCount" else "Unread", filter == 1, accent) { select(1) }
                Chip(if (favCount > 0) "Favorites $favCount" else "Favorites", filter == 2, accent) { select(2) }
                Chip(if (groupCount > 0) "Groups $groupCount" else "Groups", filter == 3, accent) { select(3) }
                if(options.on("categorize",default=true)) Chip("Questions",filter==7,accent){select(7)}
                if(filter==3) folders.forEach { value ->
                    Chip(value,folder==value,accent){folder=if(folder==value)"" else value}
                }
                if (emptyCount > 0) Chip("No history $emptyCount", filter == 5, accent) { select(5) }
                if (filter == 4) Chip("Archived", true, accent) { select(0) }
            }
            Spacer(Modifier.height(10.dp))

            // ---- archived row ----------------------------------------------------
            if (filter == 0 && query.isBlank() && archivedCount > 0) {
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
                    Spacer(Modifier.width(16.dp))
                    Text(
                        "Archived",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.textDim
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        archivedCount.toString(),
                        fontSize = 13.sp,
                        color = p.textDim
                    )
                }
            }

            // ---- list --------------------------------------------------------------
            if (shown.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Filled.ChatBubble, null,
                        tint = p.textDim.copy(alpha = 0.4f),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        when {
                            loading -> "Opening your chats…"
                            unavailable -> "Waiting for the message store…"
                            query.isNotBlank() || filter != 0 -> "No matching chats"
                            active.isNotEmpty() -> "Your conversations are archived. Tap Archived or All to see them."
                            else -> "No messages available. Check Chat history in Settings."
                        },
                        fontSize = 13.sp,
                        color = p.textDim,
                        modifier = Modifier.padding(horizontal = 40.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 92.dp)) {
                    items(shown, key = { it.id }) { chat ->
                        val fl = (locals[chat.id] ?: ChatLocal.Flags()).copy(
                            pinned = chat.pinned, muted = chat.muted, archived = chat.archived, favorite = chat.favorite)
                        ChatRow(
                            chat = chat,
                            flags = fl,
                            accent = accent,
                            onClick = { openChat(chat.id) },
                            onLongPress = { menuFor = chat }
                        )
                        Box(
                            Modifier
                                .padding(start = 84.dp)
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
            ChatActionMenu(
                chatName = target.name,
                flags = fl.copy(muted = target.muted || fl.muted, pinned = target.pinned || fl.pinned,
                    archived = target.archived || fl.archived, favorite = target.favorite || fl.favorite),
                accent = accent,
                onDismiss = { menuFor = null },
                onAction = { action ->
                    menuFor = null
                    scope.launch {
                        when (action) {
                            "unread" -> ChatLocal(prefs).toggle(target.id, "unreadMark")
                            "archive" -> {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        CoreBus.request(
                                            "chats.flags",
                                            JSONObject().put("chatId", target.id)
                                                .put("archived", !(target.archived || (locals[target.id]?.archived == true)))
                                        )
                                    }
                                }
                            }
                            "mute" -> {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        CoreBus.request(
                                            "chats.flags",
                                            JSONObject().put("chatId", target.id)
                                                .put("muted", !(target.muted || (locals[target.id]?.muted == true)))
                                        )
                                    }
                                }
                            }
                            "favorite" -> {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        CoreBus.request(
                                            "chats.flags",
                                            JSONObject().put("chatId", target.id)
                                                .put("favorite", !(target.favorite || (locals[target.id]?.favorite == true)))
                                        )
                                    }
                                }
                            }
                            "pin" -> {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        CoreBus.request(
                                            "chats.flags",
                                            JSONObject().put("chatId", target.id)
                                                .put("pinned", !(target.pinned || (locals[target.id]?.pinned == true)))
                                        )
                                    }
                                }
                            }
                            "delete" -> {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        CoreBus.request("chats.clear", JSONObject().put("chatId", target.id))
                                    }
                                }
                                ChatLocal(prefs).remove(target.id)
                            }
                        }
                        reloadLocal()
                        reload()
                    }
                }
            )
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    val p = LocalPal.current
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) accent else p.pill, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else p.text
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: Chat,
    flags: ChatLocal.Flags,
    accent: Color,
    onClick: () -> Unit,
    onLongPress: () -> Unit
) {
    val p = LocalPal.current
    val effectiveUnread = chat.unread > 0 || flags.unreadMark
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        app.orubus.exwa.ui.components.ChatAvatar(chat,49.dp)
        Spacer(Modifier.width(14.dp))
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
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    TimeFmt.short(chat.ts),
                    fontSize = 13.sp,
                    fontWeight = if (effectiveUnread) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (effectiveUnread) accent else p.textDim
                )
            }
            val phone = chat.phone
            if (phone != null) {
                val numberTitle = chat.name.startsWith("+") && chat.name.filter(Char::isDigit) == phone.drop(1)
                val detail = when {
                    chat.localMatch -> app.orubus.exwa.data.HistoryReader.formatted(phone) + " · Local match"
                    !numberTitle -> app.orubus.exwa.data.HistoryReader.formatted(phone) +
                        if (chat.profile.isNotBlank() && !chat.name.equals(chat.profile,true))
                            "  ~" + chat.profile.removePrefix("~") else ""
                    chat.profile.isNotBlank() && chat.profile.filter(Char::isDigit) != phone.drop(1) -> "~" + chat.profile.removePrefix("~")
                    else -> null
                }
                if (detail != null) Text(detail, fontSize = 12.sp, color = p.textDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Text(
                    (if (chat.archived) "Archived · " else "") + chat.lastMessage,
                    fontSize = 14.sp,
                    color = p.textDim,
                    maxLines = 1,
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
                            .padding(horizontal = 7.dp, vertical = 1.dp)
                    ) {
                        Text(
                            (chat.unread.takeIf { it > 0 } ?: 1).toString(),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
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
    chatName: String,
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
            .padding(bottom = 120.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        Column(
            Modifier
                .padding(14.dp)
                .width(280.dp)
                .glassPanel(RoundedCornerShape(30.dp), dark = p.dark, intensity = 1.25f)
                .padding(vertical = 8.dp)
        ) {
            MenuRow(Icons.Filled.Check, if (flags.unreadMark) "Mark as read" else "Mark as unread") {
                onAction("unread")
            }
            MenuRow(Icons.Outlined.Archive, if (flags.archived) "Unarchive" else "Archive") {
                onAction("archive")
            }
            MenuRow(Icons.Filled.NotificationsOff, if (flags.muted) "Unmute" else "Mute") {
                onAction("mute")
            }
            MenuRow(Icons.Filled.PushPin, if (flags.pinned) "Unpin" else "Pin") {
                onAction("pin")
            }
            MenuRow(Icons.Filled.Favorite, if (flags.favorite) "Remove from Favourites" else "Add to Favourites") {
                onAction("favorite")
            }
            MenuRow(Icons.Filled.Delete, "Delete", tint = Color(0xFFFF6961)) {
                onAction("delete")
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
