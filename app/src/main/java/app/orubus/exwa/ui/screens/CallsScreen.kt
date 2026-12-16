package app.orubus.exwa.ui.screens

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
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
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.Json
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.components.FilterChips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun CallsScreen() {
    var filter by remember { mutableStateOf(0) }
    var calls by remember { mutableStateOf(listOf<Message>()) }

    // real call log — every WhatsApp call that reaches the session lands
    // here from the core (message kind = call)
    LaunchedEffect(Unit) {
        runCatching {
            val res = withContext(Dispatchers.IO) {
                CoreBus.request("calls.list", JSONObject())
            }
            val arr = res.optJSONObject("result")?.optJSONArray("calls")
            if (arr != null) calls = Json.messages(arr)
        }
        CoreBus.events.collect { ev ->
            if (ev.optString("event") == "message.new") {
                val data = ev.optJSONObject("data") ?: return@collect
                if (data.optString("kind") == "call") {
                    calls = listOf(Json.eventToMessage(data)) + calls
                }
            }
        }
    }

    val shown = calls.filter {
        when (filter) {
            1 -> it.meta.contains("missed")
            2 -> !it.fromMe && !it.meta.contains("missed")
            3 -> it.fromMe
            else -> true
        }
    }

    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Calls",
            menuItems = listOf("Call history" to {}, "Settings" to {})
        )
        FilterChips(listOf("All", "Missed", "Incoming", "Outgoing"), filter) { filter = it }
        Spacer(Modifier.height(4.dp))
        if (shown.isEmpty()) {
            EmptyState("No calls yet — incoming and outgoing calls land here once the session is live.")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.id }) { call ->
                    val name = call.sender.ifBlank { call.chatId.substringBefore("@") }
                    val missed = call.meta.contains("missed")
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(name, accentIndex = call.chatId.hashCode())
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                name,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = if (missed) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onBackground
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (missed) Icons.Filled.CallMissed
                                    else if (call.fromMe) Icons.Filled.CallMade else Icons.Filled.CallReceived,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(14.dp)
                                )
                                Text(
                                    (when {
                                        missed -> "missed"
                                        call.fromMe -> "outgoing"
                                        else -> "incoming"
                                    }) + " · " + TimeFmt.short(call.ts),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            Icons.Filled.Videocam,
                            contentDescription = "video call",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
