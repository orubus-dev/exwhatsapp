package app.orubus.exwa.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.glass.blurScreen
import app.orubus.exwa.ui.glass.glassPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private val reactions = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(chatId: String, prefs: ExwaPrefs, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var messages by remember { mutableStateOf(listOf<Message>()) }
    var input by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Message?>(null) }

    // ---- snapshot: the half-typed message survives app exit -------------
    val savedDraft by prefs.chatDraft(chatId).collectAsStateWithLifecycle(initialValue = "")
    LaunchedEffect(savedDraft) {
        if (input.isEmpty() && savedDraft.isNotBlank()) input = savedDraft
    }
    LaunchedEffect(input) {
        if (input.isNotEmpty()) {
            delay(300) // debounce: save after typing settles
            prefs.setChatDraft(chatId, input)
        }
    }

    LaunchedEffect(chatId) {
        runCatching {
            val res = CoreBus.request("messages.recent", JSONObject().put("chatId", chatId).put("limit", 100))
            val arr = res.optJSONObject("result")?.optJSONArray("messages")
            if (arr != null) messages = Json.messages(arr)
        }
        CoreBus.events.collect { ev ->
            if (ev.optString("event") == "message.new") {
                val data = ev.optJSONObject("data") ?: return@collect
                val msg = Json.eventToMessage(data)
                if (msg.chatId == chatId) messages = messages + msg
            }
            if (ev.optString("event") == "message.deleted") {
                val data = ev.optJSONObject("data") ?: return@collect
                val mid = data.optString("id")
                // anti-delete: keep the original body visible, mark as revoked
                messages = messages.map {
                    if (it.id == mid) it.copy(deleted = true, body = data.optString("original", it.body))
                    else it
                }
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .blurScreen(selected != null)
        ) {
            ExwaTopBar(
                title = chatId.substringBefore("@"),
                subtitle = if (CoreBus.connected) "online" else "reconnecting…",
                onBack = onBack,
                menuItems = listOf(
                    "View contact" to {},
                    "Search" to {},
                    "Mute" to {},
                    "Clear chat" to { messages = emptyList() }
                )
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    MessageBubble(
                        msg = msg,
                        onLongPress = { selected = msg }
                    )
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .imePadding()
                    .glassPanel(RoundedCornerShape(26.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Message") },
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp),
                    maxLines = 4
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(12.dp)
                        .combinedClickableCompat(
                            onClick = {
                                val text = input.trim()
                                if (text.isNotEmpty()) {
                                    scope.launch {
                                        runCatching {
                                            CoreBus.request(
                                                "messages.send",
                                                JSONObject()
                                                    .put("to", chatId)
                                                    .put("text", text)
                                            )
                                        }
                                        input = ""
                                        prefs.clearChatDraft(chatId)
                                    }
                                }
                            }
                        )
                ) {
                    Icon(
                        Icons.Filled.Send,
                        contentDescription = "send",
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
                Spacer(Modifier.width(10.dp))
            }
        }

        // message long-press: reactions + context actions over a blurred backdrop
        selected?.let { target ->
            Box(
                Modifier
                    .fillMaxSize()
                    .combinedClickableCompat(onClick = { selected = null }),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        Modifier
                            .glassPanel(RoundedCornerShape(30.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        reactions.forEach { r ->
                            Text(
                                r,
                                fontSize = 26.sp,
                                modifier = Modifier.combinedClickableCompat(onClick = {
                                    scope.launch {
                                        runCatching {
                                            CoreBus.request(
                                                "messages.react",
                                                JSONObject()
                                                    .put("chatId", target.chatId)
                                                    .put("id", target.id)
                                                    .put("emoji", r)
                                            )
                                        }
                                    }
                                    selected = null
                                })
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(
                        Modifier
                            .glassPanel(RoundedCornerShape(24.dp))
                            .padding(20.dp)
                    ) {
                        Text("Copy", fontSize = 16.sp, modifier = Modifier.combinedClickableCompat(onClick = {
                            clipboard.setText(AnnotatedString(target.body))
                            selected = null
                        }))
                        Spacer(Modifier.width(12.dp))
                        Text("Delete for me", fontSize = 16.sp, modifier = Modifier.combinedClickableCompat(onClick = {
                            messages = messages.filterNot { it.id == target.id }
                            selected = null
                        }))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(msg: Message, onLongPress: () -> Unit) {
    val mine = msg.fromMe
    val bubbleShape = RoundedCornerShape(
        topStart = if (mine) 18.dp else 4.dp,
        topEnd = 18.dp,
        bottomStart = 18.dp,
        bottomEnd = if (mine) 4.dp else 18.dp
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start
    ) {
        Box(
            Modifier
                .then(if (mine) Modifier.background(MaterialTheme.colorScheme.primary, bubbleShape)
                       else Modifier.glassPanel(bubbleShape, dark = true))
                .combinedClickableCompat(onClick = {}, onLongClick = onLongPress)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Column {
                if (msg.deleted) {
                    Text(
                        "deleted · recovered by anti-delete",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (mine) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                else MaterialTheme.colorScheme.primary
                    )
                }
                if (msg.viewOnce) {
                    Text(
                        "view once · kept",
                        fontSize = 10.sp,
                        color = if (mine) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                else MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    msg.body.ifBlank { if (msg.kind != "text") "[${msg.kind}]" else "" },
                    color = if (mine) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onBackground,
                    fontSize = 15.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        TimeFmt.short(msg.ts),
                        fontSize = 9.sp,
                        color = if (mine) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (mine) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            if (msg.status == "read") Icons.Filled.DoneAll else Icons.Filled.Check,
                            contentDescription = msg.status,
                            tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f),
                            modifier = Modifier.width(13.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
): Modifier = this.combinedClickable(onClick = onClick, onLongClick = onLongClick)
