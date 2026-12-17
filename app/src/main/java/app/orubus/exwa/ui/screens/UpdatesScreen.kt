package app.orubus.exwa.ui.screens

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

@Composable
fun UpdatesScreen(prefs: app.orubus.exwa.data.ExwaPrefs?, onSettings: () -> Unit) {
    var composerOpen by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var statuses by remember { mutableStateOf(listOf<Message>()) }

    // real statuses: everything the account's contacts post, synced by the
    // session (chat status@broadcast, message kind = status)
    LaunchedEffect(Unit) {
        suspend fun reload() {
            runCatching {
                val res = withContext(Dispatchers.IO) {
                    CoreBus.request("status.list", JSONObject())
                }
                val arr = res.optJSONObject("result")?.optJSONArray("statuses")
                if (arr != null) statuses = Json.messages(arr)
            }
            loading = false
        }
        reload()
        CoreBus.events.collect { ev ->
            when (ev.optString("event")) {
                "message.new", "history.progress" -> {
                    if (ev.optJSONObject("data")?.optString("kind") == "status" ||
                        ev.optString("event") == "history.progress"
                    ) reload()
                }
            }
        }
    }

    var viewing by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf(0) }
    val bySender = statuses.filter { !it.deleted && !it.viewOnce &&
        System.currentTimeMillis() - it.ts in 0L until 86_400_000L }
        .groupBy { if (it.fromMe) "My status" else it.sender.ifBlank { "Status" } }
    val stories = bySender[viewing].orEmpty().sortedBy { it.ts }
    stories.getOrNull(position)?.let { item ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { viewing = null },
            title = { Text("${viewing?.substringBefore('@')}  ·  ${position + 1}/${stories.size}") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn {
                    item { Text(item.body.ifBlank { "Media preview is unavailable." }, fontSize = 21.sp) }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    if (position < stories.lastIndex) position++ else viewing = null
                }) { Text(if (position < stories.lastIndex) "Next" else "Done") }
            },
            dismissButton = {
                if (position > 0) androidx.compose.material3.TextButton(onClick = { position-- }) { Text("Previous") }
            }
        )
    }
    if (composerOpen) {
        androidx.activity.compose.BackHandler { composerOpen = false }
        StatusComposer(onDismiss = { composerOpen = false }, prefs = prefs)
        return
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ExwaTopBar(
                title = "Updates",
                onSettings = onSettings
            )

            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text(
                        "Status",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                    )
                }
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { composerOpen = true }.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box {
                            Avatar("My status", size = 52.dp)
                            Box(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("Add status", fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onBackground)
                            Text(
                                "Write a text update",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (bySender.isEmpty()) {
                    item {
                        EmptyState(if (loading) "Loading updates…" else "No recent status updates")
                    }
                } else {
                    item {
                        Text(
                            "Recent updates",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                        )
                    }
                    items(bySender.entries.toList(), key = { it.key }) { (sender, msgs) ->
                        val latest = msgs.maxByOrNull { it.ts }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { position = 0; viewing = sender }.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(sender, accentIndex = sender.hashCode())
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(sender.substringBefore('@'), fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onBackground)
                                Text(
                                    "${msgs.size} update${if (msgs.size > 1) "s" else ""} · ${TimeFmt.short(latest?.ts ?: 0)}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(80.dp)) }
            }
        }

        GlassFab(
            onClick = { composerOpen = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = "add status",
                tint = MaterialTheme.colorScheme.onPrimary)
        }
    }


}
