package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
fun CommunitiesScreen(chats: List<Chat>, openChat: (String) -> Unit, onSettings: () -> Unit,loading:Boolean=false) {
    val groups = remember(chats) { chats.filter { it.isGroup } }

    var query by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Groups",
            onSettings = onSettings
        )
        OutlinedTextField(query,{query=it},singleLine=true,
            placeholder={Text("Search groups")},shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp))
        val matches=groups.filter { it.name.contains(query.trim(),true) }
        if(loading) LoadingRows("Groups") else if(groups.isNotEmpty() && matches.isEmpty()) {
            EmptyState("No matching groups")
        } else if (groups.isEmpty()) {
            EmptyState("No groups yet — group chats arrive with history sync once your account is linked.")
        } else {
            LazyColumn(Modifier.fillMaxSize(),contentPadding=androidx.compose.foundation.layout.PaddingValues(
                bottom=app.orubus.exwa.glass.liquidDockInset())) {
                item {
                    Text(
                        "Group chats",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                    )
                }
                items(matches, key = { it.id }) { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { openChat(g.id) }.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        app.orubus.exwa.ui.components.ChatAvatar(g,46.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                g.name.ifBlank { "Group" },maxLines=1,overflow=TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                g.lastMessage.ifBlank { "No messages yet" },
                                fontSize = 14.sp,overflow=TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Column(horizontalAlignment=Alignment.End) {
                        Text(TimeFmt.short(g.ts),fontSize=13.sp,color=if(g.unread>0)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (g.unread > 0) {
                            Text(
                                g.unread.toString(),Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary).padding(horizontal=7.dp),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        }
                    }
                }
            }
        }
    }
}
