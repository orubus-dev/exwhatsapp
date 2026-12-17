package app.orubus.exwa.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun CommunitiesScreen(openChat: (String) -> Unit, onSettings: () -> Unit) {
    var groups by remember { mutableStateOf(listOf<Chat>()) }

    // real communities: every group chat the account syncs shows here
    LaunchedEffect(Unit) {
        suspend fun reload() {
            runCatching {
                val res = withContext(Dispatchers.IO) {
                    CoreBus.request("chats.list", JSONObject().put("limit", 300))
                }
                val arr = res.optJSONObject("result")?.optJSONArray("chats")
                if (arr != null) {
                    groups = Json.chats(arr).filter { it.isGroup }
                }
            }
        }
        reload()
        CoreBus.events.collect { ev ->
            when (ev.optString("event")) {
                "message.new", "chats.updated", "history.progress" -> reload()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Communities",
            onSettings = onSettings
        )
        if (groups.isEmpty()) {
            EmptyState("No groups yet — group chats arrive with history sync once your account is linked.")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text(
                        "Groups",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                    )
                }
                items(groups, key = { it.id }) { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { openChat(g.id) }.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(g.name.ifBlank { g.id }, accentIndex = g.id.hashCode())
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                g.name.ifBlank { g.id.substringBefore("@") },
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                g.lastMessage.ifBlank { "no messages yet" } + " · " + TimeFmt.short(g.ts),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        if (g.unread > 0) {
                            Text(
                                g.unread.toString(),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}
