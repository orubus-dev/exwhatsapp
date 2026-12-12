package app.orubus.exwa.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.TimeFmt
import org.json.JSONObject
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.components.FilterChips
import app.orubus.exwa.ui.glass.GlassFab
import app.orubus.exwa.ui.glass.blurScreen

private val sampleChats = listOf(
    Chat("sample1@s.whatsapp.net", "Karina", "glass hits different fr", 0L, 2),
    Chat("sample2@s.whatsapp.net", "Orubus Dev", "pairing code works, check anti-delete", 0L, 0),
    Chat("sample3@s.whatsapp.net", "Shyamsa", "voice note", 0L, 1, isGroup = false)
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatsScreen(openChat: (String) -> Unit) {
    var chats by remember { mutableStateOf(listOf<Chat>()) }
    var filter by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var newChatOpen by remember { mutableStateOf(false) }
    var newChatTo by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        runCatching {
            val res = CoreBus.request("chats.list", JSONObject().put("limit", 200))
            val arr = res.optJSONObject("result")?.optJSONArray("chats")
            if (arr != null && arr.length() > 0) chats = Json.chats(arr)
        }.onFailure {
            chats = sampleChats
        }
        CoreBus.events.collect { ev ->
            if (ev.optString("event") == "message.new") {
                val data = ev.optJSONObject("data") ?: return@collect
                val chatId = data.optString("chatId", data.optString("from"))
                val name = data.optString("chatName", chatId)
                val body = data.optString("body")
                val idx = chats.indexOfFirst { it.id == chatId }
                chats = if (idx >= 0) {
                    val c = chats[idx]
                    listOf(
                        c.copy(lastMessage = body, ts = System.currentTimeMillis(), unread = c.unread + 1)
                    ) + chats.filterIndexed { i, _ -> i != idx }
                } else {
                    listOf(Chat(chatId, name, body, System.currentTimeMillis(), 1)) + chats
                }
            }
        }
    }

    val shown = chats
        .asSequence()
        .filter { query.isBlank() || it.name.contains(query, ignoreCase = true) || it.id.contains(query) }
        .filter {
            when (filter) {
                1 -> it.unread > 0
                2 -> it.isGroup
                3 -> it.pinned
                else -> true
            }
        }
        .sortedWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.ts })
        .toList()

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .blurScreen(menuFor != null)
        ) {
            ExwaTopBar(
                title = "Chats",
                menuItems = listOf(
                    "New group" to { newChatOpen = true },
                    "Starred" to {},
                    "Archived" to {},
                    "Settings" to {}
                )
            )

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Ask Meta AI or Search") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
            )

            Spacer(Modifier.height(10.dp))
            FilterChips(listOf("All", "Unread", "Groups", "Favorites"), filter) { filter = it }

            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Archive, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.width(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text("Archived", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }

            if (shown.isEmpty()) {
                EmptyState("No chats yet. Everything loads once you link.")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.id }) { chat ->
                        var menuOpen by remember(chat.id) { mutableStateOf(false) }
                        LaunchedEffect(menuOpen) {
                            if (menuOpen) menuFor = chat.id else if (menuFor == chat.id) menuFor = null
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { openChat(chat.id) },
                                    onLongClick = { menuOpen = true }
                                )
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(chat.name, accentIndex = chat.id.hashCode())
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (chat.pinned) {
                                        Icon(
                                            Icons.Filled.PushPin, contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.width(14.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(
                                        chat.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 16.sp,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        TimeFmt.short(chat.ts),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        chat.lastMessage.ifBlank { "tap to open" },
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (chat.unread > 0) {
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            Modifier
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                chat.unread.toString(),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                    }
                                }
                            }

                            Box {
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(if (chat.pinned) "Unpin" else "Pin") },
                                        onClick = {
                                            menuOpen = false
                                            chats = chats.map {
                                                if (it.id == chat.id) it.copy(pinned = !it.pinned) else it
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (chat.muted) "Unmute" else "Mute") },
                                        onClick = {
                                            menuOpen = false
                                            chats = chats.map {
                                                if (it.id == chat.id) it.copy(muted = !it.muted) else it
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Archive") },
                                        onClick = { menuOpen = false }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete") },
                                        leadingIcon = {
                                            Icon(Icons.Filled.Delete, contentDescription = null)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            chats = chats.filterNot { it.id == chat.id }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        GlassFab(
            onClick = { newChatOpen = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
        ) {
            Icon(
                Icons.Filled.ChatBubble,
                contentDescription = "new chat",
                tint = MaterialTheme.colorScheme.onPrimary
            )
        }
    }

    if (newChatOpen) {
        AlertDialog(
            onDismissRequest = { newChatOpen = false },
            title = { Text("New chat") },
            text = {
                OutlinedTextField(
                    value = newChatTo,
                    onValueChange = { newChatTo = it },
                    label = { Text("Phone number (with country code)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    newChatOpen = false
                    if (newChatTo.isNotBlank()) {
                        val id = newChatTo.replace(Regex("[^0-9]"), "") + "@s.whatsapp.net"
                        openChat(id)
                    }
                }) { Text("Open") }
            },
            dismissButton = { TextButton(onClick = { newChatOpen = false }) { Text("Cancel") } }
        )
    }
}
